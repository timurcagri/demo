"""Sequential circuits: m 1-bit registers (init 0), g 2-input gates (any of 16 Boolean fns) over wires
[input, reg_0..reg_{m-1}, gate_0..gate_{g-1}]; next-state of each register = a selected wire; output = a selected wire
(Mealy: computed at the last step from previous registers + last input). Ground-truth tasks + simulation + SAT synthesis."""
import itertools, time
import numpy as np
from core import Machine


class Circuit:
    def __init__(self, m, gates, ns, osel):
        # gates: list of (u, v, tt) with u<v wire indices, tt = 4-bit truth table index x*2+y -> bit ; ns: list len m ; osel: wire
        self.m, self.g = m, len(gates)
        self.gates, self.ns, self.osel = gates, list(ns), osel

    def simulate(self, X):
        """X: (N, L) ints. Returns output (class) at the last step for each row. L>=1."""
        N, L = X.shape
        regs = np.zeros((N, self.m), dtype=np.int64)
        out = None
        for t in range(L):
            wires = [X[:, t]] + [regs[:, i] for i in range(self.m)]
            for (u, v, tt) in self.gates:
                idx = wires[u] * 2 + wires[v]
                wires.append(((tt >> idx) & 1).astype(np.int64))
            regs = np.stack([wires[w] for w in self.ns], axis=1) if self.m else regs
            out = wires[self.osel]
        return out

    def to_machine(self):
        """Moore machine over states (regs, last_out); empty-string label = 0. Minimized."""
        start = (tuple([0] * self.m), 0)
        idx = {start: 0}; order = [start]; delta = {}
        i = 0
        while i < len(order):
            st = order[i]; i += 1
            for a in (0, 1):
                regs = np.array(st[0], dtype=np.int64)
                wires = [a] + list(regs)
                for (u, v, tt) in self.gates:
                    wires.append((tt >> (wires[u] * 2 + wires[v])) & 1)
                nxt = (tuple(int(wires[w]) for w in self.ns), int(wires[self.osel]))
                if nxt not in idx:
                    idx[nxt] = len(order); order.append(nxt)
                delta[(idx[st], a)] = idx[nxt]
        K = len(order)
        d = np.zeros((K, 2), dtype=np.int64)
        for (s, a), t in delta.items():
            d[s, a] = t
        out = np.array([o[1] for o in order], dtype=np.int64)
        return Machine(d, out).minimize()

    def describe_bits(self):
        W0 = 1 + self.m
        import math
        b = 0
        for j, (u, v, tt) in enumerate(self.gates):
            b += 2 * math.ceil(math.log2(W0 + j + 1)) + 4
        b += (self.m + 1) * math.ceil(math.log2(W0 + self.g))
        return b


class CircuitTask:
    n_classes = 2
    def __init__(self, circ, name):
        self.c, self.name = circ, name
        self._m = None
    @property
    def min_states(self):
        if self._m is None:
            self._m = self.c.to_machine()
        return self._m.K
    @property
    def machine(self):
        self.min_states
        return self._m
    def __call__(self, X):
        return self.c.simulate(X)
    def sample(self, l, n, rng):
        return rng.integers(0, 2, size=(n, l))


XOR, AND, OR, NAND, NOT_U = 0b0110, 0b1000, 0b1110, 0b0111, 0b0011  # tt bit index = 2*x + y ; bit set => output 1 at (x,y)
# index 0=(0,0) 1=(0,1) 2=(1,0) 3=(1,1). XOR = bits at 1,2 => 0b0110 ; AND = bit at 3 => 0b1000 ; OR = bits 1,2,3 => 0b1110


def window_k(k):
    """output = oldest of last k bits (0-padded); regs r0..r_{k-2} shift; m=k-1, g=0. wires: 0=input,1..m regs."""
    m = k - 1
    ns = [0] + [1 + i for i in range(m - 1)]            # r0'=a, r_i' = r_{i-1}
    return CircuitTask(Circuit(m, [], ns, osel=m), f"window{k}")      # oldest = r_{m-1} (wire index 1+(m-1) = m)


