package econ.plan;

import econ.model.Catalog;
import econ.model.Catalog.Calibration;
import econ.model.Catalog.DrillType;
import econ.model.Catalog.Plant;
import econ.model.Res;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Event-driven fluid model of the Serpulo economy.
 *
 * <p>Why this is exact rather than a tick simulation: income is a pure function of the built structure
 * (drills, belt tier, production modules, core tier), so between two builds every stock moves linearly
 * (clipped at the core capacity). The time at which a purchase becomes affordable is therefore a closed-form
 * maximum over resources, and a whole hour-long plan costs a few hundred arithmetic operations instead of
 * 216,000 ticks. Production modules keep this property by converting <em>income flows</em> (a module takes at
 * most what arrives per second), never the stockpile; that is conservative against a real hub, which also
 * drains stock.
 *
 * <p>The action set is the whole economic tree below the Foundation core: drills and their pneumatic
 * upgrade, titanium belts, smelter / kiln modules, and the core upgrade itself.
 */
public final class Model {
    /**
     * A production module the instance may build. {@code sources} lists the sites whose whole output is
     * belted into the module (an "inline" module, no unloaders, so it can bootstrap silicon); empty means a
     * "hub" module that draws from the core's income through unloaders. {@code max} caps the module count.
     */
    public record PlantSpec(Plant type, int[] sources, int max) {
        public boolean inline() { return sources.length > 0; }
    }

    public final Site[] sites;
    public final PlantSpec[] plants;
    /** whether the Foundation upgrade is on the menu. */
    public final boolean coreUpgrade;
    /** every action the planner may take, in a fixed order. */
    public final Action[] actions;
    /** value of one unit of each resource, used by the objective. */
    public final double[] weights;
    /** shard capacity; use {@link #capOf} once the core can be upgraded. */
    public final double cap;
    /** builder unit build speed at the shard tier (alpha 0.5); the Foundation's beta is 1.5x. */
    public final double builderSpeed;
    public final Calibration cal;

    /**
     * Sites the executor gave up on (a build never completed: tile taken, unreachable...). Written by the
     * game thread, read by the planner thread; a stale read only delays the effect by one decision.
     */
    public final boolean[] blocked;
    /** Same for modules and the core upgrade (an action whose build never completed in the engine). */
    public final boolean[] blockedPlant;
    public volatile boolean blockedCore;
    /**
     * Items per second the core receives from structures this model does not know about (a map's pre-built
     * base, say). The executor estimates it online from stock changes the model cannot explain; zero by default.
     */
    public final double[] background = new double[Res.N];

    /**
     * Like {@link #weights} but zero for resources no build action ever consumes. Growth-phase heuristics
     * use it so they cannot sink the starting copper into a resource that can never be spent again.
     */
    public final double[] growthWeights;

    public Model(Site[] sites, double[] weights, double cap, double builderSpeed, Calibration cal) {
        this(sites, new PlantSpec[0], false, weights, cap, builderSpeed, cal);
    }

