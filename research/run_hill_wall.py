import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
import numpy as np
from core import random_machine, MachineTask, sample_strings, equivalent
from m_evo import hill_climb
out = open("results/hill_wall.jsonl", "w")
for k in (5, 6):
    for seed in range(3):
        rng = np.random.default_rng(seed); Kf = 2 ** k
        m_true = random_machine(Kf, rng); task = MachineTask(m_true, f"rand{Kf}")
        seqs = sample_strings(2 * k + 8, 40 * Kf, rng); y = task.label_seqs(seqs)
        t0 = time.time()
        r = hill_climb(seqs, y, Kf, 2, seed=seed, budget=5_000_000, patience=50000)
        fit = r["status"] == "fit"
        rec = dict(K=Kf, seed=seed, fit=fit, exact=bool(equivalent(r["machine"], m_true)) if fit else None, evals=int(r["evals"]), train_acc=round(r["train_acc"], 4), seconds=round(time.time() - t0, 1), n_train=len(seqs))
        out.write(json.dumps(rec) + "\n"); out.flush(); print(rec, flush=True)
print("DONE")
