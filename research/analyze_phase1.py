import json, collections, numpy as np
rows = [json.loads(l) for l in open("results/phase1.jsonl")]
errs = [r for r in rows if "error" in r]
print("jobs:", len(rows), "errors:", len(errs), [e["error"][:80] for e in errs[:3]])
g = collections.defaultdict(list)
for r in rows: g[(r["task"], r["method"])].append(r)
def ood(r, l):
    o = r.get("ood") or {}
    return o.get(str(l), o.get(l))
print(f"{'task':8s} {'method':11s} n  solved  exact  OOD@24   OOD@200   cost(median)                 bits(median)")
for task in ["parity", "mod3", "window3", "dyck1", "anbn"]:
    for method in ["transformer", "lstm", "sat", "softfsm", "hill", "counter"]:
        rs = g.get((task, method), [])
        if not rs: continue
        if method in ("transformer", "lstm"):
            solved = sum(1 for r in rs if r.get("solved_at"))
            ex = "-"
            cost = f"steps/seconds: {np.median([r['solved_at']['step'] for r in rs if r.get('solved_at')] or [np.nan]):.0f} / {np.median([r['seconds'] for r in rs]):.0f}s"
            bits = np.median([r["bits"] for r in rs])
        else:
            solved = sum(1 for r in rs if r.get("status") in ("sat", "fit", "found"))
            exs = [r.get("exact") for r in rs if "exact" in r]
            ex = f"{sum(exs)}/{len(exs)}" if exs else "-"
            if method == "sat": cost = f"conflicts {np.median([r['conflicts'] for r in rs]):.0f}  K={sorted(set(r['K'] for r in rs if r.get('K')))}"
            elif method == "softfsm": cost = f"steps {np.median([r['steps'] for r in rs]):.0f}"
            elif method == "hill": cost = f"evals {np.median([r['evals'] for r in rs]):.0f}"
            else: cost = f"machines {np.median([r['machines'] for r in rs]):.0f}"
            bits = np.median([r["bits"] for r in rs if "bits" in r] or [np.nan])
        o24 = [ood(r, 24) for r in rs if ood(r, 24) is not None]; o200 = [ood(r, 200) for r in rs if ood(r, 200) is not None]
        f = lambda xs: f"{np.mean(xs):.3f}" if xs else "  -  "
        print(f"{task:8s} {method:11s} {len(rs)}  {solved}/{len(rs)}    {ex:5s}  {f(o24)}   {f(o200)}    {cost:42s} {bits}")
    print()
