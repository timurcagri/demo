"""E-bit: shortest-first search over raw bitstrings (program = binary code). Which tasks are found, how many bits, is a loop found?"""
import sys, json, time, itertools
import numpy as np
from mealy import *
from bitcode import *
from tasks import *

def feedback_cycle(mm):
    """True if some register's next-state depends (combinationally through gates) on a register in a cycle of the register graph."""
    n_in, m, g = mm.n_in, mm.m, mm.g
    W0 = n_in + m
    dep = {}   # wire -> set of register indices it depends on (within one tick)
    for w in range(n_in): dep[w] = set()
    for i in range(m): dep[n_in + i] = {i}
    for j, (u, v, tt) in enumerate(mm.gates): dep[W0 + j] = dep[u] | dep[v]
    edges = {i: dep[mm.ns[i]] for i in range(m)}   # reg i's next value depends on regs in edges[i]
    # cycle detection among regs (edge r -> i if i depends on r)
    for s in range(m):
        seen = set(); stack = [s]
        while stack:
            x = stack.pop()
            for i in range(m):
                if x in edges[i] and i not in seen:
                    if i == s: return True
                    seen.add(i); stack.append(i)
    return False

def classes(maxbits, n_in=1):
    out = []
    for m in range(0, 4):
        for g in range(0, 6):
            if g > 0 and n_in + m < 2: continue
            B = code_bits(n_in, m, g)
            if B <= maxbits: out.append((B, m, g))
    return sorted(out)

if __name__ == "__main__":
    maxbits = int(sys.argv[1]) if len(sys.argv) > 1 else 28
    names = sys.argv[2:] or list(SEQ)
    rng = np.random.default_rng(0)
    Xb = random_streams(1, 64, 12, rng)
    Xp = np.stack([pack(Xb[:, :, 0])], 0)[:, :, 0]          # [1, T] uint64
    out = open("../results/bfn_bitsearch.jsonl", "a")
    cls = classes(maxbits)
    print("classes (bits,m,g):", cls, flush=True)
    for name in names:
        spec = SPECS[name]
        tgt = pack(spec(Xb))[:, 0]
        scanned = 0; t0 = time.time(); found = None
        for (B, m, g) in cls:
            Xr = np.ascontiguousarray(Xp[:, :, None][:, :, 0])           # [n_in, T]
            t1 = time.time()
            res, _ = enum_search(1, m, g, Xr, tgt)
            dt = time.time() - t1
            scanned += (1 << B)
            for c in res:
                mm = decode(c, 1, m, g)
                Xv = random_streams(1, 2000, 40, np.random.default_rng(5))
                Xe = exhaustive_streams(1, 12)
                ok = (simulate_bits(mm, Xv) == spec(Xv)).all() and (simulate_bits(mm, Xe) == spec(Xe)).all()
                if ok:
                    found = dict(task=name, bits=B, m=m, g=g, code=c, loop=feedback_cycle(mm), scanned_upper=scanned,
                                 secs=time.time() - t0, net=repr(mm)); break
            if found: break
        if not found:
            found = dict(task=name, bits=None, scanned_upper=scanned, secs=time.time() - t0, net=None, maxbits=maxbits)
        print(json.dumps({k: v for k, v in found.items() if k != 'net'}), flush=True)
        out.write(json.dumps(found) + "\n"); out.flush()
