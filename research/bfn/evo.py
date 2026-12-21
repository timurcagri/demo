"""A28 (user's request: evolution-of-neural-network-like algorithms, and approximation).
 ga_arr : population GA with tournament selection, uniform crossover and bit-flip mutation on the same raw-bit programs (counts every offspring evaluation).
 es_rnn : (1+1)-ES with the 1/5 success rule on a small real-valued tanh RNN (neuroevolution baseline), fitness = cross-entropy on the same labelled bits.
 hc_arr_t: HC array with a tolerance (stop when training mismatches <= thr) for label-noise runs."""
import numpy as np
import numba as nb
from search_local import mism, decode_arr, code_bits_nb, popc


@nb.njit(cache=True)
def ga_arr(n_in, m, g, X, tgt, budget, seed, N, tk, pc, bits_out):
    np.random.seed(seed)
    B = code_bits_nb(n_in, m, g)
    W = n_in + m + g
    gu = np.zeros(max(g, 1), np.int64); gv = np.zeros(max(g, 1), np.int64); gt = np.zeros(max(g, 1), np.int64)
    ns = np.zeros(max(m, 1), np.int64)
    wires = np.zeros(W, np.uint64); regs = np.zeros(max(m, 1), np.uint64)
    pop = np.zeros((N, B), np.uint8); npop = np.zeros((N, B), np.uint8)
    fit = np.zeros(N, np.int64); nfit = np.zeros(N, np.int64)
    p = 1.0 / B
    lq = np.log1p(-p)
    evals = 0
    for i in range(N):
        for k in range(B):
            pop[i, k] = np.uint8(np.random.randint(0, 2))
        osel = decode_arr(pop[i], n_in, m, g, gu, gv, gt, ns)
        fit[i] = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
        evals += 1
    while True:
        b = 0
        for i in range(N):
            if fit[i] < fit[b]:
                b = i
        if fit[b] == 0:
            for k in range(B):
                bits_out[k] = pop[b, k]
            return evals, True
        if evals >= budget:
            for k in range(B):
                bits_out[k] = pop[b, k]
            return evals, False
        for k in range(B):
            npop[0, k] = pop[b, k]
        nfit[0] = fit[b]
        for i in range(1, N):
            a = np.random.randint(0, N)
            for _ in range(tk - 1):
                c = np.random.randint(0, N)
                if fit[c] < fit[a]:
                    a = c
            a2 = np.random.randint(0, N)
            for _ in range(tk - 1):
                c = np.random.randint(0, N)
                if fit[c] < fit[a2]:
                    a2 = c
            if np.random.random() < pc:
                for k in range(B):
                    npop[i, k] = pop[a, k] if np.random.random() < 0.5 else pop[a2, k]
            else:
                for k in range(B):
                    npop[i, k] = pop[a, k]
            pos = -1
            while True:
                u = np.random.random()
                if u < 1e-300:
                    u = 1e-300
                pos += 1 + np.int64(np.log(u) / lq)
                if pos >= B:
                    break
                npop[i, pos] ^= np.uint8(1)
            osel = decode_arr(npop[i], n_in, m, g, gu, gv, gt, ns)
            nfit[i] = mism(n_in, m, g, gu, gv, gt, ns, osel, X, tgt, wires, regs)
            evals += 1
        for i in range(N):
            for k in range(B):
                pop[i, k] = npop[i, k]
            fit[i] = nfit[i]


@nb.njit(cache=True)
def rnn_loss(theta, H, n_in, Xf, Yf):
    """Xf [S,T,n_in] float, Yf [S,T] float in {0,1}. Returns (cross-entropy sum, wrong-bit count). Params layout: Wx[H,n_in], Wh[H,H], b[H], wo[H], bo."""
    S, T = Yf.shape
    o1 = H * n_in; o2 = o1 + H * H; o3 = o2 + H; o4 = o3 + H
    h = np.zeros(H); hn = np.zeros(H)
    ce = 0.0; wrong = 0
    for s in range(S):
        for j in range(H):
            h[j] = 0.0
        for t in range(T):
            for j in range(H):
                a = theta[o2 + j]
                for i in range(n_in):
                    a += theta[j * n_in + i] * Xf[s, t, i]
                for i in range(H):
                    a += theta[o1 + j * H + i] * h[i]
                hn[j] = np.tanh(a)
            for j in range(H):
                h[j] = hn[j]
            z = theta[o4]
            for j in range(H):
                z += theta[o3 + j] * h[j]
            y = Yf[s, t]
            ce += np.log1p(np.exp(-abs(z))) + max(z, 0.0) - y * z
            if (z > 0.0) != (y > 0.5):
                wrong += 1
    return ce, wrong


@nb.njit(cache=True)
def es_rnn(H, n_in, Xf, Yf, budget, seed):
    """(1+1)-ES, 1/5 rule. Returns (theta, evals, wrong_train, ok_train)."""
    np.random.seed(seed)
    P = H * n_in + H * H + H + H + 1
    th = np.random.randn(P) * 0.5
    ce, wr = rnn_loss(th, H, n_in, Xf, Yf)
    sig = 0.3; evals = 1; succ = 0; tries = 0
    while evals < budget and wr > 0:
        cand = th + sig * np.random.randn(P)
        c2, w2 = rnn_loss(cand, H, n_in, Xf, Yf)
        evals += 1; tries += 1
        if c2 <= ce:
            th = cand; ce = c2; wr = w2; succ += 1
        if tries == 50:
            rate = succ / 50.0
            if rate > 0.2:
                sig *= 1.5
            else:
                sig /= 1.5
            sig = min(max(sig, 1e-4), 2.0)
            succ = 0; tries = 0
    return th, evals, wr, wr == 0


from search_local import decode_arr as _d

@nb.njit(cache=True)
def hc_arr_t(n_in, m, g, X, tgt, budget, restart_after, seed, bits_out, thr):
    """hc_arr that stops when training mismatches <= thr (approximate objective). Returns (evals, restarts, ok); the program is left in bits_out."""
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
            if cur <= thr:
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
def luby_i(i):
    """Luby sequence 1,1,2,1,1,2,4,... (1-based)."""
    while True:
        k = 1
        while (1 << k) - 1 < i:
            k += 1
        if (1 << k) - 1 == i:
            return 1 << (k - 1)
        i = i - (1 << (k - 1)) + 1


@nb.njit(cache=True)
def hc_arr_luby(n_in, m, g, X, tgt, budget, unit, seed, bits_out):
    """hc_arr with restart threshold unit*luby(i) (no per-task tuning). Returns (evals, restarts, ok); the program is left in bits_out."""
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
        restart_after = unit * luby_i(restarts)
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
def hc_arr_w(n_in, m, g, X, tgt, budget, restart_after, seed, bits_out, use_init):
    """hc_arr that starts the first run from the bits already in bits_out when use_init. Returns (evals, restarts, ok); the program is left in bits_out."""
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
            if not (restarts == 1 and use_init):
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
