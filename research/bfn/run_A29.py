"""A29 T2 (Luby restarts) and T3 (warm start from a related task's solution)."""
import sys, json, time, argparse
import numpy as np
from multiprocessing import Pool
from mealy import Mealy
from run_S1 import train_data, verify, n_in_of
import search_local as sl
import evo


def mk(n_in, m, g, bits):
    gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64); gt = np.zeros(max(g, 1), np.int64); ns = np.zeros(max(m, 1), np.int64)
    osel = sl.decode_arr(bits, n_in, m, g, gu, gv, gt, ns)
    return Mealy(n_in, m, [(int(gu[j]), int(gv[j]), int(gt[j])) for j in range(g)], [int(x) for x in ns[:m]], int(osel))


def job(a):
    kind = a[0]; t0 = time.time()
    if kind == "LUBY":
        _, task, m, g, seed, budget = a
        n_in = n_in_of(task); B = int(sl.code_bits_nb(n_in, m, g)); X, tgt = train_data(task, seed); bits = np.zeros(B, np.uint8)
        evals = 0; ok = False; s = seed * 7919 + 13; fp = 0
        while evals < budget:
            ev, rs, good = evo.hc_arr_luby(n_in, m, g, X, tgt, budget - evals, 2000, s, bits)
            evals += ev
            if not good: break
            if verify(task, mk(n_in, m, g, bits)): ok = True; break
            fp += 1; s += 1
        return dict(kind=kind, task=task, m=m, g=g, bits=B, seed=seed, ok=ok, evals=evals, false_pos=fp, secs=time.time() - t0)
    _, src, dst, m, g, seed, budget = a
    n_in = n_in_of(dst); assert n_in_of(src) == n_in
    B = int(sl.code_bits_nb(n_in, m, g)); s = seed * 7919 + 13
    Xs, ts = train_data(src, seed); bs = np.zeros(B, np.uint8)
    ev_s, rs, good = sl.hc_arr(n_in, m, g, Xs, ts, budget, 20000, s, bs)
    rec = dict(kind="WARM", src=src, dst=dst, m=m, g=g, bits=B, seed=seed, src_ok=bool(good), src_evals=ev_s)
    if not good: rec["ok"] = False; return rec
    Xd, td = train_data(dst, seed)
    bw = bs.copy()
    ev, rs, good = evo.hc_arr_w(n_in, m, g, Xd, td, budget, 20000, s, bw, True)
    rec["warm_ok"] = bool(good and verify(dst, mk(n_in, m, g, bw))); rec["warm_evals"] = ev
    bc = np.zeros(B, np.uint8)
    ev, rs, good = sl.hc_arr(n_in, m, g, Xd, td, budget, 20000, s, bc)
    rec["cold_ok"] = bool(good and verify(dst, mk(n_in, m, g, bc))); rec["cold_evals"] = ev
    rec["ok"] = rec["warm_ok"]; rec["secs"] = time.time() - t0
    return rec


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("kind"); ap.add_argument("--spec", required=True); ap.add_argument("--seeds", type=int, default=5)
    ap.add_argument("--budget", type=float, default=5e7); ap.add_argument("--procs", type=int, default=3); ap.add_argument("--out", required=True)
    o = ap.parse_args(); jobs = []
    for sp in o.spec.split(","):
        p = sp.split(":")
        for s in range(o.seeds):
            if o.kind == "LUBY": jobs.append(("LUBY", p[0], int(p[1]), int(p[2]), s, int(o.budget)))
            else: jobs.append(("WARM", p[0], p[1], int(p[2]), int(p[3]), s, int(o.budget)))
    out = open(o.out, "a")
    with Pool(o.procs) as pool:
        for rec in pool.imap_unordered(job, jobs, chunksize=1):
            out.write(json.dumps(rec) + "\n"); out.flush(); print(json.dumps(rec), flush=True)
