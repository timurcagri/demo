"""S1 (A19): brute force vs local search (HC bit-flip, CD per-slot exact resynthesis) vs SAT, same program space, true (m,g) given.
usage: python run_S1.py [--tasks A,B] [--methods HC,CD,SAT] [--seeds 5] [--budget 50000000] [--out ../results/bfn_S1.jsonl]"""
import sys, json, time, argparse
import numpy as np
from multiprocessing import Pool
from mealy import Mealy, pack, simulate_bits
from bitcode import code_bits, decode
from tasks import SPECS, random_streams
from sat_transducer import synth_cegis, verify_set
import search_local as sl

SIZES = [("RUNPAR", 1, 1), ("SEEN1", 1, 1), ("DIFF", 1, 1), ("CLK3", 2, 1), ("ALLONE", 1, 2), ("CLK2XOR", 1, 2),
         ("NEG1", 1, 2), ("MOD4HI", 2, 3), ("MOD3Z", 2, 4), ("ADD", 1, 5), ("SUB", 1, 5), ("T3", 2, 5)]
N_IN = {"ADD": 2, "SUB": 2}   # everything else n_in = 1
T_TRAIN = 12; S_TRAIN = 64


def n_in_of(task):
    return SPECS[task].n_in


def train_data(task, seed, T=T_TRAIN):
    n_in = n_in_of(task)
    rng = np.random.default_rng(1000 + seed)
    Xb = random_streams(n_in, S_TRAIN, T, rng)
    X = np.stack([pack(Xb[:, :, i])[:, 0] for i in range(n_in)], 0)        # [n_in, T] uint64 (S=64 -> Wd=1)
    tgt = pack(SPECS[task](Xb))[:, 0]
    return np.ascontiguousarray(X), np.ascontiguousarray(tgt)


def verify(task, mm):
    n_in = n_in_of(task)
    spec = SPECS[task]
    Xe, Xr = verify_set(n_in, np.random.default_rng(5))
    return bool((simulate_bits(mm, Xe) == spec(Xe)).all() and (simulate_bits(mm, Xr) == spec(Xr)).all())


def job(a):
    task, m, g, method, seed, budget = a
    n_in = n_in_of(task)
    t0 = time.time()
    B = code_bits(n_in, m, g)
    rec = dict(task=task, n_in=n_in, m=m, g=g, bits=B, method=method, seed=seed)
    if method == "SAT":
        r = synth_cegis(SPECS[task], n_in, m, g, conf_budget=budget, seed=seed)
        rec.update(status=r["status"], ok=r["status"] == "sat", conflicts=r["conflicts"], iters=r["iters"], secs=time.time() - t0)
        if r["net"] is not None:
            rec["net"] = repr(r["net"])
        return rec
    X, tgt = train_data(task, seed)
    evals = 0; ok = False; false_pos = 0; restarts = 0; net = None
    s = seed * 7919 + 13
    while evals < budget:
        if method == "HC":
            code, ev, rs = sl.hc_run(n_in, m, g, B, X, tgt, budget - evals, 20000, s)
            evals += ev; restarts += rs
            if code < 0:
                break
            mm = decode(int(code), n_in, m, g)
        else:
            gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64)
            gt = np.zeros(max(g, 1), np.int64); ns = np.zeros(max(m, 1), np.int64)
            osel, ev, rs, good = sl.cd_run(n_in, m, g, X, tgt, budget - evals, s, gu, gv, gt, ns)
            evals += ev; restarts += rs
            if not good:
                break
            mm = Mealy(n_in, m, [(int(gu[j]), int(gv[j]), int(gt[j])) for j in range(g)], [int(x) for x in ns[:m]], int(osel))
        if verify(task, mm):
            ok = True; net = repr(mm); break
        false_pos += 1; s += 1
    rec.update(status="found" if ok else "budget", ok=ok, evals=evals, restarts=restarts, false_pos=false_pos,
               secs=time.time() - t0)
    if net: rec["net"] = net
    return rec


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--tasks", default=",".join(t for t, _, _ in SIZES))
    ap.add_argument("--methods", default="HC,CD,SAT")
    ap.add_argument("--seeds", type=int, default=5)
    ap.add_argument("--budget", type=int, default=50_000_000)
    ap.add_argument("--sat_budget", type=int, default=1_000_000)
    ap.add_argument("--procs", type=int, default=4)
    ap.add_argument("--out", default="../results/bfn_S1.jsonl")
    a = ap.parse_args()
    tasks = a.tasks.split(","); methods = a.methods.split(",")
    sz = {t: (m, g) for t, m, g in SIZES}
    jobs = []
    for t in tasks:
        for me in methods:
            for s in range(a.seeds):
                jobs.append((t, sz[t][0], sz[t][1], me, s, a.sat_budget if me == "SAT" else a.budget))
    # cheap local-search jobs first, SAT last
    jobs.sort(key=lambda j: (j[3] == "SAT", j[0]))
    out = open(a.out, "a")
    with Pool(a.procs) as p:
        for rec in p.imap_unordered(job, jobs):
            out.write(json.dumps(rec) + "\n"); out.flush()
            print(json.dumps({k: v for k, v in rec.items() if k != "net"}), flush=True)
