import json, sys, collections, numpy as np
fn = sys.argv[1] if len(sys.argv) > 1 else "../results/bfn_S1.jsonl"
R = [json.loads(l) for l in open(fn)]
d = collections.defaultdict(list)
for r in R: d[(r["task"], r["method"])].append(r)
tasks = []
for r in R:
    if r["task"] not in tasks: tasks.append(r["task"])
bits = {r["task"]: (r["bits"], r["m"], r["g"]) for r in R}
def cell(v):
    ok = [r for r in v if r["ok"]]
    key = "conflicts" if v[0]["method"] == "SAT" else "evals"
    if not ok: return f"0/{len(v)}", None
    xs = sorted(r[key] for r in ok)
    return f"{len(ok)}/{len(v)}", int(np.median(xs)), xs[0], xs[-1]
print("| task | (m,g) | bits | 2^bits | HC ok | HC median evals (min-max) | CD ok | CD median evals (min-max) | SAT ok | SAT median conflicts (min-max) |")
print("|---|---|---|---|---|---|---|---|---|---|")
for t in tasks:
    B, m, g = bits[t]
    row = [t, f"({m},{g})", str(B), f"{2.0**B:.1e}"]
    for me in ("HC", "CD", "SAT"):
        v = d.get((t, me))
        if not v: row += ["-", "-"]; continue
        c = cell(v)
        row.append(c[0])
        row.append("—" if c[1] is None else f"{c[1]:,} ({c[2]:,}–{c[3]:,})")
    print("| " + " | ".join(row) + " |")
