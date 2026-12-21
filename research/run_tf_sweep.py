"""Fairness check: can ANY reasonable transformer config fit ID and length-generalize on regular tasks? results/tf_sweep.jsonl"""
import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from multiprocessing import Pool
CFG = {"sin_d128_L3_lr3e-4": dict(d=128, layers=3, pos="sin", causal=False, lr=3e-4),
       "nope_causal_d128_L3": dict(d=128, layers=3, pos="none", causal=True, lr=1e-3),
       "sin_causal_d128_L3": dict(d=128, layers=3, pos="sin", causal=True, lr=1e-3)}

def job(a):
    import torch; torch.set_num_threads(1)
    from run_phase1 import make_task
    from m_nn import train_nn
    t, c = a; r = train_nn("transformer", make_task(t), L=12, steps=10000, seed=0, **CFG[c])
    return dict(task=t, cfg=c, id=r["id"], ood=r["ood"], solved_at=r["solved_at"], seconds=r["seconds"], params=r["params"])

if __name__ == "__main__":
    jobs = [(t, c) for t in ("parity", "mod3", "window3") for c in CFG]
    out = "results/tf_sweep.jsonl"; open(out, "w").close()
    with Pool(3) as pool, open(out, "a") as f:
        for rec in pool.imap_unordered(job, jobs):
            f.write(json.dumps(rec) + "\n"); f.flush(); print(rec["task"], rec["cfg"], rec["id"], rec["ood"], flush=True)
    print("DONE")
