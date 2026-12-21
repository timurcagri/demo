"""Phase C: structured families (flat table vs circuit class vs GD nets) + unstructured control.
Appends to results/phaseC.jsonl. Costs: SAT conflicts (hardware independent), seconds (4-way parallel load!)."""
import json, sys, time, os, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "src"))
import numpy as np
from multiprocessing import Pool

BUDGET = 2_000_000
N_TRAIN = 200


def get_task(fam, k):
    import circuit as C
    return {"window": lambda: C.window_k(k), "xorwin": lambda: C.xorwin_k(k), "counter": lambda: C.counter_k(k),
            "lfsr": lambda: C.lfsr_k(k, {1, k // 2} if k >= 4 else {1})}[fam]()


def train_data(task, n, L, rng, with_empty=True):
    from core import sample_strings
    seqs = sample_strings(L, n, rng)
    seqs = seqs if with_empty else [q for q in seqs if q]
    y = np.zeros(len(seqs), dtype=np.int64)
    for l in set(len(q) for q in seqs if q):
        ids = [i for i, q in enumerate(seqs) if len(q) == l]
        y[ids] = task(np.array([seqs[i] for i in ids], dtype=np.int64).reshape(len(ids), l))
    return seqs, y


def train_len(fam, k):
    return max(14, 2 ** k + 4) if fam == "counter" else max(14, 2 * k + 4)


def job(args):
    import torch
    torch.set_num_threads(1)
    kind = args[0]
    t0 = time.time()
    rec = dict(kind=kind, args=[str(a) for a in args[1:]])
    try:
        if kind == "struct":
            _, fam, k, method, seed = args
            task = get_task(fam, k)
            c = task.c
            rng = np.random.default_rng(seed)
            L = train_len(fam, k)
            rec.update(fam=fam, k=k, method=method, seed=seed, m=c.m, g=c.g, flat_K=task.min_states, L=L, circ_bits=c.describe_bits())
            if method == "circ":
                from circuit import synthesize_circuit, exactness
                seqs, y = train_data(task, N_TRAIN, L, rng, with_empty=False)
                r = synthesize_circuit(seqs, y, c.m, c.g, conf_budget=BUDGET)
                rec.update(status=r["status"], conflicts=r["conflicts"], clauses=r["clauses"], n_train=len(seqs))
                if r["status"] == "sat":
                    e, tot, e200 = exactness(r["circuit"], task, np.random.default_rng(5))
                    rec.update(err_le14=e, tot=tot, err200=e200, exact=(e == 0 and e200 == 0), bits=r["circuit"].describe_bits())
            elif method == "flat":
                from m_sat import synthesize
                from circuit import exactness
                seqs, y = train_data(task, N_TRAIN, L, rng, with_empty=True)
                r = synthesize(seqs, y, C=2, known_k=task.min_states, conf_budget=BUDGET)
                rec.update(status=r["status"], conflicts=r["conflicts"], n_train=len(seqs), pta=r["pta"])
                if r["machine"] is not None:
                    e, tot, e200 = exactness(r["machine"], task, np.random.default_rng(5))
                    rec.update(err_le14=e, tot=tot, err200=e200, exact=(e == 0 and e200 == 0), bits=r["machine"].bits(2))
            elif method in ("lstm", "transformer"):
                from m_nn import train_nn
                r = train_nn(method, task, L=L, steps=4000, seed=seed)
                rec.update(id=r["id"], ood=r["ood"], params=r["params"], solved_at=r["solved_at"], tokens=r["tokens"])
        elif kind == "control":
            _, k, seed = args
            from core import random_machine, MachineTask
            from m_sat import synthesize
            from circuit import synthesize_circuit, exactness
            rng = np.random.default_rng(seed)
            Kf = 2 ** k
            m_true = random_machine(Kf, rng)
            task = MachineTask(m_true, f"rand{Kf}")
            seqs, y = train_data(task, 40 * Kf, 2 * k + 8, rng, with_empty=True)
            rec.update(k=k, seed=seed, K=Kf, n_train=len(seqs))
            r = synthesize(seqs, y, C=2, known_k=Kf, conf_budget=BUDGET)
            rec["flat"] = dict(status=r["status"], conflicts=r["conflicts"])
            if r["machine"] is not None:
                e, tot, e200 = exactness(r["machine"], task, np.random.default_rng(5))
                rec["flat"].update(exact=(e == 0 and e200 == 0), err200=e200)
            seqs2, y2 = [q for q in seqs if q], np.array([yy for q, yy in zip(seqs, y) if q])
            tot_conf, found = 0, None
            for g in range(0, 13):
                for m in (k, k + 1):
                    rr = synthesize_circuit(seqs2, y2, m, g, conf_budget=300_000)
                    tot_conf += rr["conflicts"]
                    if rr["status"] == "sat":
                        e, tot, e200 = exactness(rr["circuit"], task, np.random.default_rng(5))
                        found = dict(m=m, g=g, exact=(e == 0 and e200 == 0), err200=e200)
                        break
                if found: break
                if time.time() - t0 > 900: break
            rec["circ"] = dict(found=found, total_conflicts=tot_conf, g_reached=g)
    except Exception as e:
        import traceback
        rec["error"] = f"{type(e).__name__}: {e}"; rec["tb"] = traceback.format_exc()[-400:]
    rec["wall"] = time.time() - t0
    return rec


if __name__ == "__main__":
    jobs = []
    for fam, ks in [("window", [2, 3, 4, 5, 6, 7, 8]), ("xorwin", [2, 3, 4, 5, 6, 7, 8]), ("lfsr", [3, 4, 5, 6, 7, 8]), ("counter", [2, 3, 4])]:
        for k in ks:
            jobs.append(("struct", fam, k, "circ", 0)); jobs.append(("struct", fam, k, "circ", 1))
            if (1 << k) <= 64 or fam in ("lfsr",) and k <= 6:
                jobs.append(("struct", fam, k, "flat", 0))
            if k in (3, 4, 6, 8) or (fam == "counter"):
                for s in range(3):
                    jobs.append(("struct", fam, k, "lstm", s))
                jobs.append(("struct", fam, k, "transformer", 0))
    for k in (2, 3, 4):
        for s in range(3):
            jobs.append(("control", k, s))
    out = os.path.join(os.path.dirname(__file__), "results", "phaseC.jsonl")
    open(out, "w").close()
    t0 = time.time()
    with Pool(4) as pool, open(out, "a") as f:
        for i, rec in enumerate(pool.imap_unordered(job, jobs, chunksize=1)):
            f.write(json.dumps(rec) + "\n"); f.flush()
            print(f"[{i+1}/{len(jobs)}] {rec['kind']} {rec['args']} {rec['wall']:.0f}s {rec.get('error','')}", flush=True)
    print("DONE", time.time() - t0)
