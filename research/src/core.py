"""Core: Moore machines (DFA with class outputs), tasks, data, evaluation. Binary alphabet unless stated."""
import math
import numpy as np

A = 2  # alphabet size


class Machine:
    """Moore machine. delta: (K, A) int, out: (K,) int class, start state 0."""

    def __init__(self, delta, out):
        self.delta = np.asarray(delta, dtype=np.int64)
        self.out = np.asarray(out, dtype=np.int64)
        self.K = len(self.out)

    def run_batch(self, X):
        """X: (N, L) int array, all same length. Returns class per row."""
        s = np.zeros(len(X), dtype=np.int64)
        for t in range(X.shape[1]):
            s = self.delta[s, X[:, t]]
        return self.out[s]

    def run_seqs(self, seqs):
        res = np.empty(len(seqs), dtype=np.int64)
        for i, q in enumerate(seqs):
            s = 0
            for a in q:
                s = self.delta[s, a]
            res[i] = self.out[s]
        return res

    def reachable(self):
        seen, stack = {0}, [0]
        while stack:
            s = stack.pop()
            for a in range(self.delta.shape[1]):
                t = int(self.delta[s, a])
                if t not in seen:
                    seen.add(t)
                    stack.append(t)
        return sorted(seen)

    def minimize(self):
        R = self.reachable()
        idx = {s: i for i, s in enumerate(R)}
        part = {s: int(self.out[s]) for s in R}
        while True:
            sig = {s: (part[s], tuple(part[int(self.delta[s, a])] for a in range(self.delta.shape[1]))) for s in R}
            names = {}
            new = {}
            for s in R:
                new[s] = names.setdefault(sig[s], len(names))
            if len(set(new.values())) == len(set(part.values())):
                break
            part = new
        # build quotient
        rep = {}
        for s in R:
            rep.setdefault(part[s], s)
        order = sorted(set(part.values()), key=lambda c: (c != part[0], c))
        cid = {c: i for i, c in enumerate(order)}
        delta = np.zeros((len(order), self.delta.shape[1]), dtype=np.int64)
        out = np.zeros(len(order), dtype=np.int64)
        for c in order:
            r = rep[c]
            out[cid[c]] = self.out[r]
            for a in range(self.delta.shape[1]):
                delta[cid[c], a] = cid[part[int(self.delta[r, a])]]
        return Machine(delta, out)

    def n_min_states(self):
        return self.minimize().K

    def bits(self, n_classes=2):
        K = self.K
        lb = max(1, math.ceil(math.log2(max(K, 2))))
        return K * self.delta.shape[1] * lb + K * max(1, math.ceil(math.log2(n_classes)))


def equivalent(m1, m2):
    """Exact language(class-function) equivalence via product BFS."""
    seen = {(0, 0)}
    stack = [(0, 0)]
    while stack:
        a, b = stack.pop()
        if m1.out[a] != m2.out[b]:
            return False
        for x in range(m1.delta.shape[1]):
            n = (int(m1.delta[a, x]), int(m2.delta[b, x]))
            if n not in seen:
                seen.add(n)
                stack.append(n)
    return True


# ---------------- tasks ----------------

def parity():
    return Machine([[0, 1], [1, 0]], [0, 1])


def modk(k):
    return Machine([[s, (s + 1) % k] for s in range(k)], list(range(k)))


def window3():
    """state = last 3 bits (b2 b1 b0), label = oldest bit. 8 states, start 000."""
    delta = np.zeros((8, 2), dtype=np.int64)
    out = np.zeros(8, dtype=np.int64)
    for s in range(8):
        out[s] = (s >> 2) & 1
        for a in range(2):
            delta[s, a] = ((s << 1) & 7) | a
    return Machine(delta, out)


def random_machine(K, rng, n_classes=2, min_states=True, tries=500):
    """Random Moore machine with exactly K minimal states (rejection sampling)."""
    for _ in range(tries):
        delta = rng.integers(0, K, size=(K, A))
        out = rng.integers(0, n_classes, size=K)
        m = Machine(delta, out)
        if m.n_min_states() == K:
            return m
    raise RuntimeError(f"could not draw random machine with {K} min states")


# ---------------- data ----------------

def sample_strings(L, n, rng, min_len=1):
    """n distinct random binary strings, lengths uniform in [min_len, L] (capped at available).
    The empty string is ALWAYS included (counted in n): without its label the start state's output is
    unconstrained and exact-equivalence checks give false negatives (found & fixed during setup, see REPORT)."""
    total = 1 + sum(2 ** l for l in range(min_len, L + 1))
    n = min(n, total)
    seen, out = {()}, [()]
    while len(out) < n:
        l = int(rng.integers(min_len, L + 1))
        q = tuple(int(b) for b in rng.integers(0, 2, size=l))
        if q not in seen:
            seen.add(q)
            out.append(q)
    return out


def fixed_len_batch(l, n, rng):
    return rng.integers(0, 2, size=(n, l))


def ood_eval(predict_fn, label_fn, lengths, rng, n=1000):
    """predict_fn(X)->classes, label_fn(X)->classes for (n,l) arrays. Returns {length: acc}."""
    res = {}
    for l in lengths:
        X = label_fn.sample(l, n, rng) if hasattr(label_fn, "sample") else fixed_len_batch(l, n, rng)
        y = label_fn(X)
        res[l] = float((predict_fn(X) == y).mean())
    return res


