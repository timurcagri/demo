"""Figure for Part III: cost to find a verified program vs program size in bits, per method. Raw data: results/*.jsonl"""
import json, collections, os, numpy as np
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
R = "../results/"
def load(fn): return [json.loads(l) for l in open(R + fn)] if os.path.exists(R + fn) else []
def med_points(rows, method, key, pat=None):
    d = collections.OrderedDict()
    for r in rows:
        if r["method"] != method: continue
        if pat is not None and r.get("patience", 20000) != pat: continue
        d.setdefault((r["task"], r["m"], r["g"]), []).append(r)
    pts, miss = [], []
    for k, v in d.items():
        ok = sorted(r[key] for r in v if r["ok"])
        if len(ok) * 2 > len(v): pts.append((v[0]["bits"], max(1, float(np.median(ok)))))
        else: miss.append(v[0]["bits"])
    return pts, miss
S1 = load("bfn_S1.jsonl"); X1 = load("bfn_A21_X1.jsonl"); X3 = load("bfn_A21_X3.jsonl"); X4 = load("bfn_A21_X4.jsonl"); X5 = load("bfn_A21_X5.jsonl")
hc = med_points([dict(r, method="HC") if r["method"] == "HC" else r for r in S1], "HC", "evals")[0] \
   + med_points(X3 + X4 + X5, "HCA", "evals", 20000)[0]
hc_miss = med_points(X4, "HCA", "evals", 20000)[1]
sat = med_points(S1, "SAT", "conflicts")[0] + med_points(X3, "SAT", "conflicts")[0]
for l in open(R + "bfn_E1_flat.jsonl"):
    r = json.loads(l)
    if r["status"] == "sat": sat.append((r["bits"], max(1, r["conflicts"])))
rs, rs_miss = med_points(X1, "RS", "evals")
BLUE, ORANGE, AQUA, GRAY, INK, INK2, VIOLET = "#257de0", "#f47230", "#00b894", "#9c9c9c", "#191919", "#666666", "#6a4ce2"
A23 = load("bfn_A23.jsonl"); A25 = load("bfn_A25.jsonl"); A27 = load("bfn_A27.jsonl")
default = {}
for rows in (X3, X4, X5):
    d = collections.OrderedDict()
    for r in rows:
        if r["method"] == "HCA" and r.get("patience", 20000) == 20000: d.setdefault((r["task"], r["m"], r["g"]), []).append(r)
    for k, v in d.items():
        ok = sorted(r["evals"] for r in v if r["ok"])
        if len(ok) * 2 > len(v): default[k] = float(np.median(ok))
tuned = []
best = {}
for rows in (A23, A25, A27):
    d = collections.OrderedDict()
    for r in rows:
        if r["method"] == "HCA" and r["patience"] >= 200000: d.setdefault((r["task"], r["m"], r["g"], r["patience"]), []).append(r)
    for k, v in d.items():
        ok = sorted(r["evals"] for r in v if r["ok"])
        if len(ok) * 2 > len(v):
            kk = k[:3]; val = (v[0]["bits"], float(np.median(ok)))
            if kk not in best or val[1] < best[kk][1]: best[kk] = val
for kk, val in best.items():
    if kk not in default or val[1] < 0.8 * default[kk]: tuned.append(val)
fig, ax = plt.subplots(figsize=(8.6, 5.4), dpi=160)
xs = np.linspace(8, 230, 400)
ax.plot(xs, 2.0 ** xs, color=GRAY, lw=1.8, ls="--", zorder=1, label="brute-force full scan, 2$^{bits}$ (leaves the chart at 37 bits)")
def sc(pts, c, mk, lab, **kw):
    if not pts: return
    x, y = zip(*sorted(pts)); ax.scatter(x, y, s=38, c=c, marker=mk, edgecolors="white", linewidths=0.8, zorder=3, label=lab, **kw)
sc(rs, ORANGE, "s", "random sampling (solved)")
sc(hc, BLUE, "o", "HC bit-flip, patience 20,000")
if tuned:
    x, y = zip(*sorted(tuned)); ax.scatter(x, y, s=60, facecolors="none", edgecolors=VIOLET, linewidths=1.6, marker="o", zorder=4, label="HC, tuned patience (A23/A25/A27; 225 bits: 5×10$^8$ budget)")
sc(sat, AQUA, "D", "SAT, conflicts")
ax.scatter(rs_miss, [5e7] * len(rs_miss), s=44, facecolors="none", edgecolors=ORANGE, marker="^", zorder=3, label="not solved within 5×10$^7$ (random sampling)")
ax.scatter(hc_miss, [5e7] * len(hc_miss), s=44, facecolors="none", edgecolors=BLUE, marker="^", zorder=3, label="not solved within 5×10$^7$ (HC, patience 20,000)")
ax.axhline(5e7, color=GRAY, lw=0.8, ls=":", zorder=0)
ax.set_yscale("log"); ax.set_xlim(5, 232); ax.set_ylim(0.8, 3e11)
ax.set_xlabel("program size (bits of the raw code)", color=INK2); ax.set_ylabel("cost (evaluations; SAT: conflicts)", color=INK2)
for s_ in ("top", "right"): ax.spines[s_].set_visible(False)
for s_ in ("left", "bottom"): ax.spines[s_].set_color("#c8c8c8")
ax.tick_params(colors=INK2); ax.grid(axis="y", color="#ececec", lw=0.8); ax.set_axisbelow(True)
ax.legend(frameon=False, fontsize=7.6, loc="upper left", labelcolor=INK2)
ax.set_title("What replaces brute force over the same raw-bit programs (medians of 5 seeds)", color=INK, fontsize=11, loc="left")
fig.tight_layout(); os.makedirs("../figures", exist_ok=True); fig.savefig("../figures/part3_cost_vs_bits.png")
print("saved", len(hc), len(sat), len(rs), len(hc_miss), len(rs_miss), len(tuned))
