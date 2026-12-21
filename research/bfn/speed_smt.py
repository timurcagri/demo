"""A29 T1: speed-size trade-off for the JNZ machine code. Same SMT encoding as isa_smt.py but the step budget is a*L+2 for a sequence of length L,
and every reported program is re-checked for correctness AND for steps <= a*L+2 on exhaustive length<=12 and random length-40 streams."""
import sys, json, time, argparse, math
import numpy as np
import z3
from isa import OP_LUT, OP_IN, OP_OUT, OP_JNZ, fmt, has_backward_jnz
from isa_smt import build, extract, bits_of
from run_isa_search import spec_seq
from tasks import exhaustive_streams


def run_steps(prog, x, limit=2000):
    n = len(prog); r = [0, 0, 0, 1]; pc = 0; ip = 0; out = []; steps = 0
    while pc < n:
        steps += 1
        if steps > limit: return None, steps
        op, d, a, b, tt, t = prog[pc]
        if op == OP_LUT:
            v = (tt >> (2 * r[a] + r[b])) & 1
            if d != 3: r[d] = v
        elif op == OP_IN:
            if ip >= len(x): return out, steps
            if d != 3: r[d] = x[ip]
            ip += 1
        elif op == OP_OUT:
            out.append(r[a])
        else:
            if r[a] != 0: pc = t % n; continue
        pc += 1
    return out, steps


def cex(prog, name, a, k=3):
    bad = []
    for L in range(1, 13):
        Xv = exhaustive_streams(1, L)[:, :, 0].astype(np.int64); Y = spec_seq(name, Xv)
        for i in range(len(Xv)):
            o, st = run_steps(prog, [int(v) for v in Xv[i]])
            if o is None or list(o) != [int(v) for v in Y[i]] or st > math.ceil(a * L) + 2:
                bad.append((list(map(int, Xv[i])), list(map(int, Y[i]))))
                if len(bad) >= k: return bad
    rng = np.random.default_rng(7); Xr = rng.integers(0, 2, size=(500, 40)).astype(np.int64); Y = spec_seq(name, Xr)
    for i in range(len(Xr)):
        o, st = run_steps(prog, [int(v) for v in Xr[i]])
        if o is None or list(o) != [int(v) for v in Y[i]] or st > math.ceil(a * 40) + 2:
            bad.append((list(map(int, Xr[i][:20])), list(map(int, Y[i][:20])))); break      # shorter prefix keeps the unrolling small
    return bad


def solve(name, a, nmin=4, nmax=8, cap=120.0, seed=0):
    rng = np.random.default_rng(seed)
    X0 = rng.integers(0, 2, size=(12, 6)).astype(np.int64); Y0 = spec_seq(name, X0)
    seqs = [list(map(int, r)) for r in X0]; ys = [list(map(int, r)) for r in Y0]
    t0 = time.time(); log = []
    for n in range(nmin, nmax + 1):
        sq, yq = list(seqs), list(ys)
        for it in range(30):
            left = cap - (time.time() - t0)
            if left <= 0: return dict(task=name, a=a, status="timeout", n=n, secs=time.time() - t0, log=log)
            tb = time.time()
            s, V = build(n, sq, yq, lambda L: math.ceil(a * L) + 2)
            s.set("timeout", int(left * 1000)); r = s.check()
            log.append(dict(n=n, it=it, res=str(r), secs=round(time.time() - tb, 1), nseq=len(sq)))
            if r == z3.unsat: break
            if r != z3.sat: return dict(task=name, a=a, status="timeout", n=n, secs=time.time() - t0, log=log)
            prog = extract(s.model(), n, V); bad = cex(prog, name, a)
            if not bad:
                sts = [run_steps(prog, [int(v) for v in x])[1] / max(1, len(x)) for x in exhaustive_streams(1, 12)[:200, :, 0]]
                return dict(task=name, a=a, status="found", n=n, bits=bits_of(prog), prog=fmt(prog), steps_per_input_len12=float(np.mean(sts)),
                            secs=time.time() - t0, log=log)
            for x, y in bad: sq.append(x); yq.append(y)
    return dict(task=name, a=a, status="unsat_up_to_nmax", nmax=nmax, secs=time.time() - t0, log=log)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--tasks", default="RUNPAR,SEEN1,DROPODD,DIFF"); ap.add_argument("--a", default="4,3.5,3")
    ap.add_argument("--cap", type=float, default=120.0); ap.add_argument("--out", required=True)
    o = ap.parse_args()
    for name in o.tasks.split(","):
        for a in map(float, o.a.split(",")):
            r = solve(name, a, cap=o.cap)
            print(json.dumps({k: v for k, v in r.items() if k != "log"}), flush=True)
            open(o.out, "a").write(json.dumps(r) + "\n")
