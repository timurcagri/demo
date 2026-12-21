"""Local-search replacements for brute force over the SAME program space as bitcode.py (network class (n_in, m, g)).
Test set: 64 random sequences packed into one uint64 per tick, so one evaluation = one run of the circuit on 64 x T labelled bits.
Cost unit = 'evaluation' = one full simulation of one candidate program on the test set (mism()).
  HC : (1+1) hill climbing on the raw code bits (the bit-string view). Each bit flips w.p. 1/B (>=1 flip), accept if not worse,
       restart from a random code after `restart_after` evaluations without strict improvement.
  CD : coordinate descent with exact per-slot resynthesis. A slot = one gate (u, v, tt) | one register next-pointer | the output pointer.
       Every option of the slot is evaluated (and counted), the best is taken (random tie-break). Restart after a full sweep with
       no strict improvement."""
import numpy as np
import numba as nb

U1 = np.uint64(1)


@nb.njit(cache=True, inline='always')
def popc(x):
    x = x - ((x >> np.uint64(1)) & np.uint64(0x5555555555555555))
    x = (x & np.uint64(0x3333333333333333)) + ((x >> np.uint64(2)) & np.uint64(0x3333333333333333))
    x = (x + (x >> np.uint64(4))) & np.uint64(0x0F0F0F0F0F0F0F0F)
    return (x * np.uint64(0x0101010101010101)) >> np.uint64(56)


@nb.njit(cache=True)
def mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs):
    """# wrong output bits over T ticks (X [n_in, T] uint64, tgt [T] uint64)."""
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
        tot += np.int64(popc(wires[osel] ^ tgt[t]))
        for i in range(m):
            regs[i] = wires[ns[i]]
    return tot


@nb.njit(cache=True)
def _bl(n):
    b = 0
    while (1 << b) < n:
        b += 1
    return b


@nb.njit(cache=True)
def decode_into(code, n_in, m, g, gu, gv, gt, ns):
    """Same total decoder as bitcode.decode (fills arrays, returns osel)."""
    W0 = n_in + m
    W = W0 + g
    pos = 0
    for j in range(g):
        n = W0 + j
        b = _bl(n)
        ua = (code >> pos) & ((1 << b) - 1)
        pos += b
        va = (code >> pos) & ((1 << b) - 1)
        pos += b
        tt = (code >> pos) & 15
        pos += 4
        u = ua % n
        v = va % (n - 1)
        if v >= u:
            v += 1
        if u > v:
            tmp = u
            u = v
            v = tmp
            tt = (tt & 9) | ((tt & 2) << 1) | ((tt & 4) >> 1)
        gu[j] = u
        gv[j] = v
        gt[j] = tt
    bw = _bl(W)
    for i in range(m):
        ns[i] = ((code >> pos) & ((1 << bw) - 1)) % W
        pos += bw
    return ((code >> pos) & ((1 << bw) - 1)) % W


@nb.njit(cache=True)
def hc_run(n_in, m, g, B, X, tgt, budget, restart_after, seed):
    """Returns (code, evals, restarts) ; code=-1 if budget exhausted without reaching 0 training mismatches."""
    np.random.seed(seed)
    W = n_in + m + g
    gu = np.zeros(max(g, 1), np.int64)
    gv = np.zeros(max(g, 1), np.int64)
    gt = np.zeros(max(g, 1), np.int64)
    ns = np.zeros(max(m, 1), np.int64)
    wires = np.zeros(W, np.uint64)
    regs = np.zeros(max(m, 1), np.uint64)
    evals = 0
    restarts = 0
    p = 1.0 / B
    while evals < budget:
        restarts += 1
        code = np.random.randint(0, 1 << B)
        osel = decode_into(code, n_in, m, g, gu, gv, gt, ns)
        cur = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
        evals += 1
        stall = 0
        while True:
            if cur == 0:
                return code, evals, restarts
            if evals >= budget or stall >= restart_after:
                break
            c2 = code
            nfl = 0
            while nfl == 0:
                for b in range(B):
                    if np.random.random() < p:
                        c2 ^= (1 << b)
                        nfl += 1
            osel = decode_into(c2, n_in, m, g, gu, gv, gt, ns)
            f2 = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
            evals += 1
            if f2 < cur:
                stall = 0
            else:
                stall += 1
            if f2 <= cur:
                code = c2
                cur = f2
    return -1, evals, restarts


