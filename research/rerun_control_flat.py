import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
import numpy as np
from core import random_machine, MachineTask, sample_strings
from m_sat import synthesize
from circuit import exactness
out = open("results/control_flat_v2.jsonl", "w")
for k in (2, 3, 4):
    for seed in range(3):
        rng = np.random.default_rng(seed)
        Kf = 2 ** k
        m_true = random_machine(Kf, rng); task = MachineTask(m_true, f"rand{Kf}")
        seqs = sample_strings(2 * k + 8, 40 * Kf, rng)
        y = task.label_seqs(seqs)            # correct empty-string label
        r = synthesize(seqs, y, C=2, known_k=Kf, conf_budget=2_000_000)
        rec = dict(k=k, K=Kf, seed=seed, status=r["status"], conflicts=r["conflicts"], n_train=len(seqs), seconds=r["seconds"])
        if r["machine"] is not None:
            e, tot, e200 = exactness(r["machine"], task, np.random.default_rng(5)); rec.update(exact=(e == 0 and e200 == 0), err200=e200)
        out.write(json.dumps(rec) + "\n"); out.flush(); print(rec, flush=True)
print("DONE")
