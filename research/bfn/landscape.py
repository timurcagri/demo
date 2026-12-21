"""S1-d (A19) landscape check + post-hoc extras (labelled)."""
import json, sys, numpy as np
from mealy import *
from bitcode import *
from tasks import *
import search_local as sl
from run_S1 import train_data, n_in_of

def agree(pred, tgt, S=64, T=12):
    p = unpack(pred.reshape(T, 1), S); t = unpack(tgt.reshape(T, 1), S)
    return float((p == t).mean())

out = {}
# (i) pre-registered S1-d: partial structure without carry, a XOR b, vs a+b
rng = np.random.default_rng(0)
Xb = random_streams(2, 20000, 12, rng)
a = Xb[:, :, 0]; b = Xb[:, :, 1]
tgt = SPECS["ADD"](Xb)
out["agree_xor_ab_vs_sum"] = float(((a ^ b) == tgt).mean())
out["agree_a_vs_sum"] = float((a == tgt).mean())
out["agree_const0_vs_sum"] = float((tgt == 0).mean())
# partial structure (a^b) ^ (a&b) [carry only in the second position] etc.
out["agree_xor_ab_per_tick"] = [float(((a ^ b)[:, t] == tgt[:, t]).mean()) for t in range(12)]
# (ii) post-hoc: neighbourhood of a solved program (single code-bit flips) for several tasks
def neigh(task, m, g, seed=0):
    n_in = n_in_of(task); B = code_bits(n_in, m, g)
    X, tg = train_data(task, seed)
    code, ev, rs = sl.hc_run(n_in, m, g, B, X, tg, 5_000_000, 20000, seed * 7919 + 13)
    assert code >= 0
    W = n_in + m + g
    gu = np.zeros(g, np.int64); gv = np.zeros(g, np.int64); gt = np.zeros(g, np.int64); ns = np.zeros(max(m, 1), np.int64)
    wires = np.zeros(W, np.uint64); regs = np.zeros(max(m, 1), np.uint64)
    tot = 64 * 12
    fr = []
    for bpos in range(B):
        c2 = int(code) ^ (1 << bpos)
        osel = sl.decode_into(c2, n_in, m, g, gu, gv, gt, ns)
        fr.append(sl.mism(n_in, m, g, gu, gv, gt, ns, osel, X, tg, wires, regs) / tot)
    # random programs
    rr = []
    r2 = np.random.default_rng(1)
    for _ in range(20000):
        c2 = int(r2.integers(0, 1 << B))
        osel = sl.decode_into(c2, n_in, m, g, gu, gv, gt, ns)
        rr.append(sl.mism(n_in, m, g, gu, gv, gt, ns, osel, X, tg, wires, regs) / tot)
    fr = np.array(fr); rr = np.array(rr)
    return dict(task=task, bits=B, neigh_mean_err=float(fr.mean()), neigh_min=float(fr.min()), neigh_max=float(fr.max()),
                frac_neigh_exact=float((fr == 0).mean()), frac_neigh_err_le_10pct=float((fr <= .10).mean()),
                random_mean_err=float(rr.mean()), random_best_err=float(rr.min()), random_p05=float(np.quantile(rr, .05)))
out["neigh"] = [neigh("ADD", 1, 5), neigh("SUB", 1, 5), neigh("T3", 2, 5), neigh("MOD4HI", 2, 3), neigh("RUNPAR", 1, 1)]
print(json.dumps(out, indent=1))
json.dump(out, open("../results/bfn_S1d_landscape.json", "w"), indent=1)
