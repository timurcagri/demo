"""Binary machine code with JNZ (user's proposal). See PROTOCOL A16. Python reference interpreter + numba shortest-first scanner."""
import numpy as np
import numba as nb

OP_LUT, OP_IN, OP_OUT, OP_JNZ = 0, 1, 2, 3
OPLEN = {OP_LUT: 12, OP_IN: 4, OP_OUT: 4, OP_JNZ: 7}


def decode_prog(code, B):
    """int code of B bits -> list of instructions (op, d, a, b, tt, t)."""
    prog = []; pos = 0
    while pos + 2 <= B:
        op = (code >> pos) & 3
        n = OPLEN[op]
        if pos + n > B: break
        f = code >> (pos + 2)
        if op == OP_LUT:
            prog.append((op, f & 3, (f >> 2) & 3, (f >> 4) & 3, (f >> 6) & 15, 0))
        elif op == OP_IN:
            prog.append((op, f & 3, 0, 0, 0, 0))
        elif op == OP_OUT:
            prog.append((op, 0, f & 3, 0, 0, 0))
        else:
            prog.append((op, 0, f & 3, 0, 0, (f >> 2) & 7))
        pos += n
    return prog


def fmt(prog):
    s = []
    for (op, d, a, b, tt, t) in prog:
        s.append({0: f"r{d}=lut{tt:04b}(r{a},r{b})", 1: f"IN r{d}", 2: f"OUT r{a}", 3: f"JNZ r{a},{t % max(1, len(prog))}"}[op])
    return "; ".join(s)


def has_backward_jnz(prog):
    n = len(prog)
    return any(op == OP_JNZ and (t % n) <= i for i, (op, d, a, b, tt, t) in enumerate(prog)) if n else False


def run_ref(prog, x, steplimit=300):
    """x: list of input bits. Returns output list, or None if step limit hit."""
    n = len(prog)
    r = [0, 0, 0, 1]; pc = 0; ip = 0; out = []; steps = 0
    while pc < n:
        steps += 1
        if steps > steplimit: return None
        op, d, a, b, tt, t = prog[pc]
        if op == OP_LUT:
            v = (tt >> (2 * r[a] + r[b])) & 1
            if d != 3: r[d] = v
        elif op == OP_IN:
            if ip >= len(x): return out
            if d != 3: r[d] = x[ip]
            ip += 1
        elif op == OP_OUT:
            out.append(r[a])
        else:
            if r[a] != 0:
                pc = t % n; continue
        pc += 1
    return out


@nb.njit(cache=True)
def _scan(start, end, B, X, Y, LO):
    S, T = X.shape
    ops = np.zeros(B // 4 + 2, np.int64); dd = np.zeros_like(ops); aa = np.zeros_like(ops)
    bb = np.zeros_like(ops); tts = np.zeros_like(ops); tg = np.zeros_like(ops)
    r = np.zeros(4, np.int64)
    lens = np.array([12, 4, 4, 7])
    for code in range(start, end):
        n = 0; pos = 0
        while pos + 2 <= B:
            op = (code >> pos) & 3
            L = lens[op]
            if pos + L > B:
                break
            f = code >> (pos + 2)
            ops[n] = op
            if op == 0:
                dd[n] = f & 3; aa[n] = (f >> 2) & 3; bb[n] = (f >> 4) & 3; tts[n] = (f >> 6) & 15
            elif op == 1:
                dd[n] = f & 3
            elif op == 2:
                aa[n] = f & 3
            else:
                aa[n] = f & 3; tg[n] = (f >> 2) & 7
            pos += L; n += 1
        if n == 0:
            continue
        ok = True
        for s in range(S):
            r[0] = 0; r[1] = 0; r[2] = 0; r[3] = 1
            pc = 0; ip = 0; op_ = 0; steps = 0
            while pc < n:
                steps += 1
                if steps > 300:
                    ok = False; break
                o = ops[pc]
                if o == 0:
                    v = (tts[pc] >> (2 * r[aa[pc]] + r[bb[pc]])) & 1
                    if dd[pc] != 3:
                        r[dd[pc]] = v
                elif o == 1:
                    if ip >= T:
                        break
                    if dd[pc] != 3:
                        r[dd[pc]] = X[s, ip]
                    ip += 1
                elif o == 2:
                    if op_ >= LO or r[aa[pc]] != Y[s, op_]:
                        ok = False; break
                    op_ += 1
                else:
                    if r[aa[pc]] != 0:
                        pc = tg[pc] % n
                        continue
                pc += 1
            if not ok:
                break
            if op_ != LO:
                ok = False; break
        if ok:
            return code
    return -1


@nb.njit(parallel=True, cache=True)
def _scan_par(nchunks, total, B, X, Y, LO):
    res = np.full(nchunks, -1, np.int64)
    step = (total + nchunks - 1) // nchunks
    for c in nb.prange(nchunks):
        s = c * step; e = min(total, s + step)
        if s < e:
            res[c] = _scan(s, e, B, X, Y, LO)
    return res


def scan(B, X, Y, nchunks=64):
    return [int(c) for c in _scan_par(nchunks, 1 << B, B, X, Y, Y.shape[1]) if c >= 0]
