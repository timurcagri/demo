import sys, json, time
import numpy as np
from isa import *
from tasks import SEQ, exhaustive_streams, random_streams

def spec_seq(name, X):
    """X: [S,T] ints -> expected output sequences [S, Lo]."""
    a = X
    if name in SEQ:
        return SEQ[name](a[:, :, None]).astype(np.int64)
    if name == "DOUBLE":
        return np.repeat(a, 2, axis=1)
    if name == "PAIRXOR":
        return a[:, 0::2] ^ a[:, 1::2]
    if name == "DROPODD":
        return a[:, 0::2]
    raise KeyError(name)

TASKS = list(SEQ) + ["DOUBLE", "PAIRXOR", "DROPODD"]

def verify(prog, name):
    rng = np.random.default_rng(7)
    Xe = exhaustive_streams(1, 12)[:, :, 0].astype(np.int64)
    Xr = rng.integers(0, 2, size=(2000, 40)).astype(np.int64)
    for Xv in (Xe, Xr):
        Y = spec_seq(name, Xv)
        for i in range(len(Xv)):
            o = run_ref(prog, [int(v) for v in Xv[i]])
            if o is None or list(o) != [int(v) for v in Y[i]]: return False
    return True

if __name__ == "__main__":
    maxB = int(sys.argv[1]); names = sys.argv[2:] or TASKS
    rng = np.random.default_rng(0)
    X = rng.integers(0, 2, size=(32, 12)).astype(np.int64)
    out = open("../results/bfn_isa_search.jsonl", "a")
    for name in names:
        Y = spec_seq(name, X).astype(np.int64)
        t0 = time.time(); scanned = 0; found = None
        for B in range(4, maxB + 1):
            cands = scan(B, X, Y)
            scanned += 1 << B
            for c in cands:
                prog = decode_prog(c, B)
                if verify(prog, name):
                    found = dict(task=name, bits=B, code=c, n_instr=len(prog), loop=has_backward_jnz(prog), prog=fmt(prog)); break
            if found: break
        rec = found or dict(task=name, bits=None, maxbits=maxB)
        rec.update(scanned_upper=scanned, secs=round(time.time() - t0, 1))
        print(json.dumps(rec), flush=True); out.write(json.dumps(rec) + "\n"); out.flush()
