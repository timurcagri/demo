"""Whole-program search by SAT: find a Mealy network (n_in inputs, m registers, g gates) matching a causal bit-stream spec
on a trie of example sequences (output required at every tick). CEGIS loop adds counterexamples found by exhaustive
(all sequences up to a length) + random long verification."""
import time
import numpy as np
from pysat.solvers import Glucose4
from mealy import Mealy, simulate_bits
from tasks import random_streams, exhaustive_streams


def build_trie(Xs, Ys):
    """Xs: list of [T_i, n_in] bit arrays, Ys: list of [T_i] bit arrays."""
    n_in = Xs[0].shape[1]
    children = {}; parent = [-1]; sym = [0]; lab = [-1]
    for x, y in zip(Xs, Ys):
        p = 0
        for t in range(len(x)):
            sg = int(sum(int(x[t, i]) << i for i in range(n_in)))
            q = children.get((p, sg))
            if q is None:
                q = len(parent); children[(p, sg)] = q
                parent.append(p); sym.append(sg); lab.append(int(y[t]))
            else:
                assert lab[q] == int(y[t]), "spec not deterministic on prefix"
            p = q
    has_child = set(parent[1:]) - {0}
    return parent, sym, lab, has_child


def solve_once(n_in, m, g, trie, conf_budget=None):
    parent, sym, lab, has_child = trie
    nn = len(parent)
    nv = 0
    def new(n=1):
        nonlocal nv
        b = nv + 1; nv += n; return b
    T = new(1)
    W0 = n_in + m; W = W0 + g
    pairs = [[(u, v) for u in range(W0 + j) for v in range(u + 1, W0 + j)] for j in range(g)]
    sel = [[new() for _ in pairs[j]] for j in range(g)]
    fv = [[new() for _ in range(4)] for j in range(g)]
    nsv = [[new() for _ in range(W)] for i in range(m)]
    osv = [new() for _ in range(W)]
    gv = {}; vs = {}
    for q in range(1, nn):
        gv[q] = [new() for _ in range(g)]
        if q in has_child:
            vs[q] = [new() for _ in range(m)]
    S = Glucose4(); S.add_clause([T]); ncl = 0
    def add(cl):
        nonlocal ncl
        S.add_clause(cl); ncl += 1
    def eo(vs_):
        add(list(vs_))
        for i in range(len(vs_)):
            for j in range(i + 1, len(vs_)):
                add([-vs_[i], -vs_[j]])
    for j in range(g): eo(sel[j])
    for i in range(m): eo(nsv[i])
    eo(osv)
    def lit(q, w):
        if w < n_in: return bool((sym[q] >> w) & 1)
        if w < W0:
            p = parent[q]
            return False if p == 0 else vs[p][w - n_in]
        return gv[q][w - W0]
    def neg(l): return (not l) if isinstance(l, bool) else -l
    def clause(base, lits):
        cl = list(base)
        for l in lits:
            if isinstance(l, bool):
                if l: return
            else: cl.append(l)
        add(cl)
    for q in range(1, nn):
        for j in range(g):
            for pi, (u, v) in enumerate(pairs[j]):
                lu, lv = lit(q, u), lit(q, v)
                for x in (0, 1):
                    for y in (0, 1):
                        ne_u = lu if x == 0 else neg(lu)
                        ne_v = lv if y == 0 else neg(lv)
                        f = fv[j][x * 2 + y]
                        clause([-sel[j][pi]], [ne_u, ne_v, -f, gv[q][j]])
                        clause([-sel[j][pi]], [ne_u, ne_v, f, -gv[q][j]])
        if q in has_child:
            for i in range(m):
                for w in range(W):
                    l = lit(q, w)
                    clause([-nsv[i][w], -vs[q][i]], [l])
                    clause([-nsv[i][w], vs[q][i]], [neg(l)])
        for w in range(W):
            l = lit(q, w)
            clause([-osv[w]], [l] if lab[q] == 1 else [neg(l)])
    if conf_budget is not None:
        S.conf_budget(conf_budget); res = S.solve_limited()
    else:
        res = S.solve()
    conf = S.accum_stats().get("conflicts", 0)
    if res is None:
        S.delete(); return "budget", None, conf
    if not res:
        S.delete(); return "unsat", None, conf
    mod = set(l for l in S.get_model() if l > 0)
    gates = []
    for j in range(g):
        u, v = pairs[j][[k for k, s in enumerate(sel[j]) if s in mod][0]]
        gates.append((u, v, sum(1 << c for c in range(4) if fv[j][c] in mod)))
    ns = [[w for w in range(W) if nsv[i][w] in mod][0] for i in range(m)]
    osel = [w for w in range(W) if osv[w] in mod][0]
    S.delete()
    return "sat", Mealy(n_in, m, gates, ns, osel), conf


def verify_set(n_in, rng):
    Lex = {1: 16, 2: 8, 3: 5, 4: 4}[n_in]
    Xe = exhaustive_streams(n_in, Lex)
    Xr = random_streams(n_in, 3000, 48, rng)
    return Xe, Xr


def synth_cegis(spec, n_in, m, g, conf_budget=2_000_000, seed=0, n_init=24, T_init=6, max_iter=80, verbose=False):
    rng = np.random.default_rng(seed)
    X0 = random_streams(n_in, n_init, T_init, rng)
    Xs = [X0[i] for i in range(n_init)]; Ys = [spec(X0[i:i + 1])[0] for i in range(n_init)]
    Xe, Xr = verify_set(n_in, rng)
    Ye, Yr = spec(Xe), spec(Xr)
    total = 0; t0 = time.time(); nbuilt = 0
    for it in range(max_iter):
        trie = build_trie(Xs, Ys)
        st, mm, conf = solve_once(n_in, m, g, trie, conf_budget=max(1, conf_budget - total))
        total += conf
        if st != "sat":
            return dict(status=st, net=None, conflicts=total, iters=it + 1, secs=time.time() - t0, trie_nodes=len(trie[0]))
        bad = []
        for Xv, Yv in ((Xe, Ye), (Xr, Yr)):
            P = simulate_bits(mm, Xv)
            wrong = np.nonzero((P != Yv).any(axis=1))[0]
            for i in wrong[:8]:
                t = int(np.nonzero(P[i] != Yv[i])[0][0])
                bad.append((Xv[i, :t + 1], Yv[i, :t + 1]))
            if len(bad) >= 8: break
        if not bad:
            return dict(status="sat", net=mm, conflicts=total, iters=it + 1, secs=time.time() - t0, trie_nodes=len(trie[0]), bits=mm.bits())
        for x, y in bad:
            Xs.append(x); Ys.append(y)
        if verbose: print("iter", it, "cex", len(bad), "conf", total, flush=True)
    return dict(status="maxiter", net=None, conflicts=total, iters=max_iter, secs=time.time() - t0)
