"""Regenerates figures/cost_vs_bits.png from results/phaseC.jsonl and results/phaseF.jsonl (colors: validated default palette slots 1-3)."""
import json, math, numpy as np
import matplotlib; matplotlib.use("Agg")
import matplotlib.pyplot as plt
rows = [json.loads(l) for l in open("results/phaseC.jsonl")]
F = [json.loads(l) for l in open("results/phaseF.jsonl")]
S = [r for r in rows if r["kind"] == "struct" and r["method"] in ("circ", "flat") and "error" not in r]
flatbits = lambda K: K * 2 * math.ceil(math.log2(K)) + K
BUDGET = 2e6
flat_ok = [(r["bits"], max(r["conflicts"], 1)) for r in S if r["method"] == "flat" and r.get("exact")]
circ_ok = [(r["bits"], max(r["conflicts"], 1)) for r in S if r["method"] == "circ" and r.get("exact")]
flat_bud = [(flatbits(r["flat_K"]), BUDGET) for r in S if r["method"] == "flat" and r["status"] == "budget"]
circ_bud = [(r["circ_bits"], BUDGET) for r in S if r["method"] == "circ" and r["status"] == "budget"]
held = [(r["bits"], max(r["conflicts"], 1)) for r in F]
BLUE, ORANGE, AQUA, INK, INK2, GRID, SURF = "#257de0", "#f47230", "#00b894", "#191919", "#666666", "#e8e8e8", "#ffffff"
fig, ax = plt.subplots(figsize=(9.2, 5.4), dpi=200); fig.patch.set_facecolor(SURF); ax.set_facecolor(SURF)
xs = np.linspace(0, 128, 50); ax.plot(xs, 10 ** (0.0454 * xs + 0.83), color=INK2, lw=1, ls=(0, (4, 3)), zorder=1)
x2 = np.linspace(128, 360, 30); ax.plot(x2, 10 ** (0.0454 * x2 + 0.83), color=INK2, lw=0.8, ls=(0, (1, 3)), alpha=0.6, zorder=1)
ax.axhline(BUDGET, color=INK2, lw=0.8, zorder=0)
def sc(pts, c, m, label, filled=True, s=46):
    if pts:
        x, y = zip(*pts)
        ax.scatter(x, y, s=s, marker=m, facecolor=c if filled else SURF, edgecolor=c if not filled else SURF, linewidth=1.6 if not filled else 1.2, zorder=3, label=label)
sc(flat_ok, BLUE, "s", "Flat table, exact"); sc(circ_ok, ORANGE, "o", "Circuit, exact (training families)")
sc(held, AQUA, "^", "Random circuits (held-out test)", s=54)
sc(flat_bud, BLUE, "s", "Flat table, budget exhausted", filled=False); sc(circ_bud, ORANGE, "o", "Circuit, budget exhausted", filled=False)
ax.set_yscale("log"); ax.set_ylim(0.7, 1.5e7); ax.set_xlim(-5, 380)
ax.set_xlabel("Program description length (bits; my own encoding for each class)", color=INK2, fontsize=10)
ax.set_ylabel("SAT conflicts to find the exact program", color=INK2, fontsize=10)
ax.grid(axis="y", color=GRID, lw=0.7); ax.set_axisbelow(True)
for sp in ("top", "right"): ax.spines[sp].set_visible(False)
for sp in ("left", "bottom"): ax.spines[sp].set_color("#cfcfcf")
ax.tick_params(colors=INK2, labelsize=9, length=3)
ax.text(372, BUDGET * 1.25, "search budget: 2×10⁶ conflicts", ha="right", va="bottom", color=INK2, fontsize=8.5)
ax.text(142, 3.2e6, "fit made after the fact: ×10 per ≈22 bits\n(dotted part is unvalidated extrapolation)", color=INK2, fontsize=8.5, va="bottom", ha="left")
ax.text(150, 6.5e5, "flat K=16", color=BLUE, fontsize=8.5, ha="left", va="center")
ax.text(344, 1.3e6, "flat K=32", color=BLUE, fontsize=8.5, ha="right", va="top")
ax.text(92, 3.6e6, "counter-4 circuit", color="#b24c12", fontsize=8.5, ha="right", va="bottom")
ax.legend(loc="lower right", frameon=False, fontsize=8.5, labelcolor=INK, handletextpad=0.5, borderaxespad=0.4)
ax.set_title("Search cost climbs steeply with program size in both classes; held-out circuits land near the fit", loc="left", color=INK, fontsize=11, pad=12)
fig.text(0.01, 0.005, "Phase C (200 training strings per task) and Phase F (16 held-out random circuits, fit frozen beforehand). Flat runs at K≥16 that returned a non-exact machine are not plotted.", fontsize=7.5, color=INK2)
fig.tight_layout(rect=(0, 0.02, 1, 1)); fig.savefig("figures/cost_vs_bits.png"); print("saved")