    public Model(Site[] sites, PlantSpec[] plants, boolean coreUpgrade, double[] weights, double cap, double builderSpeed, Calibration cal) {
        if (sites.length > 62) throw new IllegalArgumentException("at most 62 sites");
        this.sites = sites;
        this.plants = plants.clone();
        this.coreUpgrade = coreUpgrade;
        this.weights = weights.clone();
        this.cap = cap;
        this.builderSpeed = builderSpeed;
        this.cal = cal;
        this.blocked = new boolean[sites.length];
        this.blockedPlant = new boolean[plants.length];
        for (PlantSpec ps : plants)
            for (int src : ps.sources()) {
                if (sites[src].crafter != null) throw new IllegalArgumentException("inline plant sources must be raw lanes");
                if (ps.type().in()[sites[src].item.ordinal()] <= 0) throw new IllegalArgumentException("source feeds an item the plant does not use");
            }
        List<Action> acts = new ArrayList<>();
        for (int i = 0; i < sites.length; i++) {
            acts.add(Action.drill(i));
            acts.add(Action.upgrade(i));
            acts.add(Action.tibelt(i));
        }
        for (int j = 0; j < plants.length; j++) acts.add(Action.plant(j));
        if (coreUpgrade) acts.add(Action.coreUp());
        this.actions = acts.toArray(new Action[0]);

        boolean[] spendable = new boolean[Res.N];
        int[] buf = new int[Res.N];
        for (int r = 0; r < Res.N; r++) {
            if (Catalog.MECHANICAL.cost()[r] > 0 || Catalog.PNEUMATIC.cost()[r] > 0) spendable[r] = true;
            for (Site site : sites) for (int[] e : site.extra) if (e[r] > 0) spendable[r] = true;
            for (PlantSpec ps : plants) if (ps.type().cost()[r] > 0) spendable[r] = true;
            if (coreUpgrade && Catalog.CORE_TIERS[1].upgradeCost()[r] > 0) spendable[r] = true;
            if (Catalog.TITANIUM_CONVEYOR_COST[r] > 0 && sites.length > 0) spendable[r] = true;
        }
        growthWeights = new double[Res.N];
        for (int r = 0; r < Res.N; r++) growthWeights[r] = spendable[r] ? weights[r] : 0;
    }

    private Model(Model o, Action[] actions) {
        this.sites = o.sites; this.plants = o.plants; this.coreUpgrade = o.coreUpgrade; this.actions = actions;
        this.weights = o.weights; this.cap = o.cap; this.builderSpeed = o.builderSpeed; this.cal = o.cal;
        this.blocked = o.blocked; this.blockedPlant = o.blockedPlant; this.growthWeights = o.growthWeights;
        System.arraycopy(o.background, 0, this.background, 0, Res.N);
    }

    /** The same economy with only the actions {@code keep} accepts on the menu (e.g. to measure what the full game adds). */
    public Model withActions(java.util.function.Predicate<Action> keep) {
        return new Model(this, Arrays.stream(actions).filter(keep).toArray(Action[]::new));
    }

    /** Capacity per item at the state's core tier. */
    public double capOf(State s) { return Catalog.CORE_TIERS[s.core].capacity(); }

