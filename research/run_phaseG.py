"""Phase G: distill a trained net into a program via exact class-selection search; compare OOD and per-token ops."""
import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from multiprocessing import Pool
OOD = [24, 48, 96, 200]

def net_labels(model, seqs):
    import torch
    y = np.zeros(len(seqs), dtype=np.int64)
    by = {}
    for i, q in enumerate(seqs): by.setdefault(len(q), []).append(i)
    model.eval()
    with torch.no_grad():
        for l, ids in by.items():
            if l == 0: continue   # empty string: use 0 (not defined for a net)
            X = torch.from_numpy(np.array([seqs[i] for i in ids], dtype=np.int64).reshape(len(ids), l))
            y[ids] = model(X).argmax(-1).numpy()
    return y

def job(a):
    import torch; torch.set_num_threads(1)
    from run_phase1 import make_task
    from m_nn import train_nn
    from core import sample_generic_train, label_seqs
    from mdl_select import select, predict
    name, kind, seed = a
    task = make_task(name)
    r = train_nn(kind, task, L=12, steps=4000, seed=seed, return_model=True)
    model = r["model"]
    rng = np.random.default_rng(500 + seed)
    seqs = [q for q in sample_generic_train(task, 12, 300, rng) if q]
    yt = label_seqs(task, seqs); yn = net_labels(model, seqs)
    agree = float((yt == yn).mean())
    rec = dict(task=name, kind=kind, seed=seed, net_ood=r["ood"], net_id=r["id"], agree=agree, net_params=r["params"])
    cands, costs = select(seqs, yn, flat_kmax=10, flat_budget=200_000, circ_budget=50_000, circ_max_regs=3, circ_max_gates=4, max_seconds=40)
    orng = np.random.default_rng(10_000 + seed)
    rec["costs"] = costs; rec["selected"] = cands[0][0] if cands else None
    rec["candidates"] = []
    for c in cands:
        acc = {}
        for l in OOD:
            X = task.sample(l, 1000, orng); acc[l] = float((predict(c, X) == task(X)).mean())
        rec["candidates"].append(dict(kind=c[0], bits=c[1], ood=acc))
    return rec

if __name__ == "__main__":
    jobs = [(t, k, s) for t in ("dyck1", "anbn") for k in ("lstm", "transformer") for s in range(3)]
    out = "results/phaseG.jsonl"; open(out, "w").close()
    with Pool(3) as pool, open(out, "a") as f:
        for rec in pool.imap_unordered(job, jobs):
            f.write(json.dumps(rec, default=str) + "\n"); f.flush()
            print(rec["task"], rec["kind"], rec["seed"], "agree=%.3f" % rec["agree"], "->", rec["selected"], [(c["kind"], round(c["ood"]["200"], 2)) for c in rec["candidates"]], flush=True)
    print("DONE")
