"""E0: Turing completeness of the binary-only network by compilation. Random 2-counter (Minsky) machines are compiled to:
  control = a network of 2-input LUT gates (state bits + zero flags -> next-state bits + inc/dec commands),
  counters = W-bit binary registers updated ONLY by ripple chains of 2-input LUT gates (inc/dec) and a LUT OR-tree (zero test).
Every operation goes through lut(); no arithmetic on integers happens in the BFN executor. Traces are compared to a reference
Minsky simulator that uses Python ints. W is a resource bound (trap on overflow); the program does not depend on W."""
import json, sys, math
import numpy as np

AND, OR, XOR, ANDN, NOR = 8, 14, 6, 4, 1     # tt bit index = 2*x+y

def lut(tt, x, y):
    return (tt >> (2 * x + y)) & 1

class Builder:
    def __init__(self, n_inputs):
        self.n_in = n_inputs
        self.gates = []                 # (u, v, tt); wire ids: 0=const0, 1=const1, 2..2+n_in-1 inputs, then gates
        self.memo = {}
    def inp(self, i): return 2 + i
    def gate(self, u, v, tt):
        k = (u, v, tt)
        if k not in self.memo:
            self.gates.append(k); self.memo[k] = 2 + self.n_in + len(self.gates) - 1
        return self.memo[k]
    def mux(self, sel, w1, w0):
        if w1 == w0: return w0
        a = self.gate(sel, w1, AND)
        b = self.gate(w0, sel, ANDN)
        return self.gate(a, b, OR)
    def synth(self, tt, nvars):
        """tt: tuple of 2^nvars bits, index bit i = variable i. Returns wire."""
        key = (tt, nvars)
        if key in self.memo: return self.memo[key]
        if all(v == 0 for v in tt): w = 0
        elif all(v == 1 for v in tt): w = 1
        else:
            half = len(tt) // 2
            # variable nvars-1 is the top bit of the index
            f0, f1 = tt[:half], tt[half:]
            w = self.mux(self.inp(nvars - 1), self.synth(f1, nvars - 1), self.synth(f0, nvars - 1))
        self.memo[key] = w
        return w
    def evaluate(self, in_bits):
        w = [0, 1] + list(in_bits)
        for (u, v, tt) in self.gates:
            w.append(lut(tt, w[u], w[v]))
        return w

def random_machine(rng, S):
    prog = []
    for s in range(S):
        if rng.random() < 0.5:
            prog.append(("inc", int(rng.integers(0, 2)), int(rng.integers(0, S + 1))))
        else:
            prog.append(("dec", int(rng.integers(0, 2)), int(rng.integers(0, S + 1)), int(rng.integers(0, S + 1))))
    return prog                      # state S = HALT

def ref_run(prog, c, T):
    S = len(prog); s = 0; c = list(c); trace = [(s, c[0], c[1])]
    for _ in range(T):
        if s == S: break
        ins = prog[s]
        if ins[0] == "inc":
            c[ins[1]] += 1; s = ins[2]
        else:
            if c[ins[1]] != 0: c[ins[1]] -= 1; s = ins[2]
            else: s = ins[3]
        trace.append((s, c[0], c[1]))
    return trace

def compile_control(prog):
    S = len(prog); nb = max(1, math.ceil(math.log2(S + 1)))
    nv = nb + 2                              # state bits, z0, z1
    outs = {f"ns{i}": [0] * (1 << nv) for i in range(nb)}
    for n in ("inc0", "dec0", "inc1", "dec1"): outs[n] = [0] * (1 << nv)
    for idx in range(1 << nv):
        s = idx & ((1 << nb) - 1); z = [(idx >> nb) & 1, (idx >> (nb + 1)) & 1]
        nxt = s
        if s < S:
            ins = prog[s]
            if ins[0] == "inc":
                outs[f"inc{ins[1]}"][idx] = 1; nxt = ins[2]
            else:
                if not z[ins[1]]: outs[f"dec{ins[1]}"][idx] = 1; nxt = ins[2]
                else: nxt = ins[3]
        for i in range(nb): outs[f"ns{i}"][idx] = (nxt >> i) & 1
    B = Builder(nv)
    wires = {k: B.synth(tuple(v), nv) for k, v in outs.items()}
    return B, wires, nb

def counter_zero(bits):                       # OR-tree of LUT gates -> zero flag
    x = 0
    for b in bits: x = lut(OR, x, b)
    return 1 - x if False else lut(NOR, x, x)   # NOT(x) as NOR(x,x)

def counter_inc(bits):
    carry = 1; out = []
    for b in bits:
        out.append(lut(XOR, b, carry)); carry = lut(AND, b, carry)
    if carry: raise OverflowError
    return out

def counter_dec(bits):
    borrow = 1; out = []
    for b in bits:
        out.append(lut(XOR, b, borrow)); borrow = lut(ANDN, borrow, b)   # borrow & ~b
    if borrow: raise OverflowError
    return out

def bits_of(n, W): return [(n >> i) & 1 for i in range(W)]
def int_of(bits): return sum(b << i for i, b in enumerate(bits))

def bfn_run(prog, c, T, W=16):
    S = len(prog); B, wires, nb = compile_control(prog)
    st = bits_of(0, nb); cnt = [bits_of(c[0], W), bits_of(c[1], W)]
    trace = [(0, c[0], c[1])]
    for _ in range(T):
        s = int_of(st)
        if s == S: break
        z0, z1 = counter_zero(cnt[0]), counter_zero(cnt[1])
        w = B.evaluate(st + [z0, z1])
        for r in (0, 1):
            if w[wires[f"inc{r}"]]: cnt[r] = counter_inc(cnt[r])
            if w[wires[f"dec{r}"]]: cnt[r] = counter_dec(cnt[r])
        st = [w[wires[f"ns{i}"]] for i in range(nb)]
        trace.append((int_of(st), int_of(cnt[0]), int_of(cnt[1])))
    return trace, len(B.gates)

if __name__ == "__main__":
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 300
    rng = np.random.default_rng(0)
    ok = bad = trap = 0; gates = []; halted = 0; steps = 0
    for k in range(n):
        S = int(rng.integers(3, 11)); prog = random_machine(rng, S)
        c = [int(rng.integers(0, 6)), int(rng.integers(0, 6))]
        ref = ref_run(prog, c, 500)
        try:
            got, ng = bfn_run(prog, c, 500)
        except OverflowError:
            trap += 1; continue
        gates.append(ng); steps += len(ref)
        if got == ref: ok += 1
        else: bad += 1; print("MISMATCH", prog, c)
        halted += (ref[-1][0] == S)
    rec = dict(machines=n, agree=ok, mismatch=bad, overflow_trap=trap, halted=halted, total_steps=steps,
               mean_gates=float(np.mean(gates)), max_gates=int(np.max(gates)), W=16)
    print(json.dumps(rec)); open("../results/bfn_E0.jsonl", "a").write(json.dumps(rec) + "\n")
