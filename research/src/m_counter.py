"""Exhaustive enumeration of small 1-counter machines (counter>=0, zero-test, push/pop/stay; pop at zero = dead)."""
import itertools, time
import numpy as np
from numba import njit


@njit(cache=True)
def _run(ts, td, acc, seq, n):
    s = 0; c = 0
    for i in range(n):
        a = seq[i]
        z = 1 if c == 0 else 0
        d = td[s, a, z]
        if ts[s, a, z] < 0 or (c == 0 and d == -1):
            return 0
        s = ts[s, a, z]; c += d
    return acc[s, 1 if c == 0 else 0]


@njit(cache=True)
def _enumerate(K, X, lens, y, max_hits):
    n_ent = K * 2 * 2
    opts = K * 3 + 1   # +1 = explicit dead option
    total_t = 1
    for _ in range(n_ent):
        total_t *= opts
    total = total_t * (1 << (2 * K))
    ts = np.zeros((K, 2, 2), dtype=np.int64); td = np.zeros((K, 2, 2), dtype=np.int64)
    acc = np.zeros((K, 2), dtype=np.int64)
    hits = np.zeros((max_hits, n_ent + 2 * K), dtype=np.int64)
    nh = 0; evals = 0
    for idx in range(total):
        r = idx
        for e in range(n_ent):
            o = r % opts; r //= opts
            s = e // 4; a = (e // 2) % 2; z = e % 2
            if o == K * 3:
                ts[s, a, z] = -1; td[s, a, z] = 0
            else:
                ts[s, a, z] = o // 3; td[s, a, z] = o % 3 - 1
        for e in range(2 * K):
            acc[e // 2, e % 2] = r % 2; r //= 2
        ok = True
        for i in range(X.shape[0]):
            evals += 1
            if _run(ts, td, acc, X[i], lens[i]) != y[i]:
                ok = False
                break
        if ok and nh < max_hits:
            for e in range(n_ent):
                s = e // 4; a = (e // 2) % 2; z = e % 2
                hits[nh, e] = (K * 3) if ts[s, a, z] < 0 else (ts[s, a, z] * 3 + td[s, a, z] + 1)
            for e in range(2 * K):
                hits[nh, n_ent + e] = acc[e // 2, e % 2]
            nh += 1
    return hits[:nh], total, evals


def counter_search(seqs, labels, k_max=2, max_hits=50):
    """Sort strings shortest-first (fast rejection). Returns first K with a consistent machine."""
    order = sorted(range(len(seqs)), key=lambda i: len(seqs[i]))
    L = max(1, max(len(q) for q in seqs))
    X = np.zeros((len(seqs), L), dtype=np.int64); lens = np.zeros(len(seqs), dtype=np.int64)
    for j, i in enumerate(order):
        X[j, :len(seqs[i])] = seqs[i]; lens[j] = len(seqs[i])
    y = np.asarray(labels, dtype=np.int64)[order]
    t0 = time.time(); tot_evals = 0; tot_machines = 0
    for K in range(1, k_max + 1):
        hits, total, evals = _enumerate(K, X, lens, y, max_hits)
        tot_evals += evals; tot_machines += total
        if len(hits):
            return dict(status="found", K=K, hits=hits, n_hits=len(hits), machines_enumerated=tot_machines,
                        seq_evals=tot_evals, seconds=time.time() - t0)
    return dict(status="none", K=None, hits=None, machines_enumerated=tot_machines, seq_evals=tot_evals, seconds=time.time() - t0)


def decode(K, hit):
    ts = np.zeros((K, 2, 2), dtype=np.int64); td = np.zeros((K, 2, 2), dtype=np.int64); acc = np.zeros((K, 2), dtype=np.int64)
    n_ent = K * 4
    for e in range(n_ent):
        s = e // 4; a = (e // 2) % 2; z = e % 2
        v = int(hit[e])
        if v == K * 3:
            ts[s, a, z] = -1; td[s, a, z] = 0
        else:
            ts[s, a, z] = v // 3; td[s, a, z] = v % 3 - 1
    for e in range(2 * K):
        acc[e // 2, e % 2] = hit[n_ent + e]
    return ts, td, acc


def run_batch(K, hit, X):
    ts, td, acc = decode(K, hit)
    out = np.zeros(len(X), dtype=np.int64)
    for i in range(len(X)):
        out[i] = _run(ts, td, acc, X[i], X.shape[1])
    return out


@njit(cache=True)
def _enumerate_noisy(K, X, lens, y, max_err, max_hits):
    """Like _enumerate but returns the machines with the FEWEST mismatches (<= max_err); early-abort above the best so far."""
    n_ent = K * 2 * 2
    opts = K * 3 + 1
    total_t = 1
    for _ in range(n_ent):
        total_t *= opts
    total = total_t * (1 << (2 * K))
    ts = np.zeros((K, 2, 2), dtype=np.int64); td = np.zeros((K, 2, 2), dtype=np.int64)
    acc = np.zeros((K, 2), dtype=np.int64)
    hits = np.zeros((max_hits, n_ent + 2 * K), dtype=np.int64)
    nh = 0; best = max_err
    for idx in range(total):
        r = idx
        for e in range(n_ent):
            o = r % opts; r //= opts
            s = e // 4; a = (e // 2) % 2; z = e % 2
            if o == K * 3:
                ts[s, a, z] = -1; td[s, a, z] = 0
            else:
                ts[s, a, z] = o // 3; td[s, a, z] = o % 3 - 1
        for e in range(2 * K):
            acc[e // 2, e % 2] = r % 2; r //= 2
        err = 0
        for i in range(X.shape[0]):
            if _run(ts, td, acc, X[i], lens[i]) != y[i]:
                err += 1
                if err > best:
                    break
        if err <= best:
            if err < best:
                best = err; nh = 0
            if nh < max_hits:
                for e in range(n_ent):
                    s = e // 4; a = (e // 2) % 2; z = e % 2
                    hits[nh, e] = (K * 3) if ts[s, a, z] < 0 else (ts[s, a, z] * 3 + td[s, a, z] + 1)
                for e in range(2 * K):
                    hits[nh, n_ent + e] = acc[e // 2, e % 2]
                nh += 1
    return hits[:nh], best


def counter_search_noisy(seqs, labels, k_max=2, max_err_frac=0.05, max_hits=50):
    """Fewest-mismatch counter machine over K<=k_max. Returns best (min errors, then smaller K)."""
    order = sorted(range(len(seqs)), key=lambda i: len(seqs[i]))
    L = max(1, max(len(q) for q in seqs))
    X = np.zeros((len(seqs), L), dtype=np.int64); lens = np.zeros(len(seqs), dtype=np.int64)
    for j, i in enumerate(order):
        X[j, :len(seqs[i])] = seqs[i]; lens[j] = len(seqs[i])
    y = np.asarray(labels, dtype=np.int64)[order]
    max_err = int(max_err_frac * len(seqs))
    t0 = time.time(); best = None
    for K in range(1, k_max + 1):
        hits, err = _enumerate_noisy(K, X, lens, y, max_err, max_hits)
        if len(hits) and (best is None or err < best["errors"]):
            best = dict(K=K, errors=int(err), hits=hits, n_hits=len(hits))
    if best: best["seconds"] = time.time() - t0; best["n_train"] = len(seqs)
    return best
