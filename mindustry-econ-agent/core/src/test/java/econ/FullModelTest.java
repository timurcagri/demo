package econ;

import econ.model.Catalog;
import econ.model.Res;
import econ.plan.*;
import econ.plan.Model.PlantSpec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The whole economy below the Foundation: modules, titanium belts, core upgrade. */
class FullModelTest {
    static final int CU = Res.COPPER.ordinal(), PB = Res.LEAD.ordinal(), COAL = Res.COAL.ordinal(), SAND = Res.SAND.ordinal(),
            TI = Res.TITANIUM.ordinal(), SI = Res.SILICON.ordinal();

    /** copper, lead, coal, sand, titanium lanes + inline smelter (coal+sand lanes), one hub smelter, core upgrade. */
    static Model full(int slots) {
        int[] four = new int[slots];
        java.util.Arrays.fill(four, 4);
        Site cu = Site.simple(0, "cu", Res.COPPER, four, 6, 2, 8, null);
        Site pb = Site.simple(1, "pb", Res.LEAD, four, 8, 2, 10, null);
        Site coal = Site.simple(2, "coal", Res.COAL, four, 10, 2, 12, null);
        Site sand = Site.simple(3, "sand", Res.SAND, four, 10, 2, 12, null);
        Site ti = Site.simple(4, "ti", Res.TITANIUM, four, 12, 2, 14, null);
        PlantSpec[] plants = {
                new PlantSpec(Catalog.SMELTER_INLINE, new int[]{2, 3}, 1),
                new PlantSpec(Catalog.SMELTER_HUB, new int[0], 2),
        };
        return new Model(new Site[]{cu, pb, coal, sand, ti}, plants, true, Model.effortWeights(), 4000, 0.5, Catalog.Calibration.DEFAULT);
    }

    static State at(Model m, double[] stock, int[] n, int[] p, int[] belt, int[] plant, int core) {
        return m.initial(stock, n, p, belt, plant, core, 0);
    }

    @Test
    void hubModuleConvertsIncomeAndConservesMass() {
        Model m = full(3);
        // coal and sand lanes both deliver to the core; a hub smelter should turn what arrives into silicon
        State s = at(m, new double[Res.N], new int[]{0, 0, 3, 3, 0}, new int[5], null, new int[]{0, 0}, 0);
        double coal = s.rate[COAL], sand = s.rate[SAND];
        assertTrue(coal > 0 && sand > 0);
        s = at(m, new double[Res.N], new int[]{0, 0, 3, 3, 0}, new int[5], null, new int[]{0, 1}, 0);
        double f = Math.min(1, Math.min(coal / 2.0, sand / 3.0));
        assertEquals(1.5 * f, s.rate[SI], 1e-9, "silicon = module speed x 1.5/s");
        assertEquals(coal - 2.0 * f, s.rate[COAL], 1e-9);
        assertEquals(sand - 3.0 * f, s.rate[SAND], 1e-9);
        assertTrue(s.rate[COAL] >= -1e-12 && s.rate[SAND] >= -1e-12, "a module never consumes more than arrives");
    }

    @Test
    void inlineModuleDivertsItsLanesAndWastesTheSurplus() {
        Model m = full(3);
        State s = at(m, new double[Res.N], new int[]{0, 0, 3, 3, 0}, new int[5], null, new int[]{1, 0}, 0);
        assertEquals(0, s.rate[COAL], 1e-12, "coal lane ends in the smelter, none reaches the core");
        assertEquals(0, s.rate[SAND], 1e-12);
        double coal = m.sites[2].output(3, 0), sand = m.sites[3].output(3, 0);
        assertEquals(1.5 * Math.min(1, Math.min(coal / 2.0, sand / 3.0)), s.rate[SI], 1e-9);
    }

