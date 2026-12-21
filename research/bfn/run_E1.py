"""E1 main: library linking. Regimes: leaf (library = gates + D + leaves, no accumulation), iface (accumulating library, pointers to
module outputs only), internal (same library, pointers to any internal neuron). Pre-registered in PROTOCOL A15."""
import json, math, sys, time
import numpy as np
from link_search import *
from sat_transducer import synth_cegis, verify_set
from mealy import simulate_bits
from tasks import SPECS

ORDER = ["T3","T5","T6","T7","T9","T10","T13","T15","LIN21","LIN32","T3mB","ADD3","ADD4","DOT35","MUXAS","CARRY","BORROW"]

def validate(fm, spec, n_in):
    rng = np.random.default_rng(11)
    Xe, Xr = verify_set(n_in, rng)
    errs = 0
    for Xv in (Xe, Xr):
        errs += int((simulate_bits(fm, Xv) != spec(Xv)).sum())
    return errs

def prog_bits(cl, L):
    tb = cl.hit; order = []; seen = set()
    def visit(b):
        p = cl.prov[b]
        if p[0] == "call":
            if b in seen: return
            seen.add(b)
            for c in p[2]: visit(c)
            order.append(b)
        elif p[0] == "wire": visit(p[1])
    visit(tb)
    bits = 0.0
    for i, b in enumerate(order):
        ar = cl.mods[cl.prov[b][1]].arity
        bits += math.log2(L) + ar * math.log2(cl.n_in + 2 + i)
    if cl.prov[tb][0] == "wire":
        bits += math.log2(max(2, cl.mods[cl.prov[cl.prov[tb][1]][1]].mealy.n_in + cl.mods[cl.prov[cl.prov[tb][1]][1]].m + cl.mods[cl.prov[cl.prov[tb][1]][1]].g))
    return round(bits, 1)

if __name__ == "__main__":
    Smax = int(sys.argv[1]) if len(sys.argv) > 1 else 6
    out = open("../results/bfn_E1.jsonl", "a")
    leaves = {}
    for nm, (n_in, m, g) in [("ADD", (2, 1, 5)), ("SUB", (2, 1, 5)), ("NEG", (1, 1, 2))]:
        r = synth_cegis(SPECS[nm], n_in, m, g, conf_budget=2_000_000)
        leaves[nm] = Mod(nm, r['net'], sym=(nm == "ADD"))
        rec = dict(kind="leaf", task=nm, m=m, g=g, status=r['status'], conflicts=r['conflicts'], bits=r['bits'])
        print(json.dumps(rec), flush=True); out.write(json.dumps(rec) + "\n")
    base = GATES + [DELAY] + [leaves["ADD"], leaves["SUB"], leaves["NEG"]]
    acc = list(base)
    for task in ORDER:
        spec = SPECS[task]; n_in = spec.n_in
        rec = dict(kind="task", task=task, n_in=n_in)
        keep = None
        for regime in ("leaf", "iface", "internal"):
            mods = base if regime == "leaf" else acc
            res, cl = closure_solve(spec, n_in, mods, internal=(regime == "internal"), Smax=Smax, cap=5_000_000)
            r = dict(found=res['found'], apps=res['apps'], behaviours=res['behaviours'], secs=res['secs'], lib=len(mods))
            if res['found']:
                fm = cl.flatten()
                r.update(calls=res['calls'], expr=res['expr'], flat_m=fm.m, flat_g=fm.g, errs=validate(fm, spec, n_in),
                         prog_bits=prog_bits(cl, len(mods)))
                if regime == "iface": keep = fm
                if regime == "internal" and keep is None: keep = fm
            else:
                r['why'] = "cap" if cl.apps > cl.cap else ("mem" if cl.nb >= cl.max_beh else "smax")
            rec[regime] = r
        if keep is not None and spec.n_in <= 2:
            acc.append(Mod(task, keep, sym=False))
        print(json.dumps(rec), flush=True); out.write(json.dumps(rec) + "\n"); out.flush()
