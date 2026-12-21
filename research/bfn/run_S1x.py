"""A21 follow-ups. Flexible job runner: --spec TASK:m:g,... --methods HCA,RS,CD,SAT --seeds N --budget E --group TAG --out FILE"""
import sys, json, time, argparse
import numpy as np
from multiprocessing import Pool
from mealy import Mealy
from tasks import SPECS
from sat_transducer import synth_cegis
import search_local as sl
from run_S1 import train_data, verify, n_in_of


def job(a):
    group, task, m, g, method, seed, budget = a[:7]
    patience = a[7] if len(a) > 7 else 20000
    n_in = n_in_of(task)
    t0 = time.time()
    B = int(sl.code_bits_nb(n_in, m, g))
    rec = dict(group=group, task=task, n_in=n_in, m=m, g=g, bits=B, method=method, seed=seed, patience=patience)
    if method == "SAT":
        r = synth_cegis(SPECS[task], n_in, m, g, conf_budget=budget, seed=seed)
        rec.update(status=r["status"], ok=r["status"] == "sat", conflicts=r["conflicts"], iters=r["iters"], secs=time.time() - t0)
        if r["net"] is not None: rec["net"] = repr(r["net"])
        return rec
    X, tgt = train_data(task, seed)
    evals = 0; ok = False; false_pos = 0; restarts = 0; net = None; best = None
    s = seed * 7919 + 13
    gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64)
    gt = np.zeros(max(g, 1), np.int64); ns = np.zeros(max(m, 1), np.int64)
    bits = np.zeros(B, np.uint8)
    while evals < budget:
        if method == "HCA":
            ev, rs, good = sl.hc_arr(n_in, m, g, X, tgt, budget - evals, patience, s, bits)
            evals += ev; restarts += rs
            if not good: break
            osel = sl.decode_arr(bits, n_in, m, g, gu, gv, gt, ns)
        elif method == "RS":
            ev, good, bst = sl.rs_arr(n_in, m, g, X, tgt, budget - evals, s, bits)
            evals += ev; best = bst
            if not good: break
            osel = sl.decode_arr(bits, n_in, m, g, gu, gv, gt, ns)
        elif method == "CD":
            osel, ev, rs, good = sl.cd_run(n_in, m, g, X, tgt, budget - evals, s, gu, gv, gt, ns)
            evals += ev; restarts += rs
            if not good: break
        else:
            raise ValueError(method)
        mm = Mealy(n_in, m, [(int(gu[j]), int(gv[j]), int(gt[j])) for j in range(g)], [int(x) for x in ns[:m]], int(osel))
        if verify(task, mm):
            ok = True; net = repr(mm); break
        false_pos += 1; s += 1
    rec.update(status="found" if ok else "budget", ok=ok, evals=evals, restarts=restarts, false_pos=false_pos, secs=time.time() - t0)
    if best is not None: rec["best_mism"] = int(best)
    if net: rec["net"] = net
    return rec


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--spec", required=True)
    ap.add_argument("--methods", default="HCA")
    ap.add_argument("--seeds", type=int, default=5)
    ap.add_argument("--budget", type=float, default=5e7)
    ap.add_argument("--sat_budget", type=int, default=1_000_000)
    ap.add_argument("--procs", type=int, default=4)
    ap.add_argument("--patience", type=int, default=20000)
    ap.add_argument("--group", default="X")
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    jobs = []
    for sp in a.spec.split(","):
        t, m, g = sp.split(":"); m = int(m); g = int(g)
        for me in a.methods.split(","):
            for s in range(a.seeds):
                jobs.append((a.group, t, m, g, me, s, a.sat_budget if me == "SAT" else int(a.budget), a.patience))
    jobs.sort(key=lambda j: j[4] == "SAT")
    out = open(a.out, "a")
    with Pool(a.procs) as p:
        for rec in p.imap_unordered(job, jobs, chunksize=1):
            out.write(json.dumps(rec) + "\n"); out.flush()
            print(json.dumps({k: v for k, v in rec.items() if k != "net"}), flush=True)
