package econ.plan;

import econ.model.Catalog;
import econ.model.Catalog.Calibration;
import econ.model.Catalog.DrillType;
import econ.model.Res;

/**
 * Event-driven fluid model of the drill economy.
 *
 * <p>Why this is exact rather than a tick simulation: with inline crafters (no stock-dependent
 * consumers) income is a pure function of the built structure, so between two builds every stock moves
 * linearly (clipped at the core capacity). The time at which a purchase becomes affordable is therefore
 * a closed-form maximum over resources, and a whole 20-minute plan costs a few hundred arithmetic
 * operations instead of 72,000 ticks.
 */
public final class Model {
    public final Site[] sites;
    /** value of one unit of each resource, used by the objective. */
    public final double[] weights;
    public final double cap;
    /** builder unit build speed (alpha 0.5, beta 0.75, gamma 1.0) times the number of builders. */
    public final double builderSpeed;
    public final Calibration cal;

    /**
     * Sites the executor gave up on (a build never completed: tile taken, unreachable...). Written by the
     * game thread, read by the planner thread; a stale read only delays the effect by one decision.
     */
    public final boolean[] blocked;

    /**
     * Like {@link #weights} but zero for resources no build action ever consumes (scrap, sand, titanium in
     * this catalogue). Growth-phase heuristics use it so they cannot sink the starting copper into a
     * resource that can never be spent again.
     */
    public final double[] growthWeights;

    public Model(Site[] sites, double[] weights, double cap, double builderSpeed, Calibration cal) {
        this.sites = sites;
        this.weights = weights.clone();
        this.cap = cap;
        this.builderSpeed = builderSpeed;
        this.cal = cal;
        this.blocked = new boolean[sites.length];
        boolean[] spendable = new boolean[Res.N];
        for (int r = 0; r < Res.N; r++) {
            if (Catalog.MECHANICAL.cost()[r] > 0 || Catalog.PNEUMATIC.cost()[r] > 0) spendable[r] = true;
            for (Site site : sites) for (int[] e : site.extra) if (e[r] > 0) spendable[r] = true;
        }
        growthWeights = new double[Res.N];
        for (int r = 0; r < Res.N; r++) growthWeights[r] = spendable[r] ? weights[r] : 0;
    }

    /** Income value counting only spendable resources. */
    public double growthIncome(State s) {
        double v = 0;
        for (int r = 0; r < Res.N; r++) v += growthWeights[r] * s.rate[r];
        return v;
    }

    /**
     * Default item values: the drill-seconds a pneumatic drill needs to mine the raw input, normalised so
     * copper = 1. Crafted goods are worth their inputs. This makes "maximise value" mean "maximise mined
     * tonnage", which is the neutral economy objective; callers can override to chase a specific item.
     */
    public static double[] effortWeights() {
        double[] w = new double[Res.N];
        double ref = 400 + 50 * Res.COPPER.hardness;
        for (Res r : Res.values()) w[r.ordinal()] = (400 + 50.0 * r.hardness) / ref;
        w[Res.GRAPHITE.ordinal()] = 2 * w[Res.COAL.ordinal()];
        w[Res.SILICON.ordinal()] = w[Res.COAL.ordinal()] + 2 * w[Res.SAND.ordinal()];
        w[Res.METAGLASS.ordinal()] = w[Res.LEAD.ordinal()] + w[Res.SAND.ordinal()];
        return w;
    }

    public State initial(double[] stock, int[] built, int[] pneu, double t) {
        State s = new State(sites.length);
        s.t = t;
        System.arraycopy(stock, 0, s.stock, 0, Res.N);
        for (int i = 0; i < sites.length; i++) {
            s.n[i] = (byte) (built == null ? 0 : built[i]);
            s.p[i] = (byte) (pneu == null ? 0 : pneu[i]);
        }
        refreshRates(s);
        return s;
    }

    public void refreshRates(State s) {
        java.util.Arrays.fill(s.rate, 0);
        for (int i = 0; i < sites.length; i++) {
            Site site = sites[i];
            s.rate[site.delivers().ordinal()] += site.output(s.n[i], s.p[i]);
        }
    }

    public double incomeValue(State s) {
        double v = 0;
        for (int r = 0; r < Res.N; r++) v += weights[r] * s.rate[r];
        return v;
    }

    /**
     * Value of the state if the player stops investing now: stockpile at the horizon plus {@code tail}
     * seconds of the income still flowing. The tail term stops the planner from ignoring infrastructure
     * that only pays off just past the horizon (the myopic-horizon trap).
     */
    public double idleValue(State s, double horizon, double tail) {
        double dt = Math.max(0, horizon - s.t);
        double v = 0;
        for (int r = 0; r < Res.N; r++) {
            double end = Math.min(cap, s.stock[r] + s.rate[r] * dt);
            v += weights[r] * (end + tail * s.rate[r]);
        }
        return v;
    }

