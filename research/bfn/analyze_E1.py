import json, numpy as np
rows = [json.loads(l) for l in open("../results/bfn_E1.jsonl")]
tasks = [r for r in rows if r['kind'] == 'task']
flat = {}
for l in open("../results/bfn_E1_flat.jsonl"):
    r = json.loads(l); flat[r['task']] = r
def f(r):
    if not r['found']: return f"FAIL({r['why']},{r['apps']//1000}k)"
    return f"{r['apps']}/{r['calls']}c" + ("" if r['errs'] == 0 else f" ERR{r['errs']}")
print(f"{'task':7s} {'flat SAT (m,g)->conflicts':28s} {'leaf lib apps/calls':22s} {'iface':22s} {'internal':22s}")
for t in tasks:
    fl = flat.get(t['task'])
    fs = "n/a" if fl is None else f"({fl['m']},{fl['g']}) {fl['status']} {fl['conflicts']}"
    print(f"{t['task']:7s} {fs:28s} {f(t['leaf']):22s} {f(t['iface']):22s} {f(t['internal']):22s}")
print()
errs = sum(r[k]['errs'] for r in tasks for k in ('leaf','iface','internal') if r[k]['found'])
print("total validation errors over all found solutions:", errs)
nf = {k: sum(r[k]['found'] for r in tasks) for k in ('leaf','iface','internal')}
print("solved of", len(tasks), nf)
# E1-c: iface vs leaf on tasks where leaf program needs >=3 calls
rat = [(r['task'], r['leaf']['apps'] / r['iface']['apps']) for r in tasks if r['leaf']['found'] and r['iface']['found'] and r['leaf']['calls'] >= 3]
print("E1-c leaf/iface apps ratio (leaf calls>=3):", [(t, round(x,1)) for t, x in rat], "median", round(float(np.median([x for _, x in rat])), 2))
rat_all = [(r['task'], r['leaf']['apps'] / r['iface']['apps']) for r in tasks if r['leaf']['found'] and r['iface']['found']]
print("   all tasks leaf/iface:", [(t, round(x,2)) for t, x in rat_all])
# E1-d: internal vs iface cost
d = [(r['task'], r['internal']['apps'] / r['iface']['apps']) for r in tasks if r['iface']['found'] and r['internal']['found'] and r['task'] not in ('CARRY','BORROW')]
print("E1-d internal/iface apps:", [(t, round(x,2)) for t, x in d])
print("   fraction with ratio>=3:", round(sum(x >= 3 for _, x in d) / len(d), 2), " n=", len(d), " fraction with ratio<=1:", round(sum(x <= 1 for _, x in d) / len(d), 2))
for t in ('CARRY','BORROW'):
    r = [x for x in tasks if x['task'] == t][0]
    print("  ", t, "internal calls", r['internal'].get('calls'), r['internal'].get('expr'), "| iface calls", r['iface'].get('calls'), r['iface'].get('expr'))
# E1-e branching: apps vs calls in leaf regime (library fixed)
by = {}
for r in tasks:
    if r['leaf']['found']: by.setdefault(r['leaf']['calls'], []).append(r['leaf']['apps'])
cs = sorted(by); med = {c: float(np.median(by[c])) for c in cs}
print("E1-e leaf-lib median apps by #calls:", {c: int(v) for c, v in med.items()}, " ratios:", [round(med[cs[i+1]]/med[cs[i]],1) for i in range(len(cs)-1)])
# flat vs program size (bits)
print()
for t in tasks:
    fl = flat.get(t['task'])
    if fl and t['iface']['found']:
        print(f"{t['task']:7s} flat bits {fl['bits']} vs wiring bits {t['iface']['prog_bits']}  | flat-equivalent (m,g) of wiring {t['iface']['flat_m']},{t['iface']['flat_g']}")
