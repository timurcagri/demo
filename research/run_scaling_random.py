"""Completes P3/P4/P5: hill climbing and soft-FSM (GD) on UNSTRUCTURED random machines, K=4,8,16, same machines/data as the flat-SAT control."""
import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
import numpy as np, torch
torch.set_num_threads(1)
from core import random_machine, MachineTask, sample_strings, equivalent
from m_evo import hill_climb
from m_soft import train_softfsm
out = open("results/scaling_random.jsonl", "w")
for k in (2, 3, 4):
    for seed in range(3):
        rng = np.random.default_rng(seed); Kf = 2 ** k
        m_true = random_machine(Kf, rng); task = MachineTask(m_true, f"rand{Kf}")
        seqs = sample_strings(2 * k + 8, 40 * Kf, rng); y = task.label_seqs(seqs)
        for method in ("hill", "softfsm"):
            t0 = time.time()
            if method == "hill":
                r = hill_climb(seqs, y, Kf, 2, seed=seed, budget=1_000_000, patience=20000); cost = r["evals"]
            else:
                r = train_softfsm(seqs, y, Kf, 2, seed=seed, steps=1500); cost = r["steps"]
            m = r["machine"]; fit = r["status"] == "fit"
            exact = bool(equivalent(m, m_true)) if fit else None
            rec = dict(K=Kf, seed=seed, method=method, fit=fit, exact=exact, cost=int(cost), seconds=time.time() - t0, n_train=len(seqs))
            out.write(json.dumps(rec) + "\n"); out.flush(); print(rec, flush=True)
print("DONE")
