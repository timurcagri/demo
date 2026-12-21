"""Ground-truth bit-serial (LSB-first, causal) stream functions. Spec takes bits [S, T, n_in] -> bits [S, T]."""
import numpy as np

def to_int(bits):            # bits [S, T] (T <= 63) -> uint64
    T = bits.shape[1]
    w = (np.uint64(1) << np.arange(T, dtype=np.uint64))
    return (bits.astype(np.uint64) * w).sum(axis=1).astype(np.uint64)

def to_bits(v, T):
    return ((v[:, None] >> np.arange(T, dtype=np.uint64)[None, :]) & np.uint64(1)).astype(np.uint8)

def lift(f, n_in):
    def spec(X):
        T = X.shape[1]
        ins = [to_int(X[:, :, i]) for i in range(n_in)]
        return to_bits(f(*ins), T)
    spec.n_in = n_in
    return spec

U = np.uint64
SPECS = {}
def reg(name, n_in, f): SPECS[name] = lift(f, n_in)

reg("ID",    1, lambda a: a)
reg("DELAY", 1, lambda a: a << U(1))
reg("ADD",   2, lambda a, b: a + b)
reg("SUB",   2, lambda a, b: a - b)
reg("NEG",   1, lambda a: (~a) + U(1))
reg("T3",    1, lambda a: a * U(3))
reg("T5",    1, lambda a: a * U(5))
reg("T6",    1, lambda a: a * U(6))
reg("T7",    1, lambda a: a * U(7))
reg("T9",    1, lambda a: a * U(9))
reg("T10",   1, lambda a: a * U(10))
reg("T11",   1, lambda a: a * U(11))
reg("T13",   1, lambda a: a * U(13))
reg("T15",   1, lambda a: a * U(15))
reg("ADD3",  3, lambda a, b, c: a + b + c)
reg("LIN21", 2, lambda a, b: a * U(2) + b)
reg("LIN32", 2, lambda a, b: a * U(3) + b * U(2))
reg("T3mB",  2, lambda a, b: a * U(3) - b)
reg("ADD4",  4, lambda a, b, c, d: a + b + c + d)
reg("DOT35", 2, lambda a, b: a * U(3) + b * U(5))
# internal-signal tasks (exist as an internal register of ADD / SUB)
reg("CARRY",  2, lambda a, b: (a + b) ^ a ^ b)
reg("BORROW", 2, lambda a, b: (a - b) ^ a ^ b)

def spec_muxas(X):
    T = X.shape[1]
    a, b, s = (to_int(X[:, :, i]) for i in range(3))
    add, sub = to_bits(a + b, T), to_bits(a - b, T)
    return np.where(X[:, :, 2] == 1, add, sub).astype(np.uint8)
spec_muxas.n_in = 3
SPECS["MUXAS"] = spec_muxas   # inputs (a, b, s): s ? a+b : a-b  (tickwise)

def random_streams(n_in, S, T, rng):
    return rng.integers(0, 2, size=(S, T, n_in)).astype(np.uint8)

def exhaustive_streams(n_in, T):
    n = 1 << (n_in * T)
    idx = np.arange(n, dtype=np.uint64)
    bits = ((idx[:, None] >> np.arange(n_in * T, dtype=np.uint64)[None, :]) & np.uint64(1)).astype(np.uint8)
    return bits.reshape(n, T, n_in)

# ---- single-stream sequential specs (n_in = 1), used by the bitstring-enumeration experiment ----
def _cum(f):
    def spec(X):
        a = X[:, :, 0].astype(np.int64)
        return f(a).astype(np.uint8)
    spec.n_in = 1
    return spec
def _prev(a): 
    p = np.zeros_like(a); p[:, 1:] = a[:, :-1]; return p
def _tt(T): return np.arange(T)[None, :]
SEQ = {
    "RUNPAR":  _cum(lambda a: np.cumsum(a, 1) % 2),
    "SEEN1":   _cum(lambda a: (np.cumsum(a, 1) > 0)),
    "ALLONE":  _cum(lambda a: (np.cumsum(1 - a, 1) == 0)),
    "DIFF":    _cum(lambda a: a ^ _prev(a)),
    "MOD3Z":   _cum(lambda a: (np.cumsum(a, 1) % 3) == 0),
    "MOD4HI":  _cum(lambda a: (np.cumsum(a, 1) % 4) >= 2),
    "CLK3":    _cum(lambda a: (_tt(a.shape[1]) % 3 == 0) & np.ones_like(a, bool)),
    "CLK2XOR": _cum(lambda a: a ^ (_tt(a.shape[1]) % 2)),
    "NEG1":    _cum(lambda a: a ^ (np.cumsum(a, 1) - a > 0)),
}
for _k, _v in SEQ.items():
    SPECS[_k] = _v


# ---- Part III (A21): k-tap window parity, y_t = x_t ^ x_{t-1} ^ ... ^ x_{t-k+1}; partial XOR of a proper subset of taps agrees with it exactly 50% ----
def _shift_k(a, i):
    p = np.zeros_like(a)
    if i < a.shape[1]: p[:, i:] = a[:, :a.shape[1] - i]
    return p
def _par_k(k):
    return _cum(lambda a: sum(_shift_k(a, i) for i in range(k)) % 2)
for _k in range(2, 10):
    SPECS[f"PAR{_k}"] = _par_k(_k)