def xorwin_k(k):
    """output = XOR of last k bits; regs r0..r_{k-2} shift; gates: chain of k-1 XORs over [a, r0..r_{k-2}]."""
    m = k - 1
    gates = []
    prev = 0
    wires_n = 1 + m
    # gate0 = xor(input(0), r0(1)); gate j = xor(prev_gate, r_j)
    gates.append((0, 1, XOR)); last = wires_n + 0
    for j in range(1, m):
        gates.append((1 + j, last, XOR)); last = wires_n + j  # u<v requirement: (reg wire idx 1+j) < last gate idx
    ns = [0] + [1 + i for i in range(m - 1)]
    return CircuitTask(Circuit(m, gates, ns, osel=last), f"xorwin{k}")


def counter_k(k):
    """count ones mod 2^k, output = msb of the NEW counter value. regs r0..r_{k-1}; carry chain with ANDs, XOR updates."""
    m = k
    W0 = 1 + m
    gates = []
    # c0 = a (wire 0). r0' = r0 xor a ; c1 = a and r0 ; r1' = r1 xor c1 ; c2 = c1 and r1 ...
    carry = 0
    new_regs = []
    for i in range(k):
        r = 1 + i
        gates.append((min(carry, r), max(carry, r), XOR)); new_regs.append(W0 + len(gates) - 1)
        if i < k - 1:
            gates.append((min(carry, r), max(carry, r), AND)); carry = W0 + len(gates) - 1
    return CircuitTask(Circuit(m, gates, new_regs, osel=new_regs[-1]), f"counter{k}")


def lfsr_k(k, taps):
    """Galois-style LFSR over the input stream: fb = a XOR r_{k-1}; r0' = fb; r_i' = r_{i-1} (XOR fb if i in taps).
    output = r_{k-1}' (the new msb)."""
    m = k; W0 = 1 + m
    gates = [(0, W0 - 1, XOR)]  # fb = a xor r_{k-1}
    fb = W0
    new_regs = [fb]
    for i in range(1, k):
        if i in taps:
            gates.append((1 + (i - 1), fb, XOR)); new_regs.append(W0 + len(gates) - 1)
        else:
            new_regs.append(1 + (i - 1))
    return CircuitTask(Circuit(m, gates, new_regs, osel=new_regs[-1]), f"lfsr{k}")


# ---------------------------- SAT synthesis ----------------------------
from pysat.solvers import Glucose4
from m_sat import build_pta


