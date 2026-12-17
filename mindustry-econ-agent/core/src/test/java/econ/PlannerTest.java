package econ;

import econ.model.Catalog;
import econ.model.Res;
import econ.plan.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlannerTest {

    static final double CAP = 4000;

    static Model tiny() {
        Site cu = Site.simple(0, "cu", Res.COPPER, new int[]{4, 4, 3}, 6, 2, 8, null);
        Site pb = Site.simple(1, "pb", Res.LEAD, new int[]{4, 3}, 10, 2, 12, null);
        Site coal = Site.simple(2, "coal", Res.COAL, new int[]{4, 4}, 14, 2, 16, Catalog.GRAPHITE_PRESS);
        return new Model(new Site[]{cu, pb, coal}, Model.effortWeights(), CAP, 0.5, Catalog.Calibration.DEFAULT);
    }

    static State start(Model m, double copper) {
        double[] stock = new double[Res.N];
        stock[Res.COPPER.ordinal()] = copper;
        return m.initial(stock, null, null, 0);
    }

    // ---------------------------------------------------------------- drill maths vs Mindustry source

    @Test
    void drillRatesMatchTheSourceFormula() {
        // Drill.getDrillTime = drillTime + 50*hardness ; rate = 60 * ore / that
        assertEquals(60.0 * 4 / (600 + 50), Catalog.MECHANICAL.rate(4, Res.COPPER), 1e-12);
        assertEquals(60.0 * 4 / (400 + 50), Catalog.PNEUMATIC.rate(4, Res.COPPER), 1e-12);
        assertEquals(60.0 * 4 / (600 + 100), Catalog.MECHANICAL.rate(4, Res.COAL), 1e-12);
        assertEquals(0, Catalog.MECHANICAL.rate(4, Res.TITANIUM), "tier 2 cannot mine hardness 3");
        assertTrue(Catalog.PNEUMATIC.rate(4, Res.TITANIUM) > 0);
    }

    @Test
    void deliveryLatencyIsBookedExactlyOnceItHasElapsed() {
        // one copper drill with a 40-tile trunk: items start to arrive latency seconds after it is finished
        Site cu = Site.simple(0, "cu", Res.COPPER, new int[]{4}, 40, 0, 5, null);
        Model m = new Model(new Site[]{cu}, Model.effortWeights(), CAP, 0.5, Catalog.Calibration.DEFAULT);
        double lat = Catalog.deliveryLatency(40);
        assertEquals(lat, cu.latency[0], 1e-12);
        assertTrue(lat > 20, "a 40-tile trunk takes a long time to fill");
        State s = start(m, 100);
        int[] buf = new int[Res.N];
        State c = m.step(s, Action.drill(0), 1e9, buf);
        double finish = c.t, rate = cu.output(1, 0);
        double stockAtFinish = c.stock[Res.COPPER.ordinal()] + rate * lat;     // what the stock would be with instant delivery
        for (double after : new double[]{lat, lat + 1, lat + 100}) {
            State d = new State(c);
            d.advanceTo(finish + after, CAP);
            double truth = stockAtFinish + rate * (after - lat);       // nothing arrives before `lat`, then `rate`
            assertEquals(truth, d.stock[Res.COPPER.ordinal()], 1e-9, "model stock after the delay elapsed");
        }
        State mid = new State(c);
        mid.advanceTo(finish + lat / 2, CAP);
        assertTrue(mid.stock[Res.COPPER.ordinal()] <= stockAtFinish + 1e-9, "inside the delay the model is conservative");
        assertTrue(mid.stock[Res.COPPER.ordinal()] < stockAtFinish, "the delay really costs something");
    }

    @Test
    void pressConversionIsCapped() {
        // 2 coal -> 1 graphite per 90 ticks: at most 1.333 coal/s in, 0.667 graphite/s out
        assertEquals(0.5, Catalog.GRAPHITE_PRESS.convert(1.0), 1e-12);
        assertEquals(2.0 / 3.0, Catalog.GRAPHITE_PRESS.convert(50), 1e-12);
    }

    @Test
    void upgradesPutPneumaticOnTheRichestSlots() {
        Site s = Site.simple(0, "cu", Res.COPPER, new int[]{1, 4, 2, 3}, 0, 0, 0, null);
        double mechOnly = s.laneRate(4, 0);
        double oneUp = s.laneRate(4, 1);
        double gain = Catalog.PNEUMATIC.rate(4, Res.COPPER) - Catalog.MECHANICAL.rate(4, Res.COPPER);
        assertEquals(gain, oneUp - mechOnly, 1e-12, "first upgrade must hit the 4-ore slot");
    }

    // ---------------------------------------------------------------- closed form == numeric integration

    @Test
    void closedFormStepMatchesFineGrainedIntegration() {
        Model m = tiny();
        State s0 = start(m, 150);
        Planner.Result r = Planner.plan(m, s0, new Planner.Config(600, 60, 32, true, 100));
        assertFalse(r.steps().isEmpty());

        // replay with dt = 1 ms, applying each build at its recorded times
        double dt = 0.001;
        double[] stock = s0.stock.clone();
        byte[] n = new byte[3], p = new byte[3];
        int next = 0;
        int[] cost = new int[Res.N];
        boolean started = false;
        State shadow = s0;
        double finishAt = -1;
        double[] rate = s0.rate.clone();                 // income actually flowing into the core
        double[] structRate = s0.rate.clone();           // income the built structure will deliver once belts are full
        java.util.List<double[]> pending = new java.util.ArrayList<>();   // {arrival time, resource, rate increase}
        for (double t = 0; t < 600; t += dt) {
            if (started && t >= finishAt) {
                Planner.Step st = r.steps().get(next - 1);
                int site = st.action().site();
                double lat = m.latencyOf(m.initial(stock, toInt(n), toInt(p), t), st.action());
                if (st.action().kind() == Action.Kind.DRILL) {
                    n[site]++;
                    if (!m.sites[site].mechOk) p[site]++;
                } else p[site]++;
                State tmp = m.initial(stock, toInt(n), toInt(p), t);
                for (int i = 0; i < Res.N; i++) {
                    double delta = tmp.rate[i] - structRate[i];
                    if (Math.abs(delta) < 1e-15) continue;
                    if (lat > 0) pending.add(new double[]{t + lat, i, delta}); else rate[i] += delta;
                }
                structRate = tmp.rate.clone();
                started = false;
            }
            for (var it = pending.iterator(); it.hasNext(); ) {
                double[] e = it.next();
                if (t >= e[0]) { rate[(int) e[1]] += e[2]; it.remove(); }
            }
            if (!started && next < r.steps().size() && t >= r.steps().get(next).start()) {
                Planner.Step st = r.steps().get(next);
                m.cost(shadow = m.initial(stock, toInt(n), toInt(p), t), st.action(), cost);
                for (int i = 0; i < Res.N; i++) {
                    assertTrue(stock[i] + 0.05 >= cost[i], "stock for " + Res.values()[i] + " at t=" + t + " was " + stock[i] + " need " + cost[i]);
                    stock[i] -= cost[i];
                }
                finishAt = st.finish();
                started = true;
                next++;
            }
            for (int i = 0; i < Res.N; i++) stock[i] = Math.min(CAP, stock[i] + rate[i] * dt);
        }
        // compare against the planner's own end-of-horizon projection
        State end = r.end();
        double predicted = 0, replayed = 0;
        for (int i = 0; i < Res.N; i++) {
            predicted += m.weights[i] * Math.min(CAP, end.stock[i] + end.rate[i] * (600 - end.t));
            replayed += m.weights[i] * stock[i];
        }
        assertEquals(predicted, replayed, Math.max(1.0, predicted * 0.002), "closed form vs numeric replay");
    }

    private static int[] toInt(byte[] b) {
        int[] o = new int[b.length];
        for (int i = 0; i < b.length; i++) o[i] = b[i];
        return o;
    }

    // ---------------------------------------------------------------- search correctness

    /** Independent exhaustive enumerator: no dominance, no beam, shares only Model.step. */
    static double bruteForce(Model m, State s, double horizon) {
        double best = m.idleValue(s, horizon, 0);
        int[] buf = new int[Res.N];
        for (int i = 0; i < m.sites.length; i++) {
            for (Action.Kind k : Action.Kind.values()) {
                Action a = new Action(k, i);
                if (!m.legal(s, a)) continue;
                State c = m.step(s, a, horizon, buf);
                if (c != null) best = Math.max(best, bruteForce(m, c, horizon));
            }
        }
        return best;
    }

    @Test
    void exactSearchMatchesBruteForceAndDominancePruningIsLossless() {
        Model m = tiny();
        for (double copper : new double[]{60, 120, 300}) {
            for (double horizon : new double[]{240, 420}) {
                State s0 = start(m, copper);
                double brute = bruteForce(m, s0, horizon);
                Planner.Result exact = Planner.plan(m, s0, Planner.Config.exact(horizon));
                assertEquals(brute, exact.value(), 1e-6, "copper=" + copper + " horizon=" + horizon);
            }
        }
    }

    @Test
    void planNeverLosesToItsBaseHeuristic() {
        Model m = tiny();
        for (double horizon : new double[]{300, 600, 900}) {
            State s0 = start(m, 100);
            State g = Policies.greedyRoi(m, s0, horizon);
            double greedy = m.idleValue(g, horizon, 0);
            Planner.Result r = Planner.plan(m, s0, new Planner.Config(horizon, 0, 24, true, 200));
            assertTrue(r.value() + 1e-6 >= greedy, "rollout beam " + r.value() + " < greedy " + greedy);
        }
    }

    @Test
    void beamIsNearExactOnSmallInstances() {
        Model m = tiny();
        State s0 = start(m, 100);
        double exact = Planner.plan(m, s0, Planner.Config.exact(600)).value();
        double beam = Planner.plan(m, s0, new Planner.Config(600, 0, 24, true, 200)).value();
        assertTrue(beam >= 0.99 * exact, "beam " + beam + " vs exact " + exact);
    }

    @Test
    void planIsFast() {
        Site[] sites = new Site[10];
        for (int i = 0; i < 10; i++) {
            Res r = new Res[]{Res.COPPER, Res.LEAD, Res.SAND, Res.COAL, Res.COPPER, Res.LEAD, Res.SAND, Res.TITANIUM, Res.COPPER, Res.SCRAP}[i];
            sites[i] = Site.simple(i, "s" + i, r, new int[]{4, 4, 3, 4, 2, 3, 4, 3, 4, 2}, 8 + 3 * i, 2, 10 + 3 * i,
                    r == Res.COAL ? Catalog.GRAPHITE_PRESS : null);
        }
        Model m = new Model(sites, Model.effortWeights(), CAP, 0.5, Catalog.Calibration.DEFAULT);
        State s0 = start(m, 200);
        Planner.Result r = Planner.plan(m, s0, Planner.Config.fast(900));
        System.out.printf("10-site plan: %.1f ms, %d expansions, value %.0f, %d steps%n", r.millis(), r.expanded(), r.value(), r.steps().size());
        assertTrue(r.millis() < 5000, "planning took " + r.millis() + " ms");
    }
}
