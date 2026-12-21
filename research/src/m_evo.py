"""(1+1) hill climbing on Moore-machine tables with random restarts. Cost = #fitness evaluations."""
import time
import numpy as np
from numba import njit
from core import Machine, A


@njit(cache=True)
def _fit(delta, out, X, lens, y):
    good = 0
    for i in range(X.shape[0]):
        s = 0
        for t in range(lens[i]):
            s = delta[s, X[i, t]]
        if out[s] == y[i]:
            good += 1
    return good


@njit(cache=True)
def _climb(K, C, X, lens, y, budget, patience, seed):
    np.random.seed(seed)
    N = X.shape[0]
    best_delta = np.zeros((K, 2), dtype=np.int64); best_out = np.zeros(K, dtype=np.int64)
    best_fit = -1
    evals = 0
    while evals < budget:
        delta = np.random.randint(0, K, size=(K, 2)).astype(np.int64)
        out = np.random.randint(0, C, size=K).astype(np.int64)
        cur = _fit(delta, out, X, lens, y); evals += 1
        since = 0
        while evals < budget and since < patience:
            s = np.random.randint(0, K)
            if np.random.random() < 0.7:
                a = np.random.randint(0, 2); old = delta[s, a]
                delta[s, a] = np.random.randint(0, K)
                f = _fit(delta, out, X, lens, y); evals += 1
                if f >= cur:
                    since = 0 if f > cur else since + 1
                    cur = f
                else:
                    delta[s, a] = old; since += 1
            else:
                old = out[s]; out[s] = np.random.randint(0, C)
                f = _fit(delta, out, X, lens, y); evals += 1
                if f >= cur:
                    since = 0 if f > cur else since + 1
                    cur = f
                else:
                    out[s] = old; since += 1
            if cur > best_fit:
                best_fit = cur; best_delta[:] = delta; best_out[:] = out
            if cur == N:
                return best_delta, best_out, best_fit, evals
    return best_delta, best_out, best_fit, evals


def hill_climb(seqs, labels, K, C, seed=0, budget=1_000_000, patience=20000):
    N = len(seqs)
    L = max(1, max(len(q) for q in seqs))
    X = np.zeros((N, L), dtype=np.int64); lens = np.zeros(N, dtype=np.int64)
    for i, q in enumerate(seqs):
        X[i, :len(q)] = q; lens[i] = len(q)
    y = np.asarray(labels, dtype=np.int64)
    t0 = time.time()
    d, o, f, ev = _climb(K, C, X, lens, y, budget, patience, seed)
    return dict(status="fit" if f == N else "nofit", machine=Machine(d, o), evals=int(ev),
                token_steps=int(ev) * int(lens.sum()), seconds=time.time() - t0, train_acc=f / N)
