"""E1-f: flat whole-program SAT when (m,g) is NOT known: scan sizes by increasing m+g (ties: fewer gates); each size gets <=3e5 conflicts,
total cap 2e6; unsat proofs count. Pre-registered prediction: >=10x the oracle-size cost on at least half of {T3, T7, MUXAS}."""
import json
from sat_transducer import synth_cegis
from tasks import SPECS
out = open("../results/bfn_E1f.jsonl", "a")
for name in ["T3", "T7", "MUXAS"]:
    spec = SPECS[name]; n_in = spec.n_in
    sizes = sorted(((m + g, g, m) for m in range(0, 7) for g in range(0, 16) if (g > 0 or m > 0)), key=lambda x: (x[0], x[1]))
    total = 0; tried = []; result = None
    for (t, g, m) in sizes:
        if total >= 2_000_000: result = "budget_total"; break
        if m + g > 17: break
        r = synth_cegis(spec, n_in, m, g, conf_budget=min(300_000, 2_000_000 - total))
        total += r['conflicts']; tried.append((m, g, r['status'], r['conflicts']))
        if r['status'] == "sat": result = f"sat at (m={m}, g={g})"; break
    rec = dict(task=name, result=result or "exhausted", total_conflicts=total, n_sizes_tried=len(tried), last=tried[-3:])
    print(json.dumps(rec), flush=True); out.write(json.dumps(rec) + "\n"); out.flush()
