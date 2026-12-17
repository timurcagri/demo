package econ.plan;

import econ.model.Res;

import java.util.Arrays;

/**
 * Economy state at a decision point: the instant the builder is free. Resource income depends only on
 * the built structure ({@code n}, {@code p}), so between decisions the stock moves linearly (clipped at
 * the core capacity) and every quantity the planner needs has a closed form.
 */
public final class State {
    public double t;
    public final double[] stock;
    /** slots built per site. */
    public final byte[] n;
    /** pneumatic drills per site (the richest p of the n built). */
    public final byte[] p;
    /** 1 when the site's belts are titanium conveyors. */
    public final byte[] belt;
    /** production modules built per plant spec. */
    public final byte[] plant;
    /** core tier: 0 shard, 1 foundation. */
    public byte core;
    /** scratch for rate computations; never part of the state's identity. */
    final double[] scratch = new double[Res.N];
    final double[] probe = new double[Res.N];
    /** cached income per resource, items/second. */
    public final double[] rate = new double[Res.N];

    // plan reconstruction
    public State parent;
    public Action action;
    public double startedAt;
    public double score;

    public State(int sites, int specs) {
        stock = new double[Res.N];
        n = new byte[sites];
        p = new byte[sites];
        belt = new byte[sites];
        plant = new byte[specs];
    }

    public State(State o) {
        t = o.t;
        stock = o.stock.clone();
        n = o.n.clone();
        p = o.p.clone();
        belt = o.belt.clone();
        plant = o.plant.clone();
        core = o.core;
        System.arraycopy(o.rate, 0, rate, 0, Res.N);
    }

    public void advanceTo(double t2, double cap) {
        double dt = t2 - t;
        if (dt <= 0) return;
        for (int r = 0; r < Res.N; r++) stock[r] = Math.min(cap, stock[r] + rate[r] * dt);
        t = t2;
    }

    /** Overwrites this state with {@code o} (no allocation); used by rollouts. */
    public void copyFrom(State o) {
        t = o.t;
        System.arraycopy(o.stock, 0, stock, 0, Res.N);
        System.arraycopy(o.n, 0, n, 0, n.length);
        System.arraycopy(o.p, 0, p, 0, p.length);
        System.arraycopy(o.belt, 0, belt, 0, belt.length);
        System.arraycopy(o.plant, 0, plant, 0, plant.length);
        core = o.core;
        System.arraycopy(o.rate, 0, rate, 0, Res.N);
        parent = null;
        action = null;
    }

    /** Structure key for dominance checks. */
    public Key key() { return new Key(n.clone(), p.clone(), belt.clone(), plant.clone(), core); }

    public record Key(byte[] n, byte[] p, byte[] belt, byte[] plant, byte core) {
        @Override public boolean equals(Object o) {
            return o instanceof Key k && core == k.core && Arrays.equals(n, k.n) && Arrays.equals(p, k.p)
                    && Arrays.equals(belt, k.belt) && Arrays.equals(plant, k.plant);
        }
        @Override public int hashCode() {
            return 31 * (31 * (31 * (31 * Arrays.hashCode(n) + Arrays.hashCode(p)) + Arrays.hashCode(belt)) + Arrays.hashCode(plant)) + core;
        }
    }

    /** True if this state can do everything {@code o} can: same structure, not later, at least as much stock. */
    public boolean dominates(State o, double cap) {
        if (t > o.t + 1e-9) return false;
        double dt = o.t - t;
        for (int r = 0; r < Res.N; r++) {
            double mine = Math.min(cap, stock[r] + rate[r] * dt);
            if (mine + 1e-9 < o.stock[r]) return false;
        }
        return true;
    }
}
