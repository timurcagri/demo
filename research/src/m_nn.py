"""Neural baselines trained by GD on fresh samples (most favorable data regime): small transformer, LSTM."""
import math, time
import numpy as np
import torch
import torch.nn as nn
from core import MachineTask


def sinusoid(L, d):
    pos = torch.arange(L).unsqueeze(1).float()
    div = torch.exp(torch.arange(0, d, 2).float() * (-math.log(10000.0) / d))
    pe = torch.zeros(L, d); pe[:, 0::2] = torch.sin(pos * div); pe[:, 1::2] = torch.cos(pos * div)
    return pe


class TransformerClf(nn.Module):
    def __init__(self, C, d=64, layers=2, heads=4, pos="sin", causal=False):
        super().__init__()
        self.d, self.pos, self.causal = d, pos, causal
        self.emb = nn.Embedding(2, d)
        enc = nn.TransformerEncoderLayer(d, heads, 4 * d, dropout=0.0, batch_first=True, norm_first=True)
        self.enc = nn.TransformerEncoder(enc, layers)
        self.head = nn.Linear(d, C)

    def forward(self, X):
        h = self.emb(X) * math.sqrt(self.d)
        if self.pos == "sin":
            h = h + sinusoid(X.shape[1], self.d)
        mask = nn.Transformer.generate_square_subsequent_mask(X.shape[1]) if self.causal else None
        return self.head(self.enc(h, mask=mask, is_causal=self.causal)[:, -1])


class LSTMClf(nn.Module):
    def __init__(self, C, d=64):
        super().__init__()
        self.emb = nn.Embedding(2, d)
        self.rnn = nn.LSTM(d, d, batch_first=True)
        self.head = nn.Linear(d, C)

    def forward(self, X):
        return self.head(self.rnn(self.emb(X))[0][:, -1])


def batch(task, L, B, rng):
    l = int(rng.integers(1, L + 1))
    if isinstance(task, MachineTask):
        X = rng.integers(0, 2, size=(B, l))
    else:
        X = task.sample(l, B, rng)
    return torch.from_numpy(X), torch.from_numpy(task(X))


@torch.no_grad()
def evaluate(model, task, lengths, rng, n=1000):
    model.eval()
    out = {}
    for l in lengths:
        X = task.sample(l, n, rng)
        y = task(X)
        pred = model(torch.from_numpy(X)).argmax(-1).numpy()
        out[l] = float((pred == y).mean())
    return out


def train_nn(kind, task, L=12, steps=4000, B=128, lr=1e-3, seed=0, id_stop=1.0, d=64, layers=2, pos="sin", causal=False, return_model=False):
    torch.manual_seed(seed); rng = np.random.default_rng(seed)
    C = task.n_classes
    model = TransformerClf(C, d=d, layers=layers, pos=pos, causal=causal) if kind == "transformer" else LSTMClf(C)
    opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=0.0)
    n_params = sum(p.numel() for p in model.parameters())
    t0 = time.time(); seen_tokens = 0; solved_at = None
    for step in range(1, steps + 1):
        model.train()
        X, y = batch(task, L, B, rng)
        loss = nn.functional.cross_entropy(model(X), y)
        opt.zero_grad(); loss.backward(); nn.utils.clip_grad_norm_(model.parameters(), 1.0); opt.step()
        seen_tokens += X.numel()
        if step % 200 == 0 and solved_at is None:
            idacc = float(np.mean(list(evaluate(model, task, [2, 6, 10, 12], np.random.default_rng(999), n=500).values())))
            if idacc >= 0.999:
                solved_at = dict(step=step, seconds=time.time() - t0, tokens=seen_tokens)
    id_acc = evaluate(model, task, [4, 8, 12], np.random.default_rng(1), n=1000)
    ood = evaluate(model, task, [24, 48, 96, 200], np.random.default_rng(2), n=1000)
    res = dict(kind=kind, params=n_params, id=id_acc, ood=ood, seconds=time.time() - t0, tokens=seen_tokens, solved_at=solved_at, final_loss=float(loss.detach()))
    if return_model: res['model'] = model
    return res
