"""S2 (A19): whole-program search for the JNZ machine code by SMT (z3), CEGIS over input sequences.
Program = n symbolic instructions (op d a b tt t); semantics identical to isa.run_ref (r0..r2 mutable, r3 = const 1, halting by falling off the
end or by IN exhaustion, target t is taken directly in 0..n-1 which is the same set as t%n). Cost in the bit view = sum of the opcode lengths
(LUT 12, IN 4, OUT 4, JNZ 7), computed from the solved program."""
import sys, json, time, argparse
import numpy as np
import z3
from isa import OP_LUT, OP_IN, OP_OUT, OP_JNZ, OPLEN, run_ref, fmt, has_backward_jnz
from run_isa_search import spec_seq, TASKS
from tasks import exhaustive_streams


def steps_for(L):
    return int(np.ceil(6.7 * L))      # L=6 -> 41 -> capped to 40 below


def build(n, seqs, ys, steps):
    """Return (solver, vars) with the program symbolic and all sequences unrolled."""
    s = z3.Solver()
    op = [z3.BitVec(f"op{i}", 2) for i in range(n)]
    d = [z3.BitVec(f"d{i}", 2) for i in range(n)]
    a = [z3.BitVec(f"a{i}", 2) for i in range(n)]
    b = [z3.BitVec(f"b{i}", 2) for i in range(n)]
    tt = [[z3.Bool(f"tt{i}_{k}") for k in range(4)] for i in range(n)]
    tg = [z3.BitVec(f"t{i}", 4) for i in range(n)]
    for i in range(n):
        s.add(z3.ULT(tg[i], n))
    def sel(pc, arr, default):
        e = default
        for p in range(n - 1, -1, -1):
            e = z3.If(pc == p, arr[p], e)
        return e
    def reg(rs, idx):                 # rs = [r0, r1, r2]; r3 = True
        return z3.If(idx == 0, rs[0], z3.If(idx == 1, rs[1], z3.If(idx == 2, rs[2], z3.BoolVal(True))))
    for q, (x, y) in enumerate(zip(seqs, ys)):
        L = len(x); LO = len(y); K = min(steps(L), 400)
        pc = z3.BitVecVal(0, 4); halted = z3.BoolVal(False)
        rs = [z3.BoolVal(False)] * 3
        ip = z3.BitVecVal(0, 4); oc = z3.BitVecVal(0, 4)
        for k in range(K):
            o = sel(pc, op, z3.BitVecVal(0, 2)); D = sel(pc, d, z3.BitVecVal(0, 2))
            A = sel(pc, a, z3.BitVecVal(0, 2)); Bq = sel(pc, b, z3.BitVecVal(0, 2)); G = sel(pc, tg, z3.BitVecVal(0, 4))
            T4 = [sel(pc, [tt[i][c] for i in range(n)], z3.BoolVal(False)) for c in range(4)]
            ra, rb = reg(rs, A), reg(rs, Bq)
            lutv = z3.If(ra, z3.If(rb, T4[3], T4[2]), z3.If(rb, T4[1], T4[0]))
            xin = z3.BoolVal(False)
            for i in range(L - 1, -1, -1):
                xin = z3.If(ip == i, z3.BoolVal(bool(x[i])), xin)
            yv = z3.BoolVal(False)
            for i in range(LO - 1, -1, -1):
                yv = z3.If(oc == i, z3.BoolVal(bool(y[i])), yv)
            live = z3.Not(halted)
            is_lut, is_in, is_out, is_jnz = o == OP_LUT, o == OP_IN, o == OP_OUT, o == OP_JNZ
            exhausted = z3.And(is_in, z3.UGE(ip, L))
            # OUT must match spec and not overflow
            s.add(z3.Implies(z3.And(live, is_out), z3.And(z3.ULT(oc, LO), ra == yv)))
            wval = z3.If(is_lut, lutv, xin)
            writes = z3.And(live, z3.Or(is_lut, z3.And(is_in, z3.Not(exhausted))), D != 3)
            nrs = [z3.If(z3.And(writes, D == c), wval, rs[c]) for c in range(3)]
            nip = z3.If(z3.And(live, is_in, z3.Not(exhausted)), ip + 1, ip)
            noc = z3.If(z3.And(live, is_out), oc + 1, oc)
            jump = z3.And(is_jnz, ra)
            npc = z3.If(z3.And(live, jump), G, z3.If(live, pc + 1, pc))
            nh = z3.Or(halted, z3.And(live, exhausted), z3.And(live, z3.Not(jump), z3.Not(exhausted), z3.Extract(3, 0, pc + 1) == n),
                       z3.And(live, jump, G == n))      # G<n so last disjunct is never true
            pc, rs, ip, oc, halted = z3.simplify(npc), nrs, nip, noc, nh
            # keep terms from blowing up: introduce named vars per step
            vpc = z3.BitVec(f"pc_{q}_{k}", 4); s.add(vpc == pc); pc = vpc
            nr = []
            for c in range(3):
                v = z3.Bool(f"r{c}_{q}_{k}"); s.add(v == rs[c]); nr.append(v)
            rs = nr
            vip = z3.BitVec(f"ip_{q}_{k}", 4); s.add(vip == ip); ip = vip
            voc = z3.BitVec(f"oc_{q}_{k}", 4); s.add(voc == oc); oc = voc
            vh = z3.Bool(f"h_{q}_{k}"); s.add(vh == halted); halted = vh
        s.add(halted)
        s.add(oc == LO)
    return s, (op, d, a, b, tt, tg)


