import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from run_H11 import get
from core import MachineTask, sample_strings, sample_generic_train, label_seqs
from m_sat import synthesize
from m_counter import counter_search, run_batch
OOD = [24, 48, 96, 200]

def window_stage(seqs, y, wmax=6):
    for w in range(1, wmax + 1):
        table, ok = {}, True
        for q, lab in zip(seqs, y):
            key = tuple(([0] * max(0, w - len(q)) + list(q))[-w:])
            if table.setdefault(key, int(lab)) != int(lab): ok = False; break
        if ok: return w, table
    return None, None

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
    orng = np.random.default_rng(10_000 + seed)
    rec = dict(task=name, seed=seed, stages=[])
    cum = 0.0
    # S1
    t = time.process_time(); w, table = window_stage(seqs, y); dt = time.process_time() - t; cum += dt
    rec["stages"].append(dict(stage="S1-window", cpu=dt, found=w is not None, w=w))
    if w is not None:
        acc = {}
        for l in OOD:
            X = task.sample(l, 1000, orng)
            pred = np.array([table.get(tuple(r[-w:]), 0) for r in X]); acc[l] = float((pred == task(X)).mean())
        rec["found_stage"] = "S1"; rec["ood"] = acc; rec["cum_cpu"] = cum; return rec
    # S2
    t = time.process_time(); r = synthesize(seqs, y, C=2, k_max=10, conf_budget=200_000); dt = time.process_time() - t; cum += dt
    rec["stages"].append(dict(stage="S2-flat", cpu=dt, found=r["machine"] is not None, K=r["K"], conflicts=r["conflicts"]))
    flat_ood = None
    if r["machine"] is not None:
        flat_ood = {l: float((r["machine"].run_batch(task.sample(l, 1000, orng)) == task(task.sample(l, 1000, orng))).mean()) for l in OOD}
        fo = {}
        for l in OOD:
            X = task.sample(l, 1000, orng); fo[l] = float((r["machine"].run_batch(X) == task(X)).mean())
        rec["flat_ood_if_accepted"] = fo
    # S3
    t = time.process_time(); c = counter_search(seqs, y, k_max=2); dt = time.process_time() - t
    rec["stages"].append(dict(stage="S3-counter", cpu=dt, found=c["status"] == "found", K=c["K"]))
    rec["flat_found"] = r["machine"] is not None
    if c["status"] == "found":
        rec["counter_ood"] = {l: min(float((run_batch(c["K"], h, X) == task(X)).mean()) for h in c["hits"]) for l in OOD for X in [task.sample(l, 1000, orng)]}
    rec["found_stage"] = "S2" if r["machine"] is not None else ("S3" if c["status"] == "found" else None)
    rec["cum_cpu_S2"] = cum; rec["cum_cpu_all"] = cum + dt
    return rec

if __name__ == "__main__":
    out = open("results/tower.jsonl", "w")
    for name in ["window3", "parity", "mod3is0", "xorwin4", "lfsr4", "dyck1", "anbn"]:
        for seed in (0, 1):
            rec = run(name, seed); out.write(json.dumps(rec, default=str) + "\n"); out.flush()
            print(name, seed, rec["found_stage"], [(s["stage"], round(s["cpu"], 3), s["found"]) for s in rec["stages"]], flush=True)
