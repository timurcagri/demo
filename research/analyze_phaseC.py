import json, collections, numpy as np
rows = [json.loads(l) for l in open("results/phaseC.jsonl")]
errs = [r for r in rows if "error" in r]
print("jobs done:", len(rows), "errors:", len(errs), [e["error"][:100] for e in errs[:3]])
S = [r for r in rows if r["kind"] == "struct" and "error" not in r]
by = collections.defaultdict(list)
for r in S: by[(r["fam"], r["k"], r["method"])].append(r)
fams = ["window", "xorwin", "lfsr", "counter"]
print("\n=== Structured families: cost to an EXACT program (0 errors on all strings len<=14 and 1000 random len-200) ===")
print(f"{'family':8s} k  flatK  circ(m,g) | circ_conflicts  exact | flat_conflicts  status/exact | LSTM OOD@96 (3 seeds)   | Transformer OOD@96")
for fam in fams:
    for k in sorted(set(r["k"] for r in S if r["fam"] == fam)):
        c = by.get((fam, k, "circ"), []); f = by.get((fam, k, "flat"), []); l = by.get((fam, k, "lstm"), []); t = by.get((fam, k, "transformer"), [])
        any_ = (c or f or l or t)[0]
        cc = f"{np.median([r['conflicts'] for r in c]):>9.0f}" if c else "     -   "
        cex = f"{sum(bool(r.get('exact')) for r in c)}/{len(c)}" if c else "-"
        fc = ""
        if f:
            fr = f[0]; fc = f"{fr['conflicts']:>9d}  {fr['status']}/{fr.get('exact')}"
        lo = "  ".join(f"{r['ood']['96']:.2f}" for r in l) if l else "-"
        to = "  ".join(f"{r['ood']['96']:.2f}" for r in t) if t else "-"
        print(f"{fam:8s} {k}  {any_['flat_K']:>4d}   ({any_['m']},{any_['g']:>2d})  | {cc}    {cex:4s} | {fc:28s} | {lo:22s} | {to}")
print("\n=== Control: random UNSTRUCTURED machines with K=2^k flat states ===")
C = [r for r in rows if r["kind"] == "control" and "error" not in r]
for k in sorted(set(r["k"] for r in C)):
    for r in sorted([x for x in C if x["k"] == k], key=lambda x: x["seed"]):
        ci = r["circ"]["found"]
        print(f"k={k} K={r['K']} seed={r['seed']}  flat: {r['flat']['status']} conflicts={r['flat']['conflicts']} exact={r['flat'].get('exact')} | circuit: total_conflicts={r['circ']['total_conflicts']} found={ci}")
