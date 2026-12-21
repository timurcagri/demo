"""A28 runner: ES (RNN neuroevolution), GA (population + crossover on bit programs), AP (HC with label noise + tolerance).
usage: python run_A28.py ES|GA|AP --spec TASK[:m:g],... --seeds 5 --budget N --out FILE"""
import sys, json, time, argparse
import numpy as np
from multiprocessing import Pool
from mealy import Mealy, pack
from tasks import SPECS, random_streams
from sat_transducer import verify_set
from run_S1 import verify, n_in_of
import search_local as sl
import evo

H = 8


def rnn_pred(th, H, n_in, Xb):
    S, T, _ = Xb.shape; Xf = Xb.astype(np.float64)
    o1 = H * n_in; o2 = o1 + H * H; o3 = o2 + H; o4 = o3 + H
    Wx = th[:o1].reshape(H, n_in); Wh = th[o1:o2].reshape(H, H); b = th[o2:o3]; wo = th[o3:o4]; bo = th[o4]
    h = np.zeros((S, H)); out = np.zeros((S, T), np.uint8)
    for t in range(T):
        h = np.tanh(Xf[:, t, :] @ Wx.T + h @ Wh.T + b); out[:, t] = (h @ wo + bo) > 0
    return out


def job(a):
    kind, task, m, g, seed, budget = a
    n_in = n_in_of(task); t0 = time.time()
    rec = dict(kind=kind, task=task, m=m, g=g, seed=seed)
    rng = np.random.default_rng(1000 + seed)
    Xb = random_streams(n_in, 64, 12, rng); Y = SPECS[task](Xb)
    Xe, Xr = verify_set(n_in, np.random.default_rng(5))
    if kind == "ES":
        th, ev, wr, ok = evo.es_rnn(H, n_in, Xb.astype(np.float64), Y.astype(np.float64), budget, seed)
        pe, pr = rnn_pred(th, H, n_in, Xe), rnn_pred(th, H, n_in, Xr)
        exact = bool((pe == SPECS[task](Xe)).all() and (pr == SPECS[task](Xr)).all())
        rec.update(evals=ev, train_ok=bool(ok), ok=exact, acc48=float((pr == SPECS[task](Xr)).mean()), params=H * n_in + H * H + 2 * H + 1)
    else:
        X = np.ascontiguousarray(np.stack([pack(Xb[:, :, i])[:, 0] for i in range(n_in)], 0))
        B = int(sl.code_bits_nb(n_in, m, g)); rec["bits"] = B
        bits = np.zeros(B, np.uint8)
        gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64); gt = np.zeros(max(g, 1), np.int64); ns = np.zeros(max(m, 1), np.int64)
        if kind == "GA":
            tgt = np.ascontiguousarray(pack(Y)[:, 0])
            ev, good = evo.ga_arr(n_in, m, g, X, tgt, budget, seed, 64, 3, 0.9, bits)
            rec.update(evals=ev, found=bool(good))
        else:                                      # AP: 5% label noise + tolerance
            nr = np.random.default_rng(7000 + seed)
            Yn = Y ^ (nr.random(Y.shape) < 0.05).astype(np.uint8)
            tgt = np.ascontiguousarray(pack(Yn)[:, 0])
            rec["noise_bits"] = int((Yn != Y).sum())
            ev, rs, good = evo.hc_arr_t(n_in, m, g, X, tgt, budget, 20000, seed * 7919 + 13, bits, 53)
            rec.update(evals=ev, found=bool(good))
        ok = False
        if rec["found"]:
            osel = sl.decode_arr(bits, n_in, m, g, gu, gv, gt, ns)
            mm = Mealy(n_in, m, [(int(gu[j]), int(gv[j]), int(gt[j])) for j in range(g)], [int(x) for x in ns[:m]], int(osel))
            from mealy import simulate_bits
            pr = simulate_bits(mm, Xr)
            rec["acc48"] = float((pr == SPECS[task](Xr)).mean())
            ok = verify(task, mm)
        rec["ok"] = bool(ok)
    rec["secs"] = time.time() - t0
    return rec


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("kind"); ap.add_argument("--spec", required=True)
    ap.add_argument("--seeds", type=int, default=5); ap.add_argument("--budget", type=float, default=5e7)
    ap.add_argument("--procs", type=int, default=3); ap.add_argument("--out", required=True)
    a = ap.parse_args()
    jobs = []
    for sp in a.spec.split(","):
        p = sp.split(":"); t = p[0]; m = int(p[1]) if len(p) > 1 else 0; g = int(p[2]) if len(p) > 2 else 0
        for s in range(a.seeds): jobs.append((a.kind, t, m, g, s, int(a.budget)))
    out = open(a.out, "a")
    with Pool(a.procs) as pool:
        for rec in pool.imap_unordered(job, jobs, chunksize=1):
            out.write(json.dumps(rec) + "\n"); out.flush(); print(json.dumps(rec), flush=True)
