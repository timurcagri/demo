import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from run_H11 import get
from run_tower import window_stage
from core import MachineTask, sample_strings, sample_generic_train, label_seqs
from m_sat import synthesize
from m_counter import counter_search, run_batch
OOD = [24, 48, 96, 200]

def val_set(task, rng):
    Xs = [(l, task.sample(l, 40, rng)) for l in (14, 16, 18, 20, 22, 24)]
    return [(l, X, task(X)) for l, X in Xs]

def acc_on(pred_fn, V):
    return float(np.mean(np.concatenate([(pred_fn(X) == y) for l, X, y in V])))

def run(name, seed):
    task = get(name); rng = np.random.default_rng(seed)
    if isinstance(task, MachineTask) or name in ("xorwin4", "lfsr4"):
        seqs = sample_strings(14 if name in ("xorwin4", "lfsr4") else 12, 200, rng)
        y = np.zeros(len(seqs), dtype=np.int64)
        for l in set(len(q) for q in seqs if q):
            ids = [i for i, q in enumerate(seqs) if len(q) == l]
            y[ids] = task(np.array([seqs[i] for i in ids], dtype=np.int64).reshape(len(ids), l))
    else:
        seqs = sample_generic_train(task, 12, 300, rng); y = label_seqs(task, seqs)
    V = val_set(task, np.random.default_rng(777 + seed)); orng = np.random.default_rng(10_000 + seed)
    rec = dict(task=name, seed=seed, stages=[]); cpu = 0.0
    def ood_of(pred_fn): return {l: float((pred_fn(X := task.sample(l, 1000, orng)) == task(X)).mean()) for l in OOD}
    t = time.process_time(); w, table = window_stage(seqs, y); dt = time.process_time() - t; cpu += dt
    if w is not None:
        pf = lambda X: np.array([table.get(tuple(r[-w:]), 0) for r in X])
        va = acc_on(pf, V); rec["stages"].append(dict(stage="S1", cpu=dt, consistent=True, val=va))
        if va >= 0.99: rec.update(found="S1", ood=ood_of(pf), cpu=cpu); return rec
    else: rec["stages"].append(dict(stage="S1", cpu=dt, consistent=False))
    t = time.process_time(); r = synthesize(seqs, y, C=2, k_max=10, conf_budget=200_000); dt = time.process_time() - t; cpu += dt
    if r["machine"] is not None:
        pf = lambda X: r["machine"].run_batch(X); va = acc_on(pf, V); rec["stages"].append(dict(stage="S2", cpu=dt, consistent=True, val=va, K=r["K"]))
        if va >= 0.99: rec.update(found="S2", ood=ood_of(pf), cpu=cpu); return rec
    else: rec["stages"].append(dict(stage="S2", cpu=dt, consistent=False))
    t = time.process_time(); c = counter_search(seqs, y, k_max=2); dt = time.process_time() - t; cpu += dt
    if c["status"] == "found":
        best = None
        for h in c["hits"]:
            pf = (lambda hh: (lambda X: run_batch(c["K"], hh, X)))(h); va = acc_on(pf, V)
            if best is None or va > best[0]: best = (va, pf)
        rec["stages"].append(dict(stage="S3", cpu=dt, consistent=True, val=best[0], K=c["K"]))
        if best[0] >= 0.99: rec.update(found="S3", ood=ood_of(best[1]), cpu=cpu); return rec
    else: rec["stages"].append(dict(stage="S3", cpu=dt, consistent=False))
    rec.update(found=None, cpu=cpu); return rec

if __name__ == "__main__":
    out = open("results/tower2.jsonl", "w")
    for name in ["window3", "parity", "mod3is0", "xorwin4", "lfsr4", "dyck1", "anbn"]:
        for seed in (0, 1):
            rec = run(name, seed); out.write(json.dumps(rec, default=str) + "\n"); out.flush()
            print(name, seed, rec["found"], "OOD@200=%s" % (round(rec["ood"][200], 3) if rec.get("ood") else None), [(s["stage"], round(s["cpu"], 2), s["consistent"], round(s.get("val", -1), 2)) for s in rec["stages"]], flush=True)