    @Test
    void titaniumBeltRaisesTheLaneCapAndCutsTravelTime() {
        Model m = full(14);
        // 14 pneumatic drills on 4 ore: 14 x 0.533 = 7.5 items/s, far above the plain belt's 4.9
        double plain = m.sites[0].output(14, 14, 0), ti = m.sites[0].output(14, 14, 1);
        assertEquals(Catalog.CONVEYOR_THROUGHPUT, plain, 1e-9);
        assertEquals(m.sites[0].laneRate(14, 14), ti, 1e-9);
        assertTrue(ti > plain * 1.5);
        double travelPlain = m.sites[0].latency(5, 0) - Catalog.STARTUP_SECONDS, travelTi = m.sites[0].latency(5, 1) - Catalog.STARTUP_SECONDS;
        assertEquals(travelPlain / Catalog.TITANIUM_SPEEDUP, travelTi, 1e-9, "belt travel is 2.29x faster on titanium");
        assertTrue(m.sites[0].latency(0, 1) > Catalog.STARTUP_SECONDS, "never below the drill warm-up");
    }

    @Test
    void coreUpgradeRaisesCapacityAndBuilderSpeed() {
        Model m = full(2);
        double[] stock = new double[Res.N];
        stock[CU] = 3500; stock[PB] = 3500; stock[SI] = 2500;
        State s = at(m, stock, new int[5], new int[5], null, new int[2], 0);
        assertEquals(4000, m.capOf(s));
        int[] buf = new int[Res.N];
        double dur0 = m.cost(s, Action.drill(0), buf);
        State c = m.step(s, Action.coreUp(), 1e9, buf);
        assertNotNull(c);
        assertEquals(1, c.core);
        assertEquals(9000, m.capOf(c));
        assertEquals(500, c.stock[CU], 1e-9);
        assertEquals(500, c.stock[SI], 1e-9);
        assertEquals(dur0 / 1.5, m.cost(c, Action.drill(0), buf), 1e-9, "beta builds 1.5x faster than alpha");
        assertFalse(m.legal(c, Action.coreUp()));
    }

    @Test
    void unaffordableActionsAreRejected() {
        Model m = full(2);
        State s = at(m, new double[Res.N], new int[5], new int[5], null, new int[2], 0);
        int[] buf = new int[Res.N];
        assertNull(m.step(s, Action.coreUp(), 1e9, buf), "no income, nothing to pay with");
        assertNull(m.step(s, Action.plant(1), 1e9, buf), "hub module needs titanium and silicon in stock");
        assertFalse(m.legal(s, Action.plant(0)), "inline module needs its source lanes built");
        assertFalse(m.legal(s, Action.tibelt(0)), "nothing to replace yet");
    }

    /** Independent exhaustive enumerator over every action kind, to a fixed depth. */
    static double bruteForce(Model m, State s, double horizon, int depth) {
        double best = m.idleValue(s, horizon, 0);
        if (depth == 0) return best;
        int[] buf = new int[Res.N];
        for (Action a : m.actions) {
            if (!m.legal(s, a)) continue;
            State c = m.step(s, a, horizon, buf);
            if (c != null) best = Math.max(best, bruteForce(m, c, horizon, depth - 1));
        }
        return best;
    }

    @Test
    void exactSearchMatchesBruteForceOnTheFullActionSet() {
        Model m = full(2);
        for (double horizon : new double[]{150, 300}) {
            double[] stock = new double[Res.N];
            stock[CU] = 400; stock[PB] = 200; stock[TI] = 120; stock[SI] = 130; stock[Res.GRAPHITE.ordinal()] = 50;
            State s0 = at(m, stock, new int[5], new int[5], null, new int[2], 0);
            double brute = bruteForce(m, s0, horizon, 5);
            // dominance is lossless at any depth (an earlier, richer state can imitate any continuation), so the
            // depth-capped exact search must agree with the depth-capped enumeration
            Planner.Result exact = Planner.plan(m, s0, new Planner.Config(horizon, 0, Integer.MAX_VALUE, false, 5));
            assertEquals(brute, exact.value(), 1e-6, "horizon " + horizon);
        }
    }