    /** Builder build speed at the state's core tier. */
    public double speedOf(State s) { return builderSpeed * Catalog.CORE_TIERS[s.core].builderSpeed() / Catalog.CORE_TIERS[0].builderSpeed(); }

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
        return initial(stock, built, pneu, null, null, 0, t);
    }

    /** Full-state constructor: slots, pneumatic drills, titanium belts, modules per spec, core tier. */
    public State initial(double[] stock, int[] built, int[] pneu, int[] belt, int[] plant, int core, double t) {
        State s = new State(sites.length, plants.length);
        s.t = t;
        System.arraycopy(stock, 0, s.stock, 0, Res.N);
        for (int i = 0; i < sites.length; i++) {
            s.n[i] = (byte) (built == null ? 0 : built[i]);
            s.p[i] = (byte) (pneu == null ? 0 : pneu[i]);
            s.belt[i] = (byte) (belt == null ? 0 : belt[i]);
        }
        for (int j = 0; j < plants.length; j++) s.plant[j] = (byte) (plant == null ? 0 : plant[j]);
        s.core = (byte) core;
        refreshRates(s);
        return s;
    }

    public void refreshRates(State s) { computeRates(s, s.rate); }

    /**
     * Net income per resource of the state's structure. Raw lanes deliver their output to the core, except
     * lanes belted into a built inline module, which consume them; inline modules run at the fraction their
     * scarcest input allows and surplus inputs back up (wasted). Hub modules then convert core income, in spec
     * order, again at the fraction their scarcest input allows.
     */
    public void computeRates(State s, double[] out) {
        System.arraycopy(background, 0, out, 0, Res.N);
        long diverted = 0;
        for (int j = 0; j < plants.length; j++)
            if (plants[j].inline() && s.plant[j] > 0) for (int src : plants[j].sources()) diverted |= 1L << src;
        for (int i = 0; i < sites.length; i++) {
            if ((diverted >> i & 1) != 0) continue;
            Site site = sites[i];
            out[site.delivers().ordinal()] += site.output(s.n[i], s.p[i], s.belt[i]);
        }
        for (int j = 0; j < plants.length; j++) {
            PlantSpec ps = plants[j];
            if (!ps.inline() || s.plant[j] == 0) continue;
            Plant t = ps.type();
            double f = s.plant[j];
            for (int r = 0; r < Res.N; r++) {
                if (t.in()[r] <= 0) continue;
                double flow = 0;
                for (int src : ps.sources()) if (sites[src].item.ordinal() == r) flow += sites[src].output(s.n[src], s.p[src], s.belt[src]);
                f = Math.min(f, flow / t.in()[r]);
            }
            for (int r = 0; r < Res.N; r++) out[r] += f * t.out()[r];
        }
        for (int j = 0; j < plants.length; j++) {
            PlantSpec ps = plants[j];
            if (ps.inline() || s.plant[j] == 0) continue;
            Plant t = ps.type();
            double f = s.plant[j];
            for (int r = 0; r < Res.N; r++) if (t.in()[r] > 0) f = Math.min(f, Math.max(0, out[r]) / t.in()[r]);
            for (int r = 0; r < Res.N; r++) out[r] += f * (t.out()[r] - t.in()[r]);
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
        double c = capOf(s);
        double v = 0;
        for (int r = 0; r < Res.N; r++) {
            double end = Math.min(c, s.stock[r] + s.rate[r] * dt);
            v += weights[r] * (end + tail * s.rate[r]);
        }
        return v;
    }

    public boolean legal(State s, Action a) {
        int i = a.index();
        switch (a.kind()) {
            case DRILL: return !blocked[i] && s.n[i] < sites[i].slots();
            case UPGRADE: return !blocked[i] && sites[i].mechOk && s.p[i] < s.n[i];
            case TIBELT: return !blocked[i] && s.belt[i] == 0 && s.n[i] > 0;
            case PLANT: {
                PlantSpec ps = plants[i];
                if (blockedPlant[i] || s.plant[i] >= ps.max()) return false;
                for (int src : ps.sources()) if (s.n[src] == 0 || blocked[src]) return false;
                return true;
            }
            case COREUP: return coreUpgrade && !blockedCore && s.core == 0;
            default: return false;
        }
    }

    /** Fills {@code out} with the cost of {@code a}; returns the build duration in seconds. */
    public double cost(State s, Action a, int[] out) {
        Arrays.fill(out, 0);
        int i = a.index();
        double flight = 0, mult = 1.0;
        switch (a.kind()) {
            case DRILL: {
                Site site = sites[i];
                int k = s.n[i];
                DrillType d = site.mechOk ? Catalog.MECHANICAL : Catalog.PNEUMATIC;
                for (int r = 0; r < Res.N; r++) out[r] = d.cost()[r] + site.extra[k][r];
                if (s.belt[i] == 1) {                      // the slot's new belts are titanium: + lead and titanium per tile
                    out[Res.LEAD.ordinal()] += site.tiles[k];
                    out[Res.TITANIUM.ordinal()] += site.tiles[k];
                }
                flight = Math.max(0, site.dist - cal.buildRange()) / cal.travelTilesPerSec();
                break;
            }
            case UPGRADE: {
                for (int r = 0; r < Res.N; r++)
                    out[r] = (int) Math.max(0, Catalog.PNEUMATIC.cost()[r] - Math.floor(cal.refund() * Catalog.MECHANICAL.cost()[r]));
                flight = Math.max(0, sites[i].dist - cal.buildRange()) / cal.travelTilesPerSec();
                break;
            }
            case TIBELT: {
                int tiles = 0;
                for (int k = 0; k < s.n[i]; k++) tiles += sites[i].tiles[k];
                for (int r = 0; r < Res.N; r++) out[r] = tiles * Catalog.TITANIUM_CONVEYOR_COST[r];
                flight = Math.max(0, sites[i].dist - cal.buildRange()) / cal.travelTilesPerSec();
                break;
            }
            case PLANT:
                System.arraycopy(plants[i].type().cost(), 0, out, 0, Res.N);
                break;
            case COREUP:
                System.arraycopy(Catalog.CORE_TIERS[1].upgradeCost(), 0, out, 0, Res.N);
                mult = 0;           // engine (Plants E8): the whole cost is charged at once and the core swaps within one tick
                break;
        }
        double secs = Catalog.buildTicks(out, mult) / (60.0 * speedOf(s)) * cal.buildSeconds() + flight;
        return Math.max(secs, Catalog.TICK);
    }

    /**
     * Earliest time {@code a} can start from {@code s} given its cost vector (already filled in), or
     * +infinity if it can never be afforded. The builder waits only for resources; waiting longer never
     * helps because income is monotone in builds.
     */
    public double earliestStart(State s, int[] cost) {
        double start = s.t;
        double c = capOf(s);
        for (int r = 0; r < Res.N; r++) {
            int need = cost[r];
            if (need == 0 || s.stock[r] >= need) continue;
            if (need > c || s.rate[r] <= 1e-12) return Double.POSITIVE_INFINITY;
            start = Math.max(start, s.t + (need - s.stock[r]) / s.rate[r]);
        }
        return start;
    }

    /** Applies ({@code dir}=+1) or undoes ({@code dir}=-1) the structural effect of {@code a} on {@code s}. */
    private void mutate(State s, Action a, int dir) {
        int i = a.index();
        switch (a.kind()) {
            case DRILL -> { s.n[i] += dir; if (!sites[i].mechOk) s.p[i] += dir; }
            case UPGRADE -> s.p[i] += dir;
            case TIBELT -> s.belt[i] = (byte) (dir > 0 ? 1 : 0);
            case PLANT -> s.plant[i] += dir;
            case COREUP -> s.core = (byte) (dir > 0 ? 1 : 0);
        }
    }

    /** Applies {@code a} to {@code s} in place: wait until {@code start}, pay, build until {@code finish}. */
    public void commit(State s, Action a, double start, double finish, int[] cost) {
        s.advanceTo(start, capOf(s));
        for (int r = 0; r < Res.N; r++) s.stock[r] -= cost[r];
        s.advanceTo(finish, capOf(s));
        System.arraycopy(s.rate, 0, s.scratch, 0, Res.N);
        double lat = a.kind() == Action.Kind.DRILL ? sites[a.index()].latency(s.n[a.index()], s.belt[a.index()]) : 0;
        mutate(s, a, +1);
        refreshRates(s);
        if (lat > 0) {
            // the new slot's items reach the core only after its delivery latency: income is booked from the
            // finish time, so take back what it will not have produced yet (stock may go below zero; that is
            // the debt the model repays, and it is exact once the latency has elapsed)
            for (int r = 0; r < Res.N; r++) s.stock[r] -= (s.rate[r] - s.scratch[r]) * lat;
        }
    }

    /** Seconds before {@code a} starts to deliver after it is built (upgrades act at once: the belt already flows). */
    public double latencyOf(State s, Action a) {
        return a.kind() == Action.Kind.DRILL ? sites[a.index()].latency(s.n[a.index()], s.belt[a.index()]) : 0;
    }

    /** Income value gained by performing {@code a} under weights {@code w} (before latency); allocation-free. */
    public double deltaIncome(State s, Action a, double[] w) {
        System.arraycopy(s.rate, 0, s.scratch, 0, Res.N);          // scratch holds the old rates while we probe
        mutate(s, a, +1);
        double v = 0;
        double[] after = rateProbe(s);
        for (int r = 0; r < Res.N; r++) v += w[r] * (after[r] - s.scratch[r]);
        mutate(s, a, -1);
        return v;
    }

    private double[] rateProbe(State s) {
        double[] out = s.probe;
        computeRates(s, out);
        return out;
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
