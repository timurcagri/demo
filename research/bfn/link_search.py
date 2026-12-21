"""Library linking by bottom-up closure over behaviours (observational equivalence).
A *call* instantiates a library module (a Mealy network) on pointer-selected source streams. Everything is bit-packed:
a behaviour = [T, Wd] uint64 (S = 64*Wd test sequences). Two regimes of what a pointer may target:
  iface    : only module outputs, task inputs and constants
  internal : additionally every internal register/gate wire of every instantiated module ("pointers to any neuron")
Cost = number of (module, operand-tuple) applications evaluated until the target behaviour appears."""
import time, math
import numpy as np
import numba as nb
from mealy import Mealy, pack, simulate_bits


@nb.njit(cache=True)
def hash_rows(a):
    K, T, Wd = a.shape
    out = np.empty(K, np.uint64)
    p = np.uint64(1099511628211)
    for k in range(K):
        h = np.uint64(1469598103934665603)
        for t in range(T):
            for w in range(Wd):
                h = (h ^ a[k, t, w]) * p
        out[k] = h
    return out


class Mod:
    def __init__(self, name, mealy, sym=False):
        self.name, self.mealy, self.sym = name, mealy, sym
        self.arity, self.m, self.g = mealy.n_in, mealy.m, mealy.g


def gate_mod(name, tt, sym):
    return Mod(name, Mealy(2, 0, [(0, 1, tt)], [], 2), sym)


GATES = [gate_mod("AND", 8, True), gate_mod("OR", 14, True), gate_mod("XOR", 6, True), gate_mod("ANDN", 4, False)]
DELAY = Mod("D", Mealy(1, 1, [], [0], 1))


