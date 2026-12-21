"""Generate markdown tables for REPORT_PART2.md directly from results/*.jsonl (no hand transcription)."""
import json, collections, numpy as np, os
R = "../results/"
def load(f): return [json.loads(l) for l in open(R + f)] if os.path.exists(R + f) else []
SEC = {}
cur = []
def sec(name):
    global cur
    cur = SEC.setdefault(name, [])
def p(s=""): cur.append(s)

# ---- bitstring search (network decoder) ----
bs = {}
for r in load("bfn_bitsearch.jsonl") + load("bfn_bitsearch37.jsonl") if False else load("bfn_bitsearch.jsonl"):
    bs[r['task']] = r
for r in load("bfn_bitsearch37.jsonl") if os.path.exists(R + "bfn_bitsearch37.jsonl") else []:
    bs[r['task']] = r
# 37-bit run only wrote into the shared jsonl; reload (later lines override earlier ones)
bs = {}
for r in load("bfn_bitsearch.jsonl"): bs[r['task']] = r        # later lines (37-bit run) override the 28-bit nulls
sec("BIT")
p("### Network decoder: shortest-first search over raw bitstrings (single input stream)")
p("| task | bits found | (regs, gates) | feedback loop found | programs scanned (upper bound) |")
p("|---|---|---|---|---|")
for t, r in bs.items():
    if r['bits'] is None: p(f"| {t} | **not found** within {r.get('maxbits')} bits | | | {r['scanned_upper']:.2e} |")
    else: p(f"| {t} | {r['bits']} | ({r['m']}, {r['g']}) | {'yes' if r['loop'] else 'no (pure delay)'} | {r['scanned_upper']:.1e} |")
p()
# ---- ISA ----
isa = {}
for r in load("bfn_isa_search.jsonl"): isa[r['task']] = r
sec("ISA")
p("### JNZ machine code (ISA) vs clocked network, same tasks, same shortest-first protocol")
p("| task | network bits | ISA bits | ISA program | backward JNZ |")
p("|---|---|---|---|---|")
for t, r in isa.items():
    nb = bs.get(t, {}).get('bits')
    nbs = str(nb) if nb is not None else ("not found (≤37)" if t in bs else "cannot express (1 output per input tick)")
    if r['bits'] is None: p(f"| {t} | {nbs} | **not found** within {r['maxbits']} | | |")
    else: p(f"| {t} | {nbs} | {r['bits']} | `{r['prog']}` | {'yes' if r['loop'] else 'no'} |")
p()
# ---- E1 ----
flat = {r['task']: r for r in load("bfn_E1_flat.jsonl")}
tasks = [r for r in load("bfn_E1.jsonl") if r['kind'] == 'task']
def f(r):
    if not r['found']: return f"**fail** ({r['why']}, {r['apps']//1000}k apps)"
    return f"{r['apps']:,} / {r['calls']}c"
sec("E1")
p("### E1: apps (candidate applications) / calls to find an exact program; flat = SAT conflicts at the pre-registered (m,g)")
p("| task | flat SAT (m,g): conflicts | leaf library | accumulating library (interface) | accumulating + pointers into any neuron |")
p("|---|---|---|---|---|")
for t in tasks:
    fl = flat.get(t['task'])
    fs = "—" if fl is None else (f"({fl['m']},{fl['g']}): {fl['conflicts']:,}" if fl['status'] == 'sat' else f"({fl['m']},{fl['g']}): **budget (2M)**")
    p(f"| {t['task']} | {fs} | {f(t['leaf'])} | {f(t['iface'])} | {f(t['internal'])} |")
p()
p("Programs found by the interface regime (accumulating library):")
for t in tasks:
    if t['iface']['found']: p(f"- {t['task']}: `{t['iface']['expr']}`")
p()
# ---- E3 ----
e3 = load("bfn_E3.jsonl")
if e3:
    by = collections.defaultdict(list)
    for r in e3:
        if r['label'] == 'bloat': by[r['N']].append(r['apps'])
    sec("E3")
    p("### E3: library bloat (apps to find 7a; 3 seeds)")
    p("| distractor modules N | library size | mean apps | ×N=0 |")
    p("|---|---|---|---|")
    b0 = np.mean(by[0])
    for N in sorted(by): p(f"| {N} | {11+N} | {np.mean(by[N]):,.0f} | {np.mean(by[N])/b0:.1f} |")
    p()
    p("Working set (top-k by past usage, random tie-break; 3 seeds × 5 values of N = 15 runs per row):")
    p("| task | k | found | median apps among found |")
    p("|---|---|---|---|")
    for task in ("T7", "T3mB"):
        for k in (8, 12):
            rs = [r for r in e3 if r['label'] == f'ws{k}' and r['task'] == task]; fd = [r for r in rs if r['found']]
            p(f"| {task} | {k} | {len(fd)}/{len(rs)} | {np.median([r['apps'] for r in fd]):,.0f} |")
    p()
# ---- E2 ----
e2 = load("bfn_E2.jsonl")
t2 = [r for r in e2 if r.get('mode') != 'samples']
if t2:
    sec("E2")
    p("### E2: gradient-trained baselines (train on 8-tick streams, 3000 steps, 20,000-sequence pool); fraction of random streams with ALL outputs right")
    p("| task | model | @8 | @16 | @32 | @64 |")
    p("|---|---|---|---|---|---|")
    for r in t2: p(f"| {r['task']} | {r['kind']} | {r['exact@8']:.3f} | {r['exact@16']:.3f} | {r['exact@32']:.3f} | {r['exact@64']:.3f} |")
    p()
s2 = [r for r in e2 if r.get('mode') == 'samples']
if s2:
    by = collections.defaultdict(list)
    for r in s2: by[r['n_seq']].append(r['exact@64'])
    p("Sample efficiency, LSTM on ADD (n distinct 8-tick training sequences → exact@64, 2 seeds):")
    p("| n sequences | training ticks | exact@64 |")
    p("|---|---|---|")
    for n in sorted(by): p(f"| {n} | {n*8} | {by[n]} |")
    p()
import sys
if __name__ == "__main__":
    for k, v in SEC.items(): print("\n".join(v)); print()
