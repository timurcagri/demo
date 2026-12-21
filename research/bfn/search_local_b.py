"""A22: transient-free control. Same as search_local.hc_arr but the fitness ignores the first `burn` ticks (data run longer)."""
import numpy as np
import numba as nb
from search_local import popc, decode_arr, code_bits_nb


@nb.njit(cache=True)
def mism_b(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs, burn):
    """wrong output bits over ticks >= burn only (A22 transient-free control)."""
    T = tgt.shape[0]
    W0 = n_in + m
    for i in range(m):
        regs[i] = np.uint64(0)
    tot = 0
    for t in range(T):
        for i in range(n_in):
            wires[i] = X[i, t]
        for i in range(m):
            wires[n_in + i] = regs[i]
        for j in range(g):
            x = wires[gu[j]]
            y = wires[gv[j]]
            tt = gt[j]
            r = np.uint64(0)
            if tt & 1:
                r |= (~x) & (~y)
            if tt & 2:
                r |= (~x) & y
            if tt & 4:
                r |= x & (~y)
            if tt & 8:
                r |= x & y
            wires[W0 + j] = r
        if t >= burn:
            tot += np.int64(popc(wires[osel] ^ tgt[t]))
        for i in range(m):
            regs[i] = wires[ns[i]]
    return tot


@nb.njit(cache=True)
def hc_arr_b(n_in, m, g, X, tgt, budget, restart_after, seed, bits_out, burn):
    """hc_arr with fitness counted only on ticks >= burn. Returns (evals, restarts, ok); the program is left in bits_out."""
    np.random.seed(seed)
    B = code_bits_nb(n_in, m, g)
    W = n_in + m + g
    gu = np.zeros(max(g, 1), np.int64)
    gv = np.zeros(max(g, 1), np.int64)
    gt = np.zeros(max(g, 1), np.int64)
    ns = np.zeros(max(m, 1), np.int64)
    wires = np.zeros(W, np.uint64)
    regs = np.zeros(max(m, 1), np.uint64)
    flips = np.zeros(B, np.int64)
    p = 1.0 / B
    lq = np.log1p(-p) if B > 1 else -1.0e9
    evals = 0
    restarts = 0
    while evals < budget:
        restarts += 1
        for k in range(B):
            bits_out[k] = np.uint8(np.random.randint(0, 2))
        osel = decode_arr(bits_out, n_in, m, g, gu, gv, gt, ns)
        cur = mism_b(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs, burn)
        evals += 1
        stall = 0
        while True:
            if cur == 0:
                return evals, restarts, True
            if evals >= budget or stall >= restart_after:
                break
            nfl = 0
            while nfl == 0:
                pos = -1
                while True:
                    u = np.random.random()
                    if u < 1e-300:
                        u = 1e-300
                    pos += 1 + np.int64(np.log(u) / lq)
                    if pos >= B:
                        break
                    flips[nfl] = pos
                    nfl += 1
            for k in range(nfl):
                bits_out[flips[k]] ^= np.uint8(1)
            osel = decode_arr(bits_out, n_in, m, g, gu, gv, gt, ns)
            f2 = mism_b(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs, burn)
            evals += 1
            if f2 < cur:
                stall = 0
            else:
                stall += 1
            if f2 <= cur:
                cur = f2
            else:
                for k in range(nfl):
                    bits_out[flips[k]] ^= np.uint8(1)
    return evals, restarts, False
