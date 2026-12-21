"""Phase G2: distill a trained net into a counter machine with a noise-tolerant (fewest-mismatch) search; compare OOD + cost per token."""
import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "src"))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from multiprocessing import Pool
OOD = [24, 48, 96, 200]
from run_phaseG import net_labels

def job(a):
    import torch; torch.set_num_threads(1)
    from run_phase1 import make_task
    from m_nn import train_nn
    from core import sample_generic_train, label_seqs
    from m_counter import counter_search_noisy, run_batch
    from m_evo import hill_climb
    name, kind, seed = a
    task = make_task(name)
    r = train_nn(kind, task, L=12, steps=4000, seed=seed, return_model=True)
    model = r["model"]
    rng = np.random.default_rng(500 + seed)
    seqs = [q for q in sample_generic_train(task, 12, 300, rng) if q]
    yt = label_seqs(task, seqs); yn = net_labels(model, seqs)
    rec = dict(task=name, kind=kind, seed=seed, agree=float((yt == yn).mean()), net_ood=r["ood"], net_params=r["params"])
    orng = np.random.default_rng(10_000 + seed)
    t0 = time.time(); b = counter_search_noisy(seqs, yn, k_max=2, max_err_frac=0.05)
    rec["counter_seconds"] = time.time() - t0
    if b:
        accs = {}
        for l in OOD:
            X = task.sample(l, 1000, orng)
            a_ = [float((run_batch(b["K"], h, X) == task(X)).mean()) for h in b["hits"]]
            accs[l] = dict(min=min(a_), max=max(a_))
        rec["counter"] = dict(K=b["K"], errors=b["errors"], n_hits=b["n_hits"], n_train=b["n_train"], ood=accs)
    else:
        rec["counter"] = None
    Kf = 8 if name == "dyck1" else 16
    h = hill_climb(seqs, yn, Kf, 2, seed=seed, budget=1_000_000)
    rec["flat_hill"] = dict(K=Kf, train_agree_with_net=h["train_acc"],
                            ood={l: float((h["machine"].run_batch(task.sample(l, 1000, orng)) == task(task.sample(l, 1000, orng))).mean()) for l in OOD})
    # fix the above (labels must come from the same X): recompute properly
    flat = {}
    for l in OOD:
        X = task.sample(l, 1000, orng); flat[l] = float((h["machine"].run_batch(X) == task(X)).mean())
    rec["flat_hill"]["ood"] = flat
    return rec

if __name__ == "__main__":
    jobs = [(t, k, s) for t in ("dyck1", "anbn") for k in ("lstm", "transformer") for s in range(3)]
    out = "results/phaseG2.jsonl"; open(out, "w").close()
    with Pool(3) as pool, open(out, "a") as f:
        for rec in pool.imap_unordered(job, jobs):
            f.write(json.dumps(rec, default=str) + "\n"); f.flush()
            c = rec["counter"]
            print(rec["task"], rec["kind"], rec["seed"], "agree=%.3f" % rec["agree"], "net@200=%.2f" % rec["net_ood"][200],
                  "| counter:", (c["K"], c["errors"], round(c["ood"][200]["min"], 3)) if c else None, "| flat-hill@200=%.2f" % rec["flat_hill"]["ood"][200], flush=True)
    print("DONE")
