import json, numpy as np, collections
rows=[json.loads(l) for l in open('../results/bfn_E3.jsonl')]
print("BLOAT: apps to find T7 (iface), by N distractors (3 seeds)")
by=collections.defaultdict(list)
for r in rows:
    if r['label']=='bloat': by[r['N']].append(r['apps'])
base=np.mean(by[0])
Ns=sorted(by); 
for N in Ns: print(f"  N={N:3d} lib={11+N:3d} apps {by[N]} mean {np.mean(by[N]):.0f} ratio vs N=0: {np.mean(by[N])/base:.1f}")
xs=np.array([N for N in Ns if N>=16]); ys=np.array([np.mean(by[N]) for N in Ns if N>=16])
sl=np.polyfit(np.log(xs),np.log(ys),1)[0]; print("  log-log slope for N>=16:", round(sl,2), " (pre-registered claim: >=1.5)")
sl2=np.polyfit(np.log(np.array([11+N for N in Ns])),np.log([np.mean(by[N]) for N in Ns]),1)[0]; print("  slope vs total library size (all N):", round(sl2,2))
print("WORKING SET (top-k by past usage, random tie-break): found? apps; recall = needed modules present")
for task in ("T7","T3mB"):
    for k in (8,12):
        rs=[r for r in rows if r['label']==f'ws{k}' and r['task']==task]
        f=[r for r in rs if r['found']]
        print(f"  {task} k={k}: found {len(f)}/{len(rs)}; median apps among found {np.median([r['apps'] for r in f]) if f else None}; N=0 bloat baseline {base:.0f}" )
        for r in rs[:0]: pass
