"""POST-HOC extension (A17): MUXAS failed in E1 only because the 350k-behaviour memory cap was hit. Rerun with a 3M cap, iface regime,
accumulating library rebuilt exactly as in run_E1.py."""
import json, sys
import numpy as np
import link_search as ls
from link_search import *
from run_E1 import ORDER, validate, prog_bits
from sat_transducer import synth_cegis
from tasks import SPECS

leaves = {}
for nm, (n_in, m, g) in [("ADD", (2, 1, 5)), ("SUB", (2, 1, 5)), ("NEG", (1, 1, 2))]:
    r = synth_cegis(SPECS[nm], n_in, m, g, conf_budget=2_000_000); leaves[nm] = Mod(nm, r['net'], sym=(nm == "ADD"))
base = GATES + [DELAY] + [leaves["ADD"], leaves["SUB"], leaves["NEG"]]
acc = list(base)
for task in ORDER:
    if task == "MUXAS": break
    spec = SPECS[task]
    res, cl = closure_solve(spec, spec.n_in, acc, internal=False, Smax=6, cap=5_000_000)
    if res['found'] and spec.n_in <= 2: acc.append(Mod(task, cl.flatten(), sym=False))
print("library size", len(acc), flush=True)
spec = SPECS["MUXAS"]; Xb, X = make_tests(3)
for regime, internal in (("iface", False), ("internal", True)):
    cl = Closure(X, pack(spec(Xb)), acc, internal=internal, Smax=6, cap=60_000_000, max_beh=3_000_000)
    import time; t0 = time.time()
    try: hit = cl.run()
    except MemoryError: hit = None
    rec = dict(task="MUXAS", regime=regime, posthoc=True, found=hit is not None, apps=cl.apps, behaviours=cl.nb, secs=round(time.time() - t0, 1), max_beh=3_000_000)
    if hit is not None:
        fm = cl.flatten(); rec.update(calls=cl.calls_in(), expr=cl.expr(), flat_m=fm.m, flat_g=fm.g, errs=validate(fm, spec, 3))
    print(json.dumps(rec), flush=True); open("../results/bfn_E1_muxas.jsonl", "a").write(json.dumps(rec) + "\n")
