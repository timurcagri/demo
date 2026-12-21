"""E2: gradient-trained baselines on the same bit-serial tasks. Per-tick output; train on length-8 streams, test on 64.
Metric: fraction of random 64-tick streams on which ALL 64 outputs are correct (seq-exact @64)."""
import json, sys, time, math
import numpy as np
import torch, torch.nn as nn
from tasks import SPECS, random_streams
torch.set_num_threads(2)

class LSTMNet(nn.Module):
    def __init__(self, n_in, h=128, layers=2):
        super().__init__(); self.rnn = nn.LSTM(n_in, h, layers, batch_first=True); self.out = nn.Linear(h, 1)
    def forward(self, x): return self.out(self.rnn(x)[0]).squeeze(-1)

class TfNet(nn.Module):
    def __init__(self, n_in, d=128, layers=3, heads=4, maxlen=512):
        super().__init__()
        self.inp = nn.Linear(n_in, d)
        pe = torch.zeros(maxlen, d); pos = torch.arange(maxlen)[:, None]; div = torch.exp(torch.arange(0, d, 2) * (-math.log(10000.0) / d))
        pe[:, 0::2] = torch.sin(pos * div); pe[:, 1::2] = torch.cos(pos * div); self.register_buffer("pe", pe)
        self.enc = nn.TransformerEncoder(nn.TransformerEncoderLayer(d, heads, 4 * d, batch_first=True, dropout=0.0), layers)
        self.out = nn.Linear(d, 1)
    def forward(self, x):
        T = x.shape[1]
        mask = torch.triu(torch.ones(T, T, dtype=torch.bool), 1)
        return self.out(self.enc(self.inp(x) + self.pe[:T], mask=mask)).squeeze(-1)

def make_pool(spec, n_in, n_seq, T, rng):
    X = random_streams(n_in, n_seq, T, rng)
    return X, spec(X)

def train_eval(kind, task, n_seq, steps=3000, T=8, seed=0, lr=3e-3, bs=256):
    spec = SPECS[task]; n_in = spec.n_in
    rng = np.random.default_rng(seed); torch.manual_seed(seed)
    X, Y = make_pool(spec, n_in, n_seq, T, rng)
    Xt = torch.tensor(X, dtype=torch.float32); Yt = torch.tensor(Y, dtype=torch.float32)
    net = LSTMNet(n_in) if kind == "lstm" else TfNet(n_in)
    opt = torch.optim.Adam(net.parameters(), lr=lr); lossf = nn.BCEWithLogitsLoss()
    t0 = time.time()
    for s in range(steps):
        idx = torch.randint(0, len(Xt), (min(bs, len(Xt)),))
        loss = lossf(net(Xt[idx]), Yt[idx]); opt.zero_grad(); loss.backward(); opt.step()
    res = dict(kind=kind, task=task, n_seq=n_seq, steps=steps, seed=seed, final_loss=round(float(loss), 4), secs=round(time.time() - t0, 1))
    net.eval()
    with torch.no_grad():
        for L in (8, 16, 32, 64):
            Xe = random_streams(n_in, 2000, L, np.random.default_rng(1000 + L)); Ye = spec(Xe)
            P = (net(torch.tensor(Xe, dtype=torch.float32)) > 0).numpy().astype(np.uint8)
            res[f"exact@{L}"] = round(float((P == Ye).all(axis=1).mean()), 4)
    return res

if __name__ == "__main__":
    mode = sys.argv[1]
    out = open("../results/bfn_E2.jsonl", "a")
    if mode == "tasks":
        for task in ["ADD", "SUB", "NEG", "T3", "T5", "T7", "T13", "LIN32", "ADD3", "ADD4", "DOT35"]:
            for kind in ("lstm", "tf"):
                if kind == "tf" and task not in ("ADD", "T3", "T7", "ADD3"): continue   # transformer limited to the pre-registered falsifier tasks (compute)
                r = train_eval(kind, task, n_seq=20000, steps=3000)
                print(json.dumps(r), flush=True); out.write(json.dumps(r) + "\n"); out.flush()
    elif mode == "samples":
        for n_seq in (8, 16, 32, 64, 128, 512, 2048):
            for seed in (0, 1):
                r = train_eval("lstm", "ADD", n_seq=n_seq, steps=3000, seed=seed); r["mode"] = "samples"
                print(json.dumps(r), flush=True); out.write(json.dumps(r) + "\n"); out.flush()
