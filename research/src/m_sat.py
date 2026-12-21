"""Exact minimal Moore-machine identification via SAT (CDCL). Cost = solver conflicts + wall time."""
import time
import numpy as np
from pysat.solvers import Glucose4
from core import Machine, A


def build_pta(seqs, labels):
    """Prefix tree acceptor. Returns (n_nodes, edges [(p, a, q)], node_label dict)."""
    children = [dict()]
    lab = {}
    for q, y in zip(seqs, labels):
        n = 0
        for a in q:
            if a not in children[n]:
                children.append(dict())
                children[n][a] = len(children) - 1
            n = children[n][a]
        lab[n] = int(y)
    edges = [(p, a, c) for p, ch in enumerate(children) for a, c in ch.items()]
    return len(children), edges, lab


def solve_k(n_nodes, edges, lab, K, C, conf_budget=None):
    """Decide whether a K-state Moore machine consistent with the PTA exists. Returns (status, machine, conflicts)."""
    # variable numbering
    nv = 0

    def new(n):
        nonlocal nv
        base = nv + 1
        nv += n
        return base

    xb = new(n_nodes * K)       # x[p,s]
    db = new(A * K * K)         # d[a,s,t]
    ob = new(K * C)             # o[s,c]
    x = lambda p, s: xb + p * K + s
    d = lambda a, s, t: db + (a * K + s) * K + t
    o = lambda s, c: ob + s * C + c

    S = Glucose4()
    # transitions: total + deterministic
    for a in range(A):
        for s in range(K):
            S.add_clause([d(a, s, t) for t in range(K)])
            for t in range(K):
                for t2 in range(t + 1, K):
                    S.add_clause([-d(a, s, t), -d(a, s, t2)])
    # outputs: exactly one class per state
    for s in range(K):
        S.add_clause([o(s, c) for c in range(C)])
        for c in range(C):
            for c2 in range(c + 1, C):
                S.add_clause([-o(s, c), -o(s, c2)])
    # each PTA node in exactly one state
    for p in range(n_nodes):
        S.add_clause([x(p, s) for s in range(K)])
        for s in range(K):
            for s2 in range(s + 1, K):
                S.add_clause([-x(p, s), -x(p, s2)])
    S.add_clause([x(0, 0)])
    for (p, a, q) in edges:
        for s in range(K):
            for t in range(K):
                S.add_clause([-x(p, s), -d(a, s, t), x(q, t)])
    for p, c in lab.items():
        for s in range(K):
            S.add_clause([-x(p, s), o(s, c)])
    # light symmetry breaking: in BFS order of the PTA the first child of root edge a=0 goes to state<=1 etc. (skipped; K small)

    if conf_budget is not None:
        S.conf_budget(conf_budget)
        res = S.solve_limited()
    else:
        res = S.solve()
    stats = S.accum_stats()
    conflicts = stats.get("conflicts", 0)
    if res is None:
        S.delete()
        return "budget", None, conflicts
    if not res:
        S.delete()
        return "unsat", None, conflicts
    model = set(l for l in S.get_model() if l > 0)
    delta = np.zeros((K, A), dtype=np.int64)
    out = np.zeros(K, dtype=np.int64)
    for a in range(A):
        for s in range(K):
            for t in range(K):
                if d(a, s, t) in model:
                    delta[s, a] = t
    for s in range(K):
        for c in range(C):
            if o(s, c) in model:
                out[s] = c
    S.delete()
    return "sat", Machine(delta, out), conflicts


def synthesize(seqs, labels, C=2, k_start=1, k_max=20, conf_budget=None, known_k=None):
    """Increase K until SAT (minimal consistent machine). If known_k is given, solve only that K.
    conf_budget applies per K attempt. Returns dict with machine, K, total conflicts, wall time, status."""
    n_nodes, edges, lab = build_pta(seqs, labels)
    t0 = time.time()
    tot = 0
    ks = [known_k] if known_k else range(k_start, k_max + 1)
    for K in ks:
        st, m, conf = solve_k(n_nodes, edges, lab, K, C, conf_budget)
        tot += conf
        if st == "sat":
            return dict(status="sat", machine=m, K=K, conflicts=tot, seconds=time.time() - t0, pta=n_nodes)
        if st == "budget":
            return dict(status="budget", machine=None, K=K, conflicts=tot, seconds=time.time() - t0, pta=n_nodes)
    return dict(status="unsat_all", machine=None, K=None, conflicts=tot, seconds=time.time() - t0, pta=n_nodes)