    public boolean legal(State s, Action a) {
        if (blocked[a.site()]) return false;
        Site site = sites[a.site()];
        return switch (a.kind()) {
            case DRILL -> s.n[a.site()] < site.slots();
            case UPGRADE -> site.mechOk && s.p[a.site()] < s.n[a.site()];
        };
    }

    /** Fills {@code out} with the cost of {@code a}; returns the build duration in seconds. */
    public double cost(State s, Action a, int[] out) {
        java.util.Arrays.fill(out, 0);
        Site site = sites[a.site()];
        DrillType mech = Catalog.MECHANICAL, pneu = Catalog.PNEUMATIC;
        if (a.kind() == Action.Kind.DRILL) {
            int k = s.n[a.site()];
            DrillType d = site.mechOk ? mech : pneu;
            for (int r = 0; r < Res.N; r++) out[r] = d.cost()[r] + site.extra[k][r];
        } else {
            for (int r = 0; r < Res.N; r++)
                out[r] = (int) Math.max(0, pneu.cost()[r] - Math.floor(cal.refund() * mech.cost()[r]));
        }
        double ticks = Catalog.buildTicks(out, 1.0);
        double flight = Math.max(0, site.dist - cal.buildRange()) / cal.travelTilesPerSec();
        double secs = ticks / (60.0 * builderSpeed) * cal.buildSeconds() + flight;
        return Math.max(secs, Catalog.TICK);
    }

    /**
     * Earliest time {@code a} can start from {@code s} given its cost vector (already filled in), or
     * +infinity if it can never be afforded. The builder waits only for resources; waiting longer never
     * helps because income is monotone in builds.
     */
    public double earliestStart(State s, int[] cost) {
        double start = s.t;
        for (int r = 0; r < Res.N; r++) {
            int need = cost[r];
            if (need == 0 || s.stock[r] >= need) continue;
            if (need > cap || s.rate[r] <= 1e-12) return Double.POSITIVE_INFINITY;
            start = Math.max(start, s.t + (need - s.stock[r]) / s.rate[r]);
        }
        return start;
    }

    /** Applies {@code a} to {@code s} in place: wait until {@code start}, pay, build until {@code finish}. */
    public void commit(State s, Action a, double start, double finish, int[] cost) {
        s.advanceTo(start, cap);
        for (int r = 0; r < Res.N; r++) s.stock[r] -= cost[r];
        s.advanceTo(finish, cap);
        Site site = sites[a.site()];
        if (a.kind() == Action.Kind.DRILL) {
            int n = s.n[a.site()], p = s.p[a.site()];
            double before = site.output(n, p);
            s.n[a.site()]++;
            if (!site.mechOk) s.p[a.site()]++;
            // the new slot's items reach the core only after its delivery latency: income is booked from the
            // finish time, so take back what it will not have produced yet (stock may go below zero; that is
            // the debt the model will repay, and it is exact once the latency has elapsed)
            double gain = site.output(s.n[a.site()], s.p[a.site()]) - before;
            s.stock[site.delivers().ordinal()] -= gain * site.latency[n];
        } else {
            s.p[a.site()]++;
        }
        refreshRates(s);
    }

    /** Seconds before {@code a} starts to deliver after it is built (upgrades act at once: the belt already flows). */
    public double latencyOf(State s, Action a) {
        return a.kind() == Action.Kind.DRILL ? sites[a.site()].latency[s.n[a.site()]] : 0;
    }

    /** Income value gained by performing {@code a}, O(1), under the given per-resource weights. */
    public double deltaIncome(State s, Action a, double[] w) {
        Site site = sites[a.site()];
        int n = s.n[a.site()], p = s.p[a.site()];
        int n2 = n, p2 = p;
        if (a.kind() == Action.Kind.DRILL) { n2++; if (!site.mechOk) p2++; } else p2++;
        return w[site.delivers().ordinal()] * (site.output(n2, p2) - site.output(n, p));
    }

    /** Child state after {@code a} at its earliest start, or null if it cannot finish before {@code horizon}. */
    public State step(State s, Action a, double horizon, int[] scratch) {
        double dur = cost(s, a, scratch);
        double start = earliestStart(s, scratch);
        if (start + dur >= horizon) return null;
        State c = new State(s);
        commit(c, a, start, start + dur, scratch);
        c.parent = s;
        c.action = a;
        c.startedAt = start;
        return c;
    }
}
