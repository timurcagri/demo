"""Programs as raw binary code. A bitstring of the right length for class (n_in, m, g) ALWAYS decodes to a valid network
(fields are reduced modulo the number of legal choices), so search is literally over bitstrings. No loop construct exists:
a loop = a register whose next-value wire depends (through gates) on that register; the clock iterates it.
Layout, gate j (j<g): [ua | va | tt(4)] with ua,va of bitlen(W0+j) bits; then m register fields and 1 output field of bitlen(W) bits."""
import numpy as np
import numba as nb
from mealy import Mealy


def bitlen(n):
    return max(1, int(np.ceil(np.log2(n)))) if n > 1 else 0


def code_bits(n_in, m, g):
    W0 = n_in + m; W = W0 + g
    return sum(2 * bitlen(W0 + j) + 4 for j in range(g)) + (m + 1) * bitlen(W)


def decode(code, n_in, m, g):
    """int -> Mealy (total)."""
    W0 = n_in + m; W = W0 + g
    pos = 0; gates = []
    for j in range(g):
        n = W0 + j; b = bitlen(n)
        ua = (code >> pos) & ((1 << b) - 1); pos += b
        va = (code >> pos) & ((1 << b) - 1); pos += b
        tt = (code >> pos) & 15; pos += 4
        u = ua % n; v = va % (n - 1)
        if v >= u: v += 1
        if u > v:
            u, v = v, u; tt = (tt & 9) | ((tt & 2) << 1) | ((tt & 4) >> 1)
        gates.append((u, v, tt))
    bw = bitlen(W); ns = []
    for i in range(m):
        ns.append(((code >> pos) & ((1 << bw) - 1)) % W); pos += bw
    osel = ((code >> pos) & ((1 << bw) - 1)) % W
    return Mealy(n_in, m, gates, ns, osel)


def encode(mealy):
    """Mealy -> int (inverse of decode on canonical programs)."""
    n_in, m, g = mealy.n_in, mealy.m, mealy.g
    W0 = n_in + m; W = W0 + g
    code = 0; pos = 0
    for j, (u, v, tt) in enumerate(mealy.gates):
        n = W0 + j; b = bitlen(n)
        va = v - 1 if v > u else v
        code |= u << pos; pos += b
        code |= va << pos; pos += b
        code |= tt << pos; pos += 4
    bw = bitlen(W)
    for i in range(m):
        code |= mealy.ns[i] << pos; pos += bw
    code |= mealy.osel << pos
    return code


@nb.njit(cache=True)
def _bl(n):
    b = 0
    while (1 << b) < n:
        b += 1
    return b


@nb.njit(cache=True)
def _scan(start, end, n_in, m, g, X, tgt):
    """First code in [start,end) whose decoded network reproduces tgt (all T ticks) on the 64 packed test sequences; -1 if none."""
    T = X.shape[1]
    W0 = n_in + m; W = W0 + g
    wires = np.zeros(W, np.uint64); regs = np.zeros(max(m, 1), np.uint64)
    gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64); gt = np.zeros(max(g, 1), np.int64)
    ns = np.zeros(max(m, 1), np.int64)
    bw = _bl(W)
    for code in range(start, end):
        pos = 0
        for j in range(g):
            n = W0 + j; b = _bl(n)
            ua = (code >> pos) & ((1 << b) - 1); pos += b
            va = (code >> pos) & ((1 << b) - 1); pos += b
            tt = (code >> pos) & 15; pos += 4
            u = ua % n; v = va % (n - 1)
            if v >= u:
                v += 1
            if u > v:
                tmp = u; u = v; v = tmp
                tt = (tt & 9) | ((tt & 2) << 1) | ((tt & 4) >> 1)
            gu[j] = u; gv[j] = v; gt[j] = tt
        for i in range(m):
            ns[i] = ((code >> pos) & ((1 << bw) - 1)) % W; pos += bw
        osel = ((code >> pos) & ((1 << bw) - 1)) % W
        for i in range(m):
            regs[i] = 0
        ok = True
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
            if wires[osel] != tgt[t]:
                ok = False
                break
            for i in range(m):
                regs[i] = wires[ns[i]]
        if ok:
            return code
    return -1


@nb.njit(parallel=True, cache=True)
def _scan_par(nchunks, total, n_in, m, g, X, tgt):
    res = np.full(nchunks, -1, np.int64)
    step = (total + nchunks - 1) // nchunks
    for c in nb.prange(nchunks):
        s = c * step; e = min(total, s + step)
        if s < e:
            res[c] = _scan(s, e, n_in, m, g, X, tgt)
    return res


def enum_search(n_in, m, g, X, tgt, nchunks=64, max_total=None):
    """Exhaustive scan of all 2^B codes of class (n_in,m,g); returns list of matching codes found (first per chunk)."""
    B = code_bits(n_in, m, g)
    total = 1 << B
    if max_total is not None and total > max_total:
        return None, B
    res = _scan_par(nchunks, total, n_in, m, g, X, tgt)
    return [int(c) for c in res if c >= 0], B
