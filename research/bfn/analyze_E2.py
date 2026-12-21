import json, collections
rows=[json.loads(l) for l in open('../results/bfn_E2.jsonl')]
t=[r for r in rows if r.get('mode')!='samples']
print("TASKS (20000-seq pool, 3000 steps, train len 8): seq-exact @8/@16/@32/@64")
for r in t: print(f"  {r['task']:6s} {r['kind']:5s} loss {r['final_loss']:.3f}  {r['exact@8']:.3f} {r['exact@16']:.3f} {r['exact@32']:.3f} {r['exact@64']:.3f}")
s=[r for r in rows if r.get('mode')=='samples']
print("SAMPLE EFFICIENCY (LSTM on ADD): n distinct train sequences (len 8) -> exact@64")
by=collections.defaultdict(list)
for r in s: by[r['n_seq']].append(r['exact@64'])
for n in sorted(by): print(f"  n={n:5d} ticks={n*8:6d}  {by[n]}")