def extract(model, n, V):
    op, d, a, b, tt, tg = V
    prog = []
    for i in range(n):
        o = model.eval(op[i], model_completion=True).as_long()
        dd = model.eval(d[i], model_completion=True).as_long()
        aa = model.eval(a[i], model_completion=True).as_long()
        bb = model.eval(b[i], model_completion=True).as_long()
        t_ = sum((1 if z3.is_true(model.eval(tt[i][c], model_completion=True)) else 0) << c for c in range(4))
        g = model.eval(tg[i], model_completion=True).as_long()
        prog.append((o, dd if o in (OP_LUT, OP_IN) else 0, aa if o in (OP_LUT, OP_OUT, OP_JNZ) else 0, bb if o == OP_LUT else 0,
                     t_ if o == OP_LUT else 0, g if o == OP_JNZ else 0))
    return prog


def counterexamples(prog, name, maxlen=12, k=3):
    X = np.concatenate([exhaustive_streams(1, L)[:, :, 0] for L in range(1, maxlen + 1)], axis=0) if False else None
    bad = []
    for L in range(2 if name == 'PAIRXOR' else 1, maxlen + 1, 2 if name == 'PAIRXOR' else 1):   # PAIRXOR spec is only defined for even lengths (A24 fix)
        Xv = exhaustive_streams(1, L)[:, :, 0].astype(np.int64)
        Y = spec_seq(name, Xv)
        for i in range(len(Xv)):
            o = run_ref(prog, [int(v) for v in Xv[i]], steplimit=400)
            if o is None or list(o) != [int(v) for v in Y[i]]:
                bad.append((list(map(int, Xv[i])), list(map(int, Y[i]))))
                if len(bad) >= k: return bad
    rng = np.random.default_rng(7)
    Xr = rng.integers(0, 2, size=(1000, 40)).astype(np.int64)
    Y = spec_seq(name, Xr)
    for i in range(len(Xr)):
        o = run_ref(prog, [int(v) for v in Xr[i]], steplimit=400)
        if o is None or list(o) != [int(v) for v in Y[i]]:
            L = 14 if False else 40
            bad.append((list(map(int, Xr[i])), list(map(int, Y[i]))))
            break
    return bad


def bits_of(prog):
    return sum(OPLEN[p[0]] for p in prog)


def solve_task(name, nmin=4, nmax=8, cap=600.0, seed=0, ntrain=12, L0=6):
    rng = np.random.default_rng(seed)
    X0 = rng.integers(0, 2, size=(ntrain, L0)).astype(np.int64)
    Y0 = spec_seq(name, X0)
    seqs = [list(map(int, r)) for r in X0]; ys = [list(map(int, r)) for r in Y0]
    t0 = time.time(); log = []
    for n in range(nmin, nmax + 1):
        sq, yq = list(seqs), list(ys)
        for it in range(40):
            left = cap - (time.time() - t0)
            if left <= 0:
                return dict(task=name, status="timeout", n=n, secs=time.time() - t0, log=log)
            tb = time.time()
            s, V = build(n, sq, yq, lambda L: min(40 if L <= 6 else steps_for(L), 400))
            s.set("timeout", int(left * 1000))
            r = s.check()
            log.append(dict(n=n, it=it, res=str(r), secs=round(time.time() - tb, 1), nseq=len(sq)))
            if r == z3.unsat:
                break
            if r != z3.sat:
                return dict(task=name, status="timeout", n=n, secs=time.time() - t0, log=log)
            prog = extract(s.model(), n, V)
            bad = counterexamples(prog, name)
            if not bad:
                return dict(task=name, status="found", n=n, bits=bits_of(prog), loop=has_backward_jnz(prog), prog=fmt(prog),
                            secs=time.time() - t0, log=log)
            for x, y in bad:
                sq.append(x); yq.append(y)
        else:
            return dict(task=name, status="cegis_maxiter", n=n, secs=time.time() - t0, log=log)
    return dict(task=name, status="unsat_up_to_nmax", nmax=nmax, secs=time.time() - t0, log=log)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--tasks", default=",".join(TASKS))
    ap.add_argument("--nmin", type=int, default=4)
    ap.add_argument("--nmax", type=int, default=8)
    ap.add_argument("--cap", type=float, default=600.0)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    for name in a.tasks.split(","):
        r = solve_task(name, a.nmin, a.nmax, a.cap)
        print(json.dumps({k: v for k, v in r.items() if k != "log"}), flush=True)
        open(a.out, "a").write(json.dumps(r) + "\n")
