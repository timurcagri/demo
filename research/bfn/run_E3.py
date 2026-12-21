"""E3: library size (bloat) and the knowledge store as a working set (usage-ranked retrieval)."""
import json, sys, collections
import numpy as np
from link_search import *
from bitcode import decode, code_bits
from mealy import simulate_bits
from sat_transducer import synth_cegis
from tasks import SPECS, random_streams

def distractor(rng, n_in):
    """random program (random bitstring, total decoder) with 1 register and 3 gates; reject trivial behaviours."""
    B = code_bits(n_in, 1, 3)
    Xt = random_streams(n_in, 256, 12, np.random.default_rng(0))
    while True:
        mm = decode(int(rng.integers(0, 1 << min(B, 62))), n_in, 1, 3)
        o = simulate_bits(mm, Xt)
        if o.min() == o.max(): continue
        if any((o == Xt[:, :, i]).all() for i in range(n_in)): continue
        return Mod(f"R{rng.integers(1e6)}", mm, sym=False)

def build_library():
    leaves = {}
    for nm, (n_in, m, g) in [("ADD", (2, 1, 5)), ("SUB", (2, 1, 5)), ("NEG", (1, 1, 2))]:
        r = synth_cegis(SPECS[nm], n_in, m, g, conf_budget=2_000_000); leaves[nm] = Mod(nm, r['net'], sym=(nm == "ADD"))
    base = GATES + [DELAY] + [leaves["ADD"], leaves["SUB"], leaves["NEG"]]
    acc = list(base); usage = collections.Counter()
    for task in ["T3", "T5", "T6"]:
        spec = SPECS[task]
        res, cl = closure_solve(spec, 1, acc, internal=False, Smax=6)
        def walk(b, seen=set()):
            p = cl.prov[b]
            if p[0] == "call" and b not in seen:
                seen.add(b); usage[cl.mods[p[1]].name] += 1
                for c in p[2]: walk(c)
        walk(cl.hit, set())
        acc.append(Mod(task, cl.flatten(), sym=False))
    return acc, usage

def run(task, mods, label, rec_extra):
    spec = SPECS[task]
    res, cl = closure_solve(spec, spec.n_in, mods, internal=False, Smax=6, cap=5_000_000)
    r = dict(task=task, label=label, lib=len(mods), found=res['found'], apps=res['apps'], behaviours=res['behaviours'], secs=res['secs'], **rec_extra)
    if res['found']: r.update(calls=res['calls'], expr=res['expr'])
    return r

if __name__ == "__main__":
    out = open("../results/bfn_E3.jsonl", "a")
    acc, usage = build_library()
    print("usage from earlier solutions:", dict(usage), flush=True)
    for seed in range(3):
        rng = np.random.default_rng(100 + seed)
        for N in (0, 8, 16, 32, 64):
            dis = [distractor(rng, int(rng.integers(1, 3))) for _ in range(N)]
            r = run("T7", acc + dis, "bloat", dict(N=N, seed=seed)); print(json.dumps(r), flush=True); out.write(json.dumps(r) + "\n"); out.flush()
            # working set: top-k by usage (ties broken by library order => distractors last), k = 8 and 12
            pool = acc + dis
            perm = rng.permutation(len(pool))                       # random tie-breaking among equally-used modules
            ranked = sorted([pool[i] for i in perm], key=lambda m: -usage.get(m.name, 0))
            for k in (8, 12):
                ws = ranked[:k]
                for task in ("T7", "T3mB"):
                    r = run(task, ws, f"ws{k}", dict(N=N, seed=seed, k=k, ws=[m.name for m in ws])); print(json.dumps({x: r[x] for x in r if x != 'ws'}), flush=True)
                    out.write(json.dumps(r) + "\n"); out.flush()
