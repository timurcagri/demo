"""H11: automatic class selection by min description bits. Output: results/H11.jsonl"""
import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from multiprocessing import Pool
OOD = [24, 48, 96, 200]


def get(name):
    import circuit as C
    from run_phase1 import make_task
    if name == "xorwin4": return C.xorwin_k(4)
    if name == "lfsr4": return C.lfsr_k(4, {1, 2})
    if name == "mod3is0":
        from core import Machine, MachineTask
        return MachineTask(Machine([[s, (s + 1) % 3] for s in range(3)], [1, 0, 0]), "mod3is0")
    return make_task(name)


def job(args):
    name, seed = args
    from mdl_select import select, predict
    from core import MachineTask, sample_strings, sample_generic_train, label_seqs
    task = get(name); rng = np.random.default_rng(seed)
    if isinstance(task, MachineTask) or name in ("xorwin4", "lfsr4"):
        seqs = sample_strings(14 if name in ("xorwin4", "lfsr4") else 12, 200, rng)
        y = np.zeros(len(seqs), dtype=np.int64)
        for l in set(len(q) for q in seqs if q):
            ids = [i for i, q in enumerate(seqs) if len(q) == l]
            y[ids] = task(np.array([seqs[i] for i in ids], dtype=np.int64).reshape(len(ids), l))
    else:
        seqs = sample_generic_train(task, 12, 300, rng); y = label_seqs(task, seqs)
    t0 = time.time()
    cands, costs = select(seqs, y, flat_kmax=10, flat_budget=200_000, circ_budget=100_000, circ_max_regs=4, circ_max_gates=6, max_seconds=90)
    rec = dict(task=name, seed=seed, costs=costs, seconds=time.time() - t0,
               candidates=[dict(kind=c[0], bits=c[1], info=c[3]) for c in cands])
    orng = np.random.default_rng(10_000 + seed)
    for c in cands:
        acc = {}
        for l in OOD:
            X = task.sample(l, 1000, orng); acc[l] = float((predict(c, X) == task(X)).mean())
        for d in rec["candidates"]:
            if d["kind"] == c[0]: d["ood"] = acc
    rec["selected"] = cands[0][0] if cands else None
    return rec


if __name__ == "__main__":
    jobs = [(t, s) for t in (sys.argv[1:] or ["parity", "window3", "xorwin4", "lfsr4", "dyck1", "anbn"]) for s in (0, 1)]
    out = "results/H11_mod3is0.jsonl" if sys.argv[1:] else "results/H11.jsonl"; open(out, "w").close()
    with Pool(2) as pool, open(out, "a") as f:
        for rec in pool.imap_unordered(job, jobs):
            f.write(json.dumps(rec, default=str) + "\n"); f.flush()
            print(rec["task"], rec["seed"], "->", rec["selected"], round(rec["seconds"]), "s", flush=True)
    print("DONE")