def synthesize_circuit(seqs, labels, m, g, conf_budget=None):
    """Find a circuit with m registers and g gates consistent with labeled non-empty strings. Binary labels."""
    seqs2 = [q for q in seqs if len(q) > 0]; lab2 = [y for q, y in zip(seqs, labels) if len(q) > 0]
    n_nodes, edges, lab = build_pta(seqs2, lab2)
    parent = {}; sym = {}
    for (p, a, q) in edges:
        parent[q] = p; sym[q] = a
    has_child = set(p for (p, a, q) in edges)
    nv = 0
    def new(n=1):
        nonlocal nv
        b = nv + 1; nv += n; return b
    T = new(1)
    W0 = 1 + m; W = W0 + g
    pairs = [[(u, v) for u in range(W0 + j) for v in range(u + 1, W0 + j)] for j in range(g)]
    sel = [[new() for _ in pairs[j]] for j in range(g)]
    fv = [[new() for _ in range(4)] for j in range(g)]
    nsv = [[new() for _ in range(W)] for i in range(m)]
    osv = [new() for _ in range(W)]
    gv = {}; vs = {}
    for q in range(1, n_nodes):
        gv[q] = [new() for _ in range(g)]
        if q in has_child:
            vs[q] = [new() for _ in range(m)]
    S = Glucose4()
    S.add_clause([T])
    ncl = 0
    def add(cl):
        nonlocal ncl
        S.add_clause(cl); ncl += 1
    def eo(vars_):
        add(list(vars_))
        for i in range(len(vars_)):
            for j in range(i + 1, len(vars_)):
                add([-vars_[i], -vars_[j]])
    for j in range(g): eo(sel[j])
    for i in range(m): eo(nsv[i])
    eo(osv)
    def lit(q, w):
        """literal (int) or bool const for wire w at edge-into-node q."""
        if w == 0: return bool(sym[q])
        if w <= m:
            p = parent[q]
            return False if p == 0 else vs[p][w - 1]
        return gv[q][w - W0]
    def neg(l): return (not l) if isinstance(l, bool) else -l
    def clause_with_consts(base, lits):
        """add clause base + lits, folding boolean constants; skip if satisfied."""
        cl = list(base)
        for l in lits:
            if isinstance(l, bool):
                if l: return
            else:
                cl.append(l)
        add(cl)
    for q in range(1, n_nodes):
        for j in range(g):
            for pi, (u, v) in enumerate(pairs[j]):
                lu, lv = lit(q, u), lit(q, v)
                for x in (0, 1):
                    for y in (0, 1):
                        ne_u = lu if x == 0 else neg(lu)   # true iff wire_u != x
                        ne_v = lv if y == 0 else neg(lv)
                        f = fv[j][x * 2 + y]
                        clause_with_consts([-sel[j][pi]], [ne_u, ne_v, -f, gv[q][j]])
                        clause_with_consts([-sel[j][pi]], [ne_u, ne_v, f, -gv[q][j]])
        if q in has_child:
            for i in range(m):
                for w in range(W):
                    l = lit(q, w)
                    clause_with_consts([-nsv[i][w], -vs[q][i]], [l])
                    clause_with_consts([-nsv[i][w], vs[q][i]], [neg(l)])
        if q in lab:
            for w in range(W):
                l = lit(q, w)
                clause_with_consts([-osv[w]], [l] if lab[q] == 1 else [neg(l)])
    if conf_budget is not None:
        S.conf_budget(conf_budget); res = S.solve_limited()
    else:
        res = S.solve()
    conflicts = S.accum_stats().get("conflicts", 0)
    if res is None:
        S.delete(); return dict(status="budget", circuit=None, conflicts=conflicts, clauses=ncl, vars=nv)
    if not res:
        S.delete(); return dict(status="unsat", circuit=None, conflicts=conflicts, clauses=ncl, vars=nv)
    mod = set(l for l in S.get_model() if l > 0)
    gates = []
    for j in range(g):
        u, v = pairs[j][[k for k, s in enumerate(sel[j]) if s in mod][0]]
        tt = sum(1 << c for c in range(4) if fv[j][c] in mod)
        gates.append((u, v, tt))
    ns = [[w for w in range(W) if nsv[i][w] in mod][0] for i in range(m)]
    osel = [w for w in range(W) if osv[w] in mod][0]
    S.delete()
    return dict(status="sat", circuit=Circuit(m, gates, ns, osel), conflicts=conflicts, clauses=ncl, vars=nv)


def exactness(circ_or_machine, task, rng, max_exh=14, n200=1000):
    """(exhaustive errors over all non-empty strings len<=max_exh, error rate on random len-200). Works for Circuit or Machine."""
    errs = tot = 0
    for l in range(1, max_exh + 1):
        X = np.array(list(itertools.product([0, 1], repeat=l)), dtype=np.int64)
        pred = circ_or_machine.simulate(X) if isinstance(circ_or_machine, Circuit) else circ_or_machine.run_batch(X)
        errs += int((pred != task(X)).sum()); tot += len(X)
    X = rng.integers(0, 2, size=(n200, 200))
    pred = circ_or_machine.simulate(X) if isinstance(circ_or_machine, Circuit) else circ_or_machine.run_batch(X)
    e200 = float((pred != task(X)).mean())
    return errs, tot, e200