class MachineTask:
    """Task whose ground truth is a Machine over uniform random binary strings."""

    def __init__(self, m, name):
        self.m, self.name = m, name
        self.n_classes = int(m.out.max()) + 1
        self.min_states = m.n_min_states()

    def __call__(self, X):
        return self.m.run_batch(X)

    def label_seqs(self, seqs):
        return self.m.run_seqs(seqs)

    def sample(self, l, n, rng):
        return fixed_len_batch(l, n, rng)


# ---------------- Dyck-1 and a^n b^n (non-regular) ----------------
# symbols: 0 = '(' , 1 = ')'

def dyck_label(X):
    h = np.zeros(len(X), dtype=np.int64)
    ok = np.ones(len(X), dtype=bool)
    for t in range(X.shape[1]):
        h += np.where(X[:, t] == 0, 1, -1)
        ok &= h >= 0
    return (ok & (h == 0)).astype(np.int64)


def _random_dyck(l, rng):
    """random balanced string of even length l (uniform-ish random walk bridge conditioned to stay >=0)."""
    n = l // 2
    seq, h, opens = [], 0, n
    closes = n
    for i in range(l):
        rem = l - i
        if h == rem:
            a = 1
        elif opens == 0:
            a = 1
        elif h == 0:
            a = 0
        else:
            a = 0 if rng.random() < 0.5 else 1
        seq.append(a)
        if a == 0:
            h += 1
            opens -= 1
        else:
            h -= 1
            closes -= 1
    return seq


class DyckTask:
    name = "dyck1"
    n_classes = 2
    min_states = None

    def __call__(self, X):
        return dyck_label(X)

    def sample(self, l, n, rng):
        """balanced classes of even length l: positives; negatives = hard (rotations / single flips)."""
        if l % 2:
            l += 1
        rows = []
        while len(rows) < n:
            pos = _random_dyck(l, rng)
            if len(rows) % 2 == 0:
                rows.append(pos)
            else:
                kind = rng.integers(0, 3)
                q = list(pos)
                if kind == 0:  # single flip -> unbalanced total
                    i = int(rng.integers(0, l)); q[i] ^= 1
                elif kind == 1:  # rotation (balanced total, may dip below 0)
                    k = int(rng.integers(1, l)); q = q[k:] + q[:k]
                else:  # swap two positions
                    i, j = rng.integers(0, l, size=2); q[i], q[j] = q[j], q[i]
                rows.append(q)
        X = np.array(rows[:n], dtype=np.int64)
        return X


def sample_dyck_train(L, n, rng):
    """training strings of all lengths 1..L (odd lengths are negatives), as list of tuples."""
    t = DyckTask()
    seen, out = set(), []
    tries = 0
    while len(out) < n and tries < 50 * n:
        tries += 1
        l = int(rng.integers(1, L + 1))
        if l % 2:
            q = tuple(int(b) for b in rng.integers(0, 2, size=l))
        else:
            q = tuple(int(b) for b in t.sample(l, 2, rng)[int(rng.integers(0, 2))])
        if q not in seen:
            seen.add(q)
            out.append(q)
    return out


class AnBnTask:
    """a^n b^n over {0,1}: 0^n 1^n (n>=1). Balanced classes at even length via hard negatives."""
    name = "anbn"
    n_classes = 2
    min_states = None

    def __call__(self, X):
        L = X.shape[1]
        if L % 2:
            return np.zeros(len(X), dtype=np.int64)
        tgt = np.array([0] * (L // 2) + [1] * (L // 2))
        return (X == tgt).all(1).astype(np.int64)

    def sample(self, l, n, rng):
        if l % 2:
            l += 1
        rows = []
        tgt = [0] * (l // 2) + [1] * (l // 2)
        while len(rows) < n:
            if len(rows) % 2 == 0:
                rows.append(list(tgt))
            else:
                q = list(tgt)
                kind = rng.integers(0, 3 if l >= 4 else 2)   # l=2 has no wrong split (i must be in [1,l-1] and != l//2)
                if kind == 0:
                    i = int(rng.integers(0, l)); q[i] ^= 1
                elif kind == 1:
                    i, j = rng.integers(0, l, size=2); q[i], q[j] = q[j], q[i]
                else:  # near-miss of the right SHAPE 0^i 1^(l-i) with the wrong split (a DFA checking "0*1*" is fooled)
                    i = int(rng.integers(1, l))
                    while i == l // 2:
                        i = int(rng.integers(1, l))
                    q = [0] * i + [1] * (l - i)
                rows.append(q)
        return np.array(rows[:n], dtype=np.int64)


def sample_generic_train(task, L, n, rng):
    """training strings (tuples) all lengths 1..L; for non-uniform tasks use task.sample."""
    seen, out, tries = set(), [], 0
    while len(out) < n and tries < 100 * n:
        tries += 1
        l = int(rng.integers(1, L + 1))
        if rng.random() < 0.5 and hasattr(task, "sample") and not isinstance(task, MachineTask):
            q = tuple(int(b) for b in task.sample(l, 2, rng)[int(rng.integers(0, 2))])
            if len(q) != l:  # sample() rounded up odd length; keep as is (label computed on its real length)
                pass
        else:
            q = tuple(int(b) for b in rng.integers(0, 2, size=l))
        if q not in seen:
            seen.add(q)
            out.append(q)
    return out


def label_seqs(task, seqs):
    """label list-of-tuples (mixed lengths) with task ground truth."""
    if isinstance(task, MachineTask):
        return task.label_seqs(seqs)
    by_len = {}
    for i, q in enumerate(seqs):
        by_len.setdefault(len(q), []).append(i)
    y = np.zeros(len(seqs), dtype=np.int64)
    for l, ids in by_len.items():
        X = np.array([seqs[i] for i in ids], dtype=np.int64).reshape(len(ids), l)
        y[ids] = task(X)
    return y