class Closure:
    def __init__(self, X, target, mods, internal=False, Smax=6, cap=5_000_000, max_beh=350_000, chunk=4096):
        self.n_in, self.T, self.Wd = X.shape
        self.mods, self.internal, self.Smax, self.cap, self.chunk = mods, internal, Smax, cap, chunk
        self.BA = np.zeros((max_beh, self.T, self.Wd), np.uint64); self.max_beh = max_beh
        self.nb = 0; self.size = []; self.prov = []; self.by_size = {}
        self.seen = {}; self.apps = 0
        self.target = np.ascontiguousarray(target)
        self.thash = int(hash_rows(self.target[None])[0])
        self.hit = None
        for i in range(self.n_in):
            self._add(X[i], 0, ("input", i))
        for c in (0, 1):
            self._add(np.full((self.T, self.Wd), np.uint64(0xFFFFFFFFFFFFFFFF) if c else 0, np.uint64), 0, ("const", c))

    def _add(self, arr, size, prov, h=None):
        if self.nb >= self.max_beh: raise MemoryError("max_beh")
        if h is None: h = int(hash_rows(np.ascontiguousarray(arr)[None])[0])
        if h in self.seen: return None
        b = self.nb; self.nb += 1
        self.BA[b] = arr; self.size.append(size); self.prov.append(prov)
        self.seen[h] = b; self.by_size.setdefault(size, []).append(b)
        if h == self.thash and np.array_equal(arr, self.target) and self.hit is None:
            self.hit = b
        return b

    def _eval_chunk(self, mi, ops, s):
        mod = self.mods[mi]; K = len(ops[0]); T, Wd = self.T, self.Wd
        X = np.empty((mod.arity, T, K * Wd), np.uint64)
        for i, o in enumerate(ops):
            X[i] = self.BA[o].transpose(1, 0, 2).reshape(T, K * Wd)
        out = mod.mealy.run(X).reshape(T, K, Wd).transpose(1, 0, 2)
        out = np.ascontiguousarray(out)
        hs = hash_rows(out).tolist()
        self.apps += K
        for i, h in enumerate(hs):
            if h in self.seen: 
                if h == self.thash and self.hit is None: pass
                continue
            b = self._add(out[i], s, ("call", mi, tuple(int(o[i]) for o in ops)), h)
            if b is not None and self.internal:
                self._expose(mi, b, s)

    def _expose(self, mi, b, s):
        mod = self.mods[mi]; ops = self.prov[b][2]
        X = np.stack([self.BA[o] for o in ops], 0)
        W = mod.mealy.run(X, want_all=True)
        for w in range(mod.arity, W.shape[0]):
            if w == mod.mealy.osel: continue
            self._add(np.ascontiguousarray(W[w]), s, ("wire", b, w))

    def run(self):
        if self.hit is not None: return self.hit
        for s in range(1, self.Smax + 1):
            for mi, mod in enumerate(self.mods):
                if mod.arity == 1:
                    ids = np.array(self.by_size.get(s - 1, []), dtype=np.int64)
                    for k in range(0, len(ids), self.chunk):
                        self._eval_chunk(mi, [ids[k:k + self.chunk]], s)
                elif mod.arity == 2:
                    for s1 in range(0, s):
                        s2 = s - 1 - s1
                        if mod.sym and s1 > s2: continue
                        A = np.array(self.by_size.get(s1, []), dtype=np.int64)
                        Bv = np.array(self.by_size.get(s2, []), dtype=np.int64)
                        if len(A) == 0 or len(Bv) == 0: continue
                        # pairs in blocks to bound memory
                        for a0 in range(0, len(A), max(1, self.chunk // max(1, len(Bv)))):
                            Ablk = A[a0:a0 + max(1, self.chunk // max(1, len(Bv)))]
                            pa = np.repeat(Ablk, len(Bv)); pb = np.tile(Bv, len(Ablk))
                            if mod.sym and s1 == s2:
                                m_ = pa <= pb; pa, pb = pa[m_], pb[m_]
                            for k in range(0, len(pa), self.chunk):
                                self._eval_chunk(mi, [pa[k:k + self.chunk], pb[k:k + self.chunk]], s)
                                if self.hit is not None or self.apps > self.cap: break
                            if self.hit is not None or self.apps > self.cap: break
                        if self.hit is not None or self.apps > self.cap: break
                if self.hit is not None: return self.hit
                if self.apps > self.cap: return None
        return None

    # ---- turn the found behaviour into a single flat Mealy network ----
    def flatten(self, target_bid=None):
        tb = self.hit if target_bid is None else target_bid
        prov, mods, n_in = self.prov, self.mods, self.n_in
        need, seen = [], set()
        def visit(b):
            p = prov[b]
            if p[0] == "call":
                if b in seen: return
                seen.add(b)
                for c in p[2]: visit(c)
                need.append(b)
            elif p[0] == "wire":
                visit(p[1])
        visit(tb)
        def mapwire(b, w):
            mm = mods[prov[b][1]].mealy; children = prov[b][2]
            if w < mm.n_in: return basesym(children[w])
            if w < mm.n_in + mm.m: return ("reg", b, w - mm.n_in)
            return ("gate", b, w - mm.n_in - mm.m)
        def basesym(bid):
            p = prov[bid]
            if p[0] == "input": return ("in", p[1])
            if p[0] == "const": return ("const", p[1])
            if p[0] == "call": return mapwire(bid, mods[p[1]].mealy.osel)
            if p[0] == "wire": return mapwire(p[1], p[2])
        # layout
        regs = [(b, i) for b in need for i in range(mods[prov[b][1]].m)]
        used_const = set()
        def resolve_probe(sym):
            if sym[0] == "const": used_const.add(sym[1])
        for b in need:
            mm = mods[prov[b][1]].mealy
            for (u, v, tt) in mm.gates:
                for w in (u, v): resolve_probe(mapwire(b, w))
            for w in mm.ns: resolve_probe(mapwire(b, w))
        resolve_probe(basesym(tb))
        ridx = {r: n_in + k for k, r in enumerate(regs)}
        base = n_in + len(regs); cidx = {}
        gates = []
        for c in sorted(used_const):
            cidx[c] = base + len(gates); gates.append((0, 0, 15 if c else 0))
        gidx = {}
        for b in need:
            mm = mods[prov[b][1]].mealy
            for j in range(mm.g): gidx[(b, j)] = base + len(cidx) + len(gidx)
        def res(sym):
            k = sym[0]
            if k == "in": return sym[1]
            if k == "reg": return ridx[(sym[1], sym[2])]
            if k == "gate": return gidx[(sym[1], sym[2])]
            return cidx[sym[1]]
        for b in need:
            mm = mods[prov[b][1]].mealy
            for (u, v, tt) in mm.gates:
                gates.append((res(mapwire(b, u)), res(mapwire(b, v)), tt))
        ns = [res(mapwire(b, mods[prov[b][1]].mealy.ns[i])) for (b, i) in regs]
        return Mealy(n_in, len(regs), gates, ns, res(basesym(tb)))

    def calls_in(self, target_bid=None):
        tb = self.hit if target_bid is None else target_bid
        seen = set()
        def visit(b):
            p = self.prov[b]
            if p[0] == "call":
                if b in seen: return
                seen.add(b)
                for c in p[2]: visit(c)
            elif p[0] == "wire": visit(p[1])
        visit(tb)
        return len(seen)

    def expr(self, b=None):
        b = self.hit if b is None else b
        p = self.prov[b]
        if p[0] == "input": return "xyzw"[p[1]] if p[1] < 4 else f"x{p[1]}"
        if p[0] == "const": return str(p[1])
        if p[0] == "call": return f"{self.mods[p[1]].name}({', '.join(self.expr(c) for c in p[2])})"
        return f"{self.expr(p[1])}.w{p[2]}"


def make_tests(n_in, S=512, T=12, seed=0):
    rng = np.random.default_rng(seed)
    Xb = rng.integers(0, 2, size=(S, T, n_in)).astype(np.uint8)
    X = np.stack([pack(Xb[:, :, i]) for i in range(n_in)], 0)
    return Xb, X


def closure_solve(spec, n_in, mods, internal, Smax=6, cap=5_000_000, seed=0):
    Xb, X = make_tests(n_in, seed=seed)
    target = pack(spec(Xb))
    t0 = time.time()
    cl = Closure(X, target, mods, internal=internal, Smax=Smax, cap=cap)
    try:
        hit = cl.run()
    except MemoryError:
        hit = None
    res = dict(found=hit is not None, apps=cl.apps, behaviours=cl.nb, secs=round(time.time() - t0, 2))
    if hit is not None:
        res.update(calls=cl.calls_in(), size=cl.size[hit], expr=cl.expr())
    return res, cl
