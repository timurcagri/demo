"""Clocked binary function network (BFN) = Mealy circuit over bit streams, bit-packed for speed.
Wires: [inputs (n_in), registers (m, init 0), gates (g)]. Gate = (u, v, tt): u<v wire indices, tt = 4-bit truth table, bit index 2*x+y.
Register i takes next value from wire ns[i]; output = wire osel (combinational, may depend on current inputs and registers).
Bit-packing: S test sequences are packed 64 per uint64 word; a behaviour is an array [T, Wd]."""
import math
import numpy as np
import numba as nb


@nb.njit(cache=True)
def run_mealy(n_in, m, gu, gv, gt, ns, osel, X, want_all):
    T = X.shape[1]; Wd = X.shape[2]
    g = gu.shape[0]
    W = n_in + m + g
    regs = np.zeros((max(m, 1), Wd), np.uint64)
    wires = np.zeros((W, Wd), np.uint64)
    outs = np.zeros((W if want_all else 1, T, Wd), np.uint64)
    for t in range(T):
        for i in range(n_in):
            wires[i, :] = X[i, t, :]
        for i in range(m):
            wires[n_in + i, :] = regs[i, :]
        for j in range(g):
            x = wires[gu[j]]
            y = wires[gv[j]]
            tt = gt[j]
            res = np.zeros(Wd, np.uint64)
            if tt & 1:
                res |= (~x) & (~y)
            if tt & 2:
                res |= (~x) & y
            if tt & 4:
                res |= x & (~y)
            if tt & 8:
                res |= x & y
            wires[n_in + m + j, :] = res
        for i in range(m):
            regs[i, :] = wires[ns[i]]
        if want_all:
            for w in range(W):
                outs[w, t, :] = wires[w]
        else:
            outs[0, t, :] = wires[osel]
    return outs


@nb.njit(cache=True)
def hash_u64(a):
    h = np.uint64(1469598103934665603)
    p = np.uint64(1099511628211)
    for v in a.ravel():
        h = (h ^ v) * p
    return h


def pack(bits):
    """bits [S, ...] (S multiple of 64 after padding) -> uint64 [..., Wd]. bits: array [S, T] -> [T, Wd]."""
    S = bits.shape[0]
    pad = (-S) % 64
    if pad:
        bits = np.concatenate([bits, np.zeros((pad,) + bits.shape[1:], dtype=bits.dtype)], axis=0)
    b = np.ascontiguousarray(np.moveaxis(bits.astype(np.uint8), 0, -1))   # [..., S]
    pk = np.packbits(b, axis=-1, bitorder='little')                        # [..., S/8]
    return np.ascontiguousarray(pk).view(np.uint64)                        # [..., S/64]


def unpack(words, S):
    """words [T, Wd] -> bits [S, T]."""
    b = np.unpackbits(np.ascontiguousarray(words).view(np.uint8), axis=-1, bitorder='little')  # [T, Wd*64]
    return b[:, :S].T.copy()


class Mealy:
    def __init__(self, n_in, m, gates, ns, osel):
        self.n_in, self.m, self.gates, self.ns, self.osel = n_in, m, list(gates), list(ns), osel
        self.g = len(gates)
        self.gu = np.array([x[0] for x in gates], dtype=np.int64)
        self.gv = np.array([x[1] for x in gates], dtype=np.int64)
        self.gt = np.array([x[2] for x in gates], dtype=np.int64)
        self.nsa = np.array(self.ns if self.ns else [0], dtype=np.int64)

    def run(self, X, want_all=False):
        """X: uint64 [n_in, T, Wd]. Returns [T, Wd] (or [W, T, Wd] if want_all)."""
        o = run_mealy(self.n_in, self.m, self.gu, self.gv, self.gt, self.nsa, self.osel, X, want_all)
        return o if want_all else o[0]

    def bits(self):
        W0 = self.n_in + self.m
        b = 0
        for j in range(self.g):
            b += 2 * math.ceil(math.log2(W0 + j)) + 4
        b += (self.m + 1) * math.ceil(math.log2(W0 + self.g))
        return b

    def __repr__(self):
        return f"Mealy(n_in={self.n_in}, m={self.m}, g={self.g}, gates={self.gates}, ns={self.ns}, out={self.osel})"


def simulate_bits(mod, Xbits):
    """Xbits [S, T, n_in] ints -> out bits [S, T] using module (anything with .n_in and .run on packed X)."""
    S, T, n_in = Xbits.shape
    X = np.stack([pack(Xbits[:, :, i]) for i in range(n_in)], axis=0)
    out = mod.run(X)
    return unpack(out, S)
