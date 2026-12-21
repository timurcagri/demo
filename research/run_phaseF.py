"""Phase F: out-of-sample test of the frozen cost-vs-bits fit on random irredundant circuits."""
import json, sys, os, time, warnings
warnings.filterwarnings("ignore")
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "src"))
import numpy as np
from multiprocessing import Pool
FIT = (0.0454, 0.83)
OKTT = [1, 2, 4, 6, 7, 8, 9, 11, 13, 14]   # truth tables depending on both inputs


def random_circuit(m, g, rng):
    from circuit import Circuit
    W0 = 1 + m
    gates = []
    for j in range(g):
        u, v = sorted(rng.choice(W0 + j, size=2, replace=False))
        gates.append((int(u), int(v), int(rng.choice(OKTT))))
    W = W0 + g
    ns = [int(rng.integers(0, W)) for _ in range(m)]
    osel = int(rng.integers(W0 if g else 0, W))
    return Circuit(m, gates, ns, osel)


def irredundant(c):
    W0 = 1 + c.m
    used = set(c.ns) | {c.osel}
    for j in range(c.g - 1, -1, -1):
        if W0 + j in used:
            used |= {c.gates[j][0], c.gates[j][1]}
    return all(W0 + j in used for j in range(c.g)) and all(1 + i in used for i in range(c.m))


def gen_tasks(n, seed=777):
    from circuit import CircuitTask
    rng = np.random.default_rng(seed); out = []
    tries = 0
    while len(out) < n and tries < 20000:
        tries += 1
        m = int(rng.integers(2, 6)); g = int(rng.integers(1, 8))
        c = random_circuit(m, g, rng)
        if not irredundant(c): continue
        t = CircuitTask(c, f"rc{len(out)}")
        X = rng.integers(0, 2, size=(2000, 12)); p = float(t(X).mean())
        if not (0.2 <= p <= 0.8) or t.min_states < 4: continue
        out.append((m, g, c, t))
    return out


def job(i):
    from circuit import synthesize_circuit, exactness
    from core import sample_strings
    m, g, c, task = TASKS[i]
    rng = np.random.default_rng(1000 + i)
    seqs = [q for q in sample_strings(14, 200, rng) if q]
    y = np.zeros(len(seqs), dtype=np.int64)
    for l in set(len(q) for q in seqs):
        ids = [k for k, q in enumerate(seqs) if len(q) == l]
        y[ids] = task(np.array([seqs[k] for k in ids], dtype=np.int64).reshape(len(ids), l))
    bits = c.describe_bits(); t0 = time.time()
    r = synthesize_circuit(seqs, y, m, g, conf_budget=2_000_000)
    rec = dict(i=i, m=m, g=g, bits=bits, flat_K=task.min_states, status=r["status"], conflicts=r["conflicts"], seconds=time.time() - t0,
               pred_log10=FIT[0] * bits + FIT[1])
    if r["status"] == "sat":
        e, tot, e200 = exactness(r["circuit"], task, np.random.default_rng(5))
        rec.update(exact=(e == 0 and e200 == 0), err200=e200)
    return rec


TASKS = None
if __name__ == "__main__":
    TASKS = gen_tasks(16)
    print("tasks:", [(m, g, c.describe_bits(), t.min_states) for m, g, c, t in TASKS], flush=True)
    out = "results/phaseF.jsonl"; open(out, "w").close()
    with Pool(4) as pool, open(out, "a") as f:
        for rec in pool.imap_unordered(job, range(len(TASKS))):
            f.write(json.dumps(rec) + "\n"); f.flush(); print(rec, flush=True)
    print("DONE")
