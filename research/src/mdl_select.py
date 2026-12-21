"""H11: automatic program-class selection by description length (MDL / Levin-flavoured).
Run bounded searches in each class, keep consistent programs, choose min bits. Report cost of each class and whether the
selected program is OOD-exact. Classes: flat Moore machine (SAT), sequential circuit (SAT), 1-counter machine (enumeration)."""
import math, time
import numpy as np
from core import Machine
from m_sat import synthesize
from circuit import synthesize_circuit, Circuit
from m_counter import counter_search, run_batch as counter_run


def counter_bits(K):
    return K * 4 * math.ceil(math.log2(3 * K + 1)) + 2 * K


def select(seqs, labels, flat_kmax=12, flat_budget=300_000, circ_budget=200_000, circ_max_regs=4, circ_max_gates=6, max_seconds=240):
    assert set(int(v) for v in labels) <= {0, 1}, 'mdl_select supports binary labels only (found other classes)'
    t0 = time.time()
    cands, costs = [], {}
    # flat
    r = synthesize(seqs, labels, C=2, k_max=flat_kmax, conf_budget=flat_budget)
    costs["flat"] = dict(conflicts=r["conflicts"], seconds=r["seconds"], status=r["status"])
    if r["machine"] is not None:
        cands.append(("flat", r["machine"].bits(2), r["machine"], dict(K=r["K"])))
    # circuit (increasing size)
    seqs2 = [q for q in seqs if q]; y2 = np.array([y for q, y in zip(seqs, labels) if q])
    tot, found = 0, None
    t1 = time.time()
    order = sorted(((m, g) for m in range(1, circ_max_regs + 1) for g in range(0, circ_max_gates + 1)), key=lambda p: (p[0] + p[1], p[0]))
    for (m, g) in order:
        rr = synthesize_circuit(seqs2, y2, m, g, conf_budget=circ_budget)
        tot += rr["conflicts"]
        if rr["status"] == "sat":
            found = (rr["circuit"], m, g); break
        if time.time() - t1 > max_seconds: break
    costs["circuit"] = dict(conflicts=tot, seconds=time.time() - t1, status="sat" if found else "none")
    if found:
        cands.append(("circuit", found[0].describe_bits(), found[0], dict(m=found[1], g=found[2])))
    # counter machine
    r = counter_search(seqs, labels, k_max=2)
    costs["counter"] = dict(machines=int(r["machines_enumerated"]), seconds=r["seconds"], status=r["status"])
    if r["status"] == "found":
        cands.append(("counter", counter_bits(r["K"]), (r["K"], r["hits"][0]), dict(K=r["K"], n_consistent=int(r["n_hits"]))))
    cands.sort(key=lambda c: c[1])
    return cands, costs


def predict(cand, X):
    kind, bits, prog, info = cand
    if kind == "flat": return prog.run_batch(X)
    if kind == "circuit": return prog.simulate(X)
    K, hit = prog; return counter_run(K, hit, X)
