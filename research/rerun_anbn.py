import json, sys, os, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from multiprocessing import Pool
import run_phase1 as P
if __name__ == "__main__":
    jobs = [(m, "anbn", s) for s in range(5) for m in ("transformer", "lstm", "sat", "counter")]
    out = "results/phase1_anbn_v2.jsonl"; open(out, "w").close()
    with Pool(2) as pool, open(out, "a") as f:
        for i, rec in enumerate(pool.imap_unordered(P.job, jobs)):
            f.write(json.dumps(rec) + "\n"); f.flush(); print(i + 1, rec["method"], rec["seed"], round(rec["wall"]), flush=True)
