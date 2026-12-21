"""Differentiable FSM: softmax transition tensors trained by GD, then discretized (argmax)."""
import time
import numpy as np
import torch
from core import Machine, A


def pad_batch(seqs, labels):
    L = max(1, max(len(q) for q in seqs))
    X = np.full((len(seqs), L), A, dtype=np.int64)  # index A = pad = identity transition
    for i, q in enumerate(seqs):
        X[i, :len(q)] = q
    return torch.from_numpy(X), torch.from_numpy(np.asarray(labels, dtype=np.int64))


def train_softfsm(seqs, labels, K, C, seed=0, steps=2000, lr=0.1, check_every=20, init_scale=1.0):
    torch.manual_seed(seed)
    X, y = pad_batch(seqs, labels)
    N, L = X.shape
    W = torch.nn.Parameter(torch.randn(A, K, K) * init_scale)
    Wo = torch.nn.Parameter(torch.randn(K, C) * init_scale)
    opt = torch.optim.Adam([W, Wo], lr=lr)
    I = torch.eye(K)[None]
    t0 = time.time()
    best = 0.0
    for step in range(1, steps + 1):
        Tm = torch.cat([torch.softmax(W, -1), I], 0)       # (A+1, K, K)
        p = torch.zeros(N, K); p[:, 0] = 1.0
        for t in range(L):
            p = torch.bmm(p.unsqueeze(1), Tm[X[:, t]]).squeeze(1)
        probs = p @ torch.softmax(Wo, -1)
        loss = -torch.log(probs[torch.arange(N), y] + 1e-9).mean()
        opt.zero_grad(); loss.backward(); opt.step()
        if step % check_every == 0:
            with torch.no_grad():
                m = Machine(W.argmax(-1).numpy().T, Wo.argmax(-1).numpy())   # delta[s,a] = argmax_t W[a,s,t]
                acc = float((m.run_seqs(seqs) == np.asarray(labels)).mean())
            best = max(best, acc)
            if acc == 1.0:
                return dict(status="fit", machine=m, steps=step, token_steps=step * N * L, seconds=time.time() - t0, loss=float(loss.detach()))
    return dict(status="nofit", machine=m, steps=steps, token_steps=steps * N * L, seconds=time.time() - t0, loss=float(loss.detach()), best_train_acc=best)
