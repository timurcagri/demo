"""S3 (A19): how many DISTINCT behaviours do all programs of a class have? (knowledge store indexed by behaviour = memoized semantics)
Behaviour = hash of the output stream on a fixed test suite (S sequences x T ticks, one n_in=1 input). Two suites (different seeds) are combined into one
hash to avoid test-suite collisions; saturation is checked by counting with the first suite alone."""
import sys, json, time
import numpy as np
import numba as nb
from tasks import random_streams, SPECS
from mealy import pack
import search_local as sl
from bitcode import code_bits


@nb.njit(parallel=True, cache=True)
def behaviours(total, n_in, m, g, X1, X2, h1, h2, nch):
    step = (total + nch - 1) // nch
    W = n_in + m + g
    W0 = n_in + m
    for c in nb.prange(nch):
        s = c * step
        e = min(total, s + step)
        gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64); gt = np.zeros(max(g, 1), np.int64)
        ns = np.zeros(max(m, 1), np.int64)
        wires = np.zeros(W, np.uint64); regs = np.zeros(max(m, 1), np.uint64)
        for code in range(s, e):
            osel = sl.decode_into(code, n_in, m, g, gu, gv, gt, ns)
            hh1 = np.uint64(1469598103934665603)
            hh2 = np.uint64(1469598103934665603)
            for suite in range(2):
                X = X1 if suite == 0 else X2
                T = X.shape[1]
                for i in range(m):
                    regs[i] = np.uint64(0)
                hh = np.uint64(1469598103934665603) if suite == 0 else np.uint64(14695981039346656037 % (1 << 63))
                for t in range(T):
                    for i in range(n_in):
                        wires[i] = X[i, t]
                    for i in range(m):
                        wires[n_in + i] = regs[i]
                    for j in range(g):
                        x = wires[gu[j]]; y = wires[gv[j]]; tt = gt[j]
                        r = np.uint64(0)
                        if tt & 1: r |= (~x) & (~y)
                        if tt & 2: r |= (~x) & y
                        if tt & 4: r |= x & (~y)
                        if tt & 8: r |= x & y
                        wires[W0 + j] = r
                    hh = (hh ^ wires[osel]) * np.uint64(1099511628211)
                    hh ^= hh >> np.uint64(29)
                    for i in range(m):
                        regs[i] = wires[ns[i]]
                if suite == 0:
                    hh1 = hh
                else:
                    hh2 = hh
            h1[code] = hh1
            h2[code] = hh1 ^ (hh2 * np.uint64(0x9E3779B97F4A7C15))


def suite(seed, S=64, T=16):
    Xb = random_streams(1, S, T, np.random.default_rng(seed))
    return np.ascontiguousarray(np.stack([pack(Xb[:, :, 0])[:, 0]], 0))


if __name__ == "__main__":
    classes = [(1, 1), (1, 2), (2, 2), (1, 3)]
    X1, X2 = suite(11), suite(12)
    out = []
    for (m, g) in classes:
        B = code_bits(1, m, g); total = 1 << B
        t0 = time.time()
        h1 = np.zeros(total, np.uint64); h2 = np.zeros(total, np.uint64)
        behaviours(total, 1, m, g, X1, X2, h1, h2, 256)
        d1 = len(np.unique(h1)); u, cnt = np.unique(h2, return_counts=True)
        rec = dict(m=m, g=g, bits=B, programs=int(total), distinct_suite1=int(d1), distinct_both=int(len(u)),
                   frac_distinct=len(u) / total, top5_share=[float(x) / total for x in np.sort(cnt)[::-1][:5]],
                   singletons=int((cnt == 1).sum()), secs=time.time() - t0)
        print(json.dumps(rec), flush=True)
        out.append(rec)
        del h1, h2
    json.dump(out, open("../results/bfn_S3.json", "w"), indent=1)
