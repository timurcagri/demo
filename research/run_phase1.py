"""Phase 1: every method x task x seed. Results appended to results/phase1.jsonl (one JSON per job)."""
import json, sys, time, os, itertools, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "src"))
import numpy as np
from multiprocessing import Pool

OOD_LENS = [24, 48, 96, 200]


def make_task(name):
    from core import parity, modk, window3, MachineTask, DyckTask, AnBnTask
    return {"parity": lambda: MachineTask(parity(), "parity"), "mod3": lambda: MachineTask(modk(3), "mod3"),
            "window3": lambda: MachineTask(window3(), "window3"), "dyck1": DyckTask, "anbn": AnBnTask}[name]()


def train_set(task, n, rng):
    from core import MachineTask, sample_strings, sample_generic_train, label_seqs
    seqs = sample_strings(12, n, rng) if isinstance(task, MachineTask) else sample_generic_train(task, 12, n, rng)
    return seqs, label_seqs(task, seqs)


def machine_ood(m, task, seed):
    rng = np.random.default_rng(10_000 + seed)
    out = {}
    for l in OOD_LENS:
        X = task.sample(l, 1000, rng)
        out[l] = float((m.run_batch(X) == task(X)).mean())
    return out


def job(args):
    import torch
    torch.set_num_threads(1)
    method, tname, seed = args
    from core import MachineTask, equivalent
    task = make_task(tname)
    rng = np.random.default_rng(seed)
    t0 = time.time()
    rec = dict(method=method, task=tname, seed=seed)
    try:
        if method in ("transformer", "lstm"):
            from m_nn import train_nn
            r = train_nn(method, task, L=12, steps=4000, seed=seed)
            rec.update(id=r["id"], ood=r["ood"], params=r["params"], seconds=r["seconds"], tokens=r["tokens"], solved_at=r["solved_at"], bits=r["params"] * 32)
        elif method == "counter":
            from m_counter import counter_search, run_batch
            seqs, y = train_set(task, 300, rng)
            r = counter_search(seqs, y, k_max=2)
            rec.update(status=r["status"], K=r["K"], seconds=r["seconds"], machines=int(r["machines_enumerated"]), n_consistent=int(r.get("n_hits", 0) or 0), n_train=len(seqs))
            if r["status"] == "found":
                orng = np.random.default_rng(10_000 + seed)
                ood = {}
                for l in OOD_LENS:
                    X = task.sample(l, 1000, orng)
                    ood[l] = min(float((run_batch(r["K"], h, X) == task(X)).mean()) for h in r["hits"])  # worst consistent machine
                rec["ood"] = ood
        else:
            n = 300 if tname in ("dyck1", "anbn") else 200
            seqs, y = train_set(task, n, rng)
            C = task.n_classes
            Ktrue = task.min_states if task.min_states else None
            if method == "sat":
                from m_sat import synthesize
                r = synthesize(seqs, y, C=C, k_max=18, conf_budget=1_000_000)
                rec.update(status=r["status"], K=r["K"], conflicts=r["conflicts"], seconds=r["seconds"], n_train=len(seqs))
                m = r["machine"]
            elif method == "softfsm":
                from m_soft import train_softfsm
                K = Ktrue or (8 if tname == "dyck1" else 16)
                r = train_softfsm(seqs, y, K, C, seed=seed, steps=1500)
                rec.update(status=r["status"], K=K, steps=r["steps"], token_steps=r["token_steps"], seconds=r["seconds"], n_train=len(seqs))
                m = r["machine"]
            elif method == "hill":
                from m_evo import hill_climb
                K = Ktrue or (8 if tname == "dyck1" else 16)
                r = hill_climb(seqs, y, K, C, seed=seed, budget=1_000_000)
                rec.update(status=r["status"], K=K, evals=r["evals"], token_steps=r["token_steps"], seconds=r["seconds"], n_train=len(seqs))
                m = r["machine"]
            if m is not None and rec["status"] in ("sat", "fit"):
                rec["ood"] = machine_ood(m, task, seed)
                rec["bits"] = m.bits(C)
                if isinstance(task, MachineTask):
                    rec["exact"] = bool(equivalent(m, task.m))
    except Exception as e:
        rec["error"] = f"{type(e).__name__}: {e}"
    rec["wall"] = time.time() - t0
    return rec


if __name__ == "__main__":
    tasks = ["parity", "mod3", "window3", "dyck1", "anbn"]
    seeds = range(5)
    jobs = []
    for t in tasks:
        for s in seeds:
            for m in ("transformer", "lstm", "sat", "counter"):
                jobs.append((m, t, s))
            if t != "anbn":
                jobs.append(("softfsm", t, s)); jobs.append(("hill", t, s))
    out = os.path.join(os.path.dirname(__file__), "results", "phase1.jsonl")
    open(out, "w").close()
    t0 = time.time()
    with Pool(4) as pool, open(out, "a") as f:
        for i, rec in enumerate(pool.imap_unordered(job, jobs, chunksize=1)):
            f.write(json.dumps(rec) + "\n"); f.flush()
            print(f"[{i+1}/{len(jobs)}] {rec['method']:11s} {rec['task']:8s} s{rec['seed']} {rec['wall']:.0f}s {rec.get('error','')}", flush=True)
    print("DONE", time.time() - t0)
