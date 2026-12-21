"""A15 E3-b control that was missing from the first E3 run: working set of k modules drawn AT RANDOM from the full library (no usage ranking)."""
import json, numpy as np
from run_E3 import build_library, distractor, run
acc, usage = build_library()
out = open("../results/bfn_E3_random.jsonl", "a")
rng = np.random.default_rng(777)
for N in (0, 64):
    for rep in range(30):
        dis = [distractor(rng, int(rng.integers(1, 3))) for _ in range(N)]
        pool = acc + dis
        for k in (8, 12):
            ws = [pool[i] for i in rng.permutation(len(pool))[:k]]
            for task in ("T7", "T3mB"):
                r = run(task, ws, f"rand{k}", dict(N=N, rep=rep, k=k)); out.write(json.dumps(r) + "\n")
rows = [json.loads(l) for l in open("../results/bfn_E3_random.jsonl")]
for N in (0, 64):
    for k in (8, 12):
        for task in ("T7", "T3mB"):
            rs = [r for r in rows if r['N'] == N and r['k'] == k and r['task'] == task]
            print(f"random working set N={N:2d} k={k:2d} {task:5s}: found {sum(r['found'] for r in rs)}/{len(rs)}")