@nb.njit(cache=True)
def cd_run(n_in, m, g, X, tgt, budget, seed, gu_o, gv_o, gt_o, ns_o):
    """Coordinate descent with exact per-slot resynthesis. Returns (osel, evals, restarts, ok); the program is left in gu_o.. ns_o."""
    np.random.seed(seed)
    W0 = n_in + m
    W = W0 + g
    gu, gv, gt, ns = gu_o, gv_o, gt_o, ns_o
    wires = np.zeros(W, np.uint64)
    regs = np.zeros(max(m, 1), np.uint64)
    nslots = g + m + 1
    evals = 0
    restarts = 0
    osel = 0
    while evals < budget:
        restarts += 1
        for j in range(g):
            n = W0 + j
            u = np.random.randint(0, n)
            v = np.random.randint(0, n - 1)
            if v >= u:
                v += 1
            if u > v:
                u, v = v, u
            gu[j] = u
            gv[j] = v
            gt[j] = np.random.randint(0, 16)
        for i in range(m):
            ns[i] = np.random.randint(0, W)
        osel = np.random.randint(0, W)
        cur = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
        evals += 1
        improved = True
        while improved:
            improved = False
            perm = np.random.permutation(nslots)
            for k in perm:
                if cur == 0:
                    return osel, evals, restarts, True
                if evals >= budget:
                    return osel, evals, restarts, False
                best = cur
                cnt = 1
                if k < g:
                    j = k
                    n = W0 + j
                    ou, ov, ot = gu[j], gv[j], gt[j]
                    bu, bv, bt = ou, ov, ot
                    for u in range(n):
                        for v in range(u + 1, n):
                            for tt in range(16):
                                gu[j] = u
                                gv[j] = v
                                gt[j] = tt
                                f = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
                                evals += 1
                                if f < best:
                                    best = f
                                    cnt = 1
                                    bu, bv, bt = u, v, tt
                                elif f == best:
                                    cnt += 1
                                    if np.random.randint(0, cnt) == 0:
                                        bu, bv, bt = u, v, tt
                    gu[j] = bu
                    gv[j] = bv
                    gt[j] = bt
                elif k < g + m:
                    i = k - g
                    old = ns[i]
                    bw_ = old
                    for w in range(W):
                        ns[i] = w
                        f = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
                        evals += 1
                        if f < best:
                            best = f
                            cnt = 1
                            bw_ = w
                        elif f == best:
                            cnt += 1
                            if np.random.randint(0, cnt) == 0:
                                bw_ = w
                    ns[i] = bw_
                else:
                    bo = osel
                    for w in range(W):
                        f = mism(n_in, m, g, gu, gv, gt, ns, w, X, tgt, wires, regs)
                        evals += 1
                        if f < best:
                            best = f
                            cnt = 1
                            bo = w
                        elif f == best:
                            cnt += 1
                            if np.random.randint(0, cnt) == 0:
                                bo = w
                    osel = bo
                if best < cur:
                    improved = True
                cur = best
        if cur == 0:
            return osel, evals, restarts, True
    return osel, evals, restarts, False


# ------------------------------------------------------------------------------------------------------------------
# Array versions (A21): code as a uint8 bit array so programs wider than 62 bits can be searched; same decoder semantics.
@nb.njit(cache=True)
def decode_arr(bits, n_in, m, g, gu, gv, gt, ns):
    W0 = n_in + m
    W = W0 + g
    pos = 0
    for j in range(g):
        n = W0 + j
        b = _bl(n)
        ua = 0
        for k in range(b):
            ua |= np.int64(bits[pos + k]) << k
        pos += b
        va = 0
        for k in range(b):
            va |= np.int64(bits[pos + k]) << k
        pos += b
        tt = 0
        for k in range(4):
            tt |= np.int64(bits[pos + k]) << k
        pos += 4
        u = ua % n
        v = va % (n - 1)
        if v >= u:
            v += 1
        if u > v:
            tmp = u
            u = v
            v = tmp
            tt = (tt & 9) | ((tt & 2) << 1) | ((tt & 4) >> 1)
        gu[j] = u
        gv[j] = v
        gt[j] = tt
    bw = _bl(W)
    for i in range(m):
        x = 0
        for k in range(bw):
            x |= np.int64(bits[pos + k]) << k
        ns[i] = x % W
        pos += bw
    x = 0
    for k in range(bw):
        x |= np.int64(bits[pos + k]) << k
    return x % W


@nb.njit(cache=True)
def code_bits_nb(n_in, m, g):
    W0 = n_in + m
    W = W0 + g
    B = 0
    for j in range(g):
        B += 2 * _bl(W0 + j) + 4
    return B + (m + 1) * _bl(W)


@nb.njit(cache=True)
def hc_arr(n_in, m, g, X, tgt, budget, restart_after, seed, bits_out):
    """(1+1) bit-flip HC on a bit array (same rule as hc_run). Returns (evals, restarts, ok); the program is left in bits_out."""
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
        cur = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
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
            f2 = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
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


@nb.njit(cache=True)
def rs_arr(n_in, m, g, X, tgt, budget, seed, bits_out):
    """Random sampling control: draw uniform random codes, stop at the first with 0 training mismatches. Returns (evals, ok, best_mism)."""
    np.random.seed(seed)
    B = code_bits_nb(n_in, m, g)
    W = n_in + m + g
    gu = np.zeros(max(g, 1), np.int64)
    gv = np.zeros(max(g, 1), np.int64)
    gt = np.zeros(max(g, 1), np.int64)
    ns = np.zeros(max(m, 1), np.int64)
    wires = np.zeros(W, np.uint64)
    regs = np.zeros(max(m, 1), np.uint64)
    best = 1 << 30
    for ev in range(budget):
        for k in range(B):
            bits_out[k] = np.uint8(np.random.randint(0, 2))
        osel = decode_arr(bits_out, n_in, m, g, gu, gv, gt, ns)
        f = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
        if f < best:
            best = f
        if f == 0:
            return ev + 1, True, 0
    return budget, False, best
