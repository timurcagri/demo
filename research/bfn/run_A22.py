"""A22: transient-free control for HC. Data run T=burn+12 ticks, fitness counts only ticks >= burn (12 scored ticks x 64 seqs = same 768 labelled bits).
usage: python run_A22.py --spec ADD:1:5,PAR6:5:5 --burn 8 --seeds 5 --budget 5e7 --out FILE   (burn=0 reproduces HCA with T=12)"""
import sys, json, time, argparse
import numpy as np
from multiprocessing import Pool
from mealy import Mealy
from run_S1 import train_data, verify, n_in_of
import search_local as sl
import search_local_b as sb


def job(a):
    task, m, g, seed, budget, burn = a
    n_in = n_in_of(task); t0 = time.time()
    B = int(sl.code_bits_nb(n_in, m, g))
    X, tgt = train_data(task, seed, T=12 + burn)
    gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64)
    gt = np.zeros(max(g, 1), np.int64); ns = np.zeros(max(m, 1), np.int64)
    bits = np.zeros(B, np.uint8)
    evals = 0; ok = False; fp = 0; s = seed * 7919 + 13
    while evals < budget:
        ev, rs, good = sb.hc_arr_b(n_in, m, g, X, tgt, budget - evals, 20000, s, bits, burn)
        evals += ev
        if not good: break
        osel = sl.decode_arr(bits, n_in, m, g, gu, gv, gt, ns)
        mm = Mealy(n_in, m, [(int(gu[j]), int(gv[j]), int(gt[j])) for j in range(g)], [int(x) for x in ns[:m]], int(osel))
        if verify(task, mm): ok = True; break
        fp += 1; s += 1
    return dict(group="A22", task=task, m=m, g=g, bits=B, method="HCA", burn=burn, seed=seed, ok=ok, evals=evals, false_pos=fp,
                status="found" if ok else ("false_positive_budget" if fp else "budget"), secs=time.time() - t0)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--spec", required=True); ap.add_argument("--burn", type=int, default=8)
    ap.add_argument("--seeds", type=int, default=5); ap.add_argument("--budget", type=float, default=5e7)
    ap.add_argument("--procs", type=int, default=4); ap.add_argument("--out", required=True)
    a = ap.parse_args()
    jobs = []
    for sp in a.spec.split(","):
        t, m, g = sp.split(":")
        for s in range(a.seeds): jobs.append((t, int(m), int(g), s, int(a.budget), a.burn))
    out = open(a.out, "a")
    with Pool(a.procs) as p:
        for rec in p.imap_unordered(job, jobs, chunksize=1):
            out.write(json.dumps(rec) + "\n"); out.flush(); print(json.dumps(rec), flush=True)