    @Test
    void closedFormMatchesAFineGrainedReplayOfAFullPlan() {
        Model m = full(3);
        double[] stock = new double[Res.N];
        stock[CU] = 500; stock[PB] = 300; stock[TI] = 150; stock[SI] = 200; stock[Res.GRAPHITE.ordinal()] = 60;
        State s0 = at(m, stock, new int[5], new int[5], null, new int[2], 0);
        double horizon = 700;
        Planner.Result r = Planner.plan(m, s0, new Planner.Config(horizon, 0, 16, true, 200));
        assertFalse(r.steps().isEmpty());

        // replay at dt = 2 ms; income of a drill starts latency seconds after it is finished
        double dt = 0.002;
        double[] st = s0.stock.clone();
        int[] n = new int[5], p = new int[5], belt = new int[5], plant = new int[2];
        int core = 0;
        double[] rate = s0.rate.clone(), struct = s0.rate.clone();
        java.util.List<double[]> pending = new java.util.ArrayList<>();
        int next = 0;
        boolean started = false;
        double finishAt = -1;
        int[] cost = new int[Res.N];
        for (double t = 0; t < horizon; t += dt) {
            if (started && t >= finishAt) {
                Planner.Step step = r.steps().get(next - 1);
                Action a = step.action();
                State before = m.initial(st, n, p, belt, plant, core, t);
                double lat = m.latencyOf(before, a);
                int i = a.index();
                switch (a.kind()) {
                    case DRILL -> { n[i]++; if (!m.sites[i].mechOk) p[i]++; }
                    case UPGRADE -> p[i]++;
                    case TIBELT -> belt[i] = 1;
                    case PLANT -> plant[i]++;
                    case COREUP -> core = 1;
                }
                State after = m.initial(st, n, p, belt, plant, core, t);
                for (int k = 0; k < Res.N; k++) {
                    double delta = after.rate[k] - struct[k];
                    if (Math.abs(delta) < 1e-15) continue;
                    if (lat > 0) pending.add(new double[]{t + lat, k, delta}); else rate[k] += delta;
                }
                struct = after.rate.clone();
                started = false;
            }
            for (var it = pending.iterator(); it.hasNext(); ) {
                double[] e = it.next();
                if (t >= e[0]) { rate[(int) e[1]] += e[2]; it.remove(); }
            }
            if (!started && next < r.steps().size() && t >= r.steps().get(next).start()) {
                Planner.Step step = r.steps().get(next);
                m.cost(m.initial(st, n, p, belt, plant, core, t), step.action(), cost);
                for (int k = 0; k < Res.N; k++) {
                    // (stock may dip below zero in a resource nobody is spending: a hub module books its draw before the
                    // lane feeding it has delivered, the same conservative approximation the model makes)
                    if (cost[k] > 0) assertTrue(st[k] + 0.05 >= cost[k], "stock for " + Res.values()[k] + " at t=" + t + " was " + st[k] + " need " + cost[k]);
                    st[k] -= cost[k];
                }
                finishAt = step.finish();
                started = true;
                next++;
            }
            double cap = Catalog.CORE_TIERS[core].capacity();
            for (int k = 0; k < Res.N; k++) st[k] = Math.min(cap, st[k] + rate[k] * dt);
        }
        State end = r.end();
        double predicted = 0, replayed = 0;
        for (int k = 0; k < Res.N; k++) {
            predicted += m.weights[k] * Math.min(m.capOf(end), end.stock[k] + end.rate[k] * (horizon - end.t));
            replayed += m.weights[k] * st[k];
        }
        assertEquals(predicted, replayed, Math.max(1.0, predicted * 0.003), "closed form vs numeric replay (full action set)");
    }

    @Test
    void backgroundIncomeFlowsIntoRatesAndMakesTheFoundationReachable() {
        Model m = full(2);
        double[] stock = new double[Res.N];
        stock[CU] = 3000; stock[PB] = 3000; stock[SI] = 1000;
        State before = at(m, stock, new int[]{1, 1, 0, 0, 0}, new int[5], null, new int[]{0, 0}, 0);
        assertEquals(0, before.rate[SI], 1e-12);
        int[] cost = new int[Res.N];
        m.cost(before, Action.coreUp(), cost);
        assertEquals(Double.POSITIVE_INFINITY, m.earliestStart(before, cost), "no silicon source: the Foundation is out of reach");
        m.background[SI] = 1.0;                                  // the map's own smelter delivers 1 silicon per second
        State after = at(m, stock, new int[]{1, 1, 0, 0, 0}, new int[5], null, new int[]{0, 0}, 0);
        assertEquals(1.0, after.rate[SI], 1e-12);
        assertEquals(1000.0, m.earliestStart(after, cost) - after.t, 1.0, "1000 silicon short at 1/s");
    }
}
