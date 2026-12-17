package econ.bench;

import econ.model.Catalog;
import econ.model.Res;
import econ.plan.*;
import econ.plan.Model.PlantSpec;

import java.util.*;
import java.util.stream.IntStream;

/**
 * Full-economy benchmark on random Serpulo-like instances (copper, lead, coal, sand, titanium lanes; a graphite
 * press; an inline and a hub smelter; titanium belts; the Foundation upgrade).
 *
 * <pre>  gradle :core:run -PmainClass=econ.bench.FullBench --args="24 3600"   (instances, horizon seconds)</pre>
 *
 * Reports (1) what the extra actions are worth, (2) quality against the compute budget, (3) the gap to the
 * exact optimum on instances small enough to solve exactly. Values are idle-value at the horizon: stock
 * weighted by mining effort, clipped at the core capacity.
 */
public final class FullBench {

    static Model instance(long seed, boolean rich) {
        Random rnd = new Random(seed);
        List<Site> sites = new ArrayList<>();
        int id = 0;
        int[] cuSlots = {12, 10, 8}, pbSlots = {10, 7}, coalSlots = {9, 8}, sandSlots = {12, 10};
        for (int k = 0; k < 3; k++) sites.add(field(rnd, id++, "cu" + k, Res.COPPER, cuSlots[k], 8 + 22 * k, null));
        for (int k = 0; k < 2; k++) sites.add(field(rnd, id++, "pb" + k, Res.LEAD, pbSlots[k], 14 + 30 * k, null));
        int coalPress = id;
        sites.add(field(rnd, id++, "coalP", Res.COAL, coalSlots[0], 18, Catalog.GRAPHITE_PRESS));
        int coalRaw = id;
        sites.add(field(rnd, id++, "coalR", Res.COAL, coalSlots[1], 40, null));
        int sand0 = id;
        sites.add(field(rnd, id++, "sand0", Res.SAND, sandSlots[0], 26, null));
        sites.add(field(rnd, id++, "sand1", Res.SAND, sandSlots[1], 55, null));
        sites.add(field(rnd, id++, "ti", Res.TITANIUM, 8, 70, null));
        PlantSpec[] plants = {
                new PlantSpec(Catalog.SMELTER_INLINE, new int[]{coalRaw, sand0}, 1),
                new PlantSpec(Catalog.SMELTER_HUB, new int[0], 3),
        };
        return new Model(sites.toArray(new Site[0]), plants, true, Model.effortWeights(), Catalog.SHARD_CAPACITY, 0.5, Catalog.Calibration.DEFAULT);
    }

    static Site field(Random rnd, int id, String name, Res item, int slots, int trunk, Catalog.Crafter crafter) {
        int[] ore = new int[slots];
        for (int i = 0; i < slots; i++) ore[i] = Math.max(1, 4 - (int) (Math.abs(rnd.nextGaussian()) * 1.2));
        Arrays.sort(ore);
        for (int i = 0; i < slots / 2; i++) { int t = ore[i]; ore[i] = ore[slots - 1 - i]; ore[slots - 1 - i] = t; }   // richest first
        return Site.simple(id, name, item, ore, trunk + rnd.nextInt(10), 2, trunk * 0.8, crafter);
    }

    static State start(Model m, boolean rich) {
        double[] stock = new double[Res.N];
        stock[Res.COPPER.ordinal()] = rich ? 1500 : 200;
        if (rich) {
            stock[Res.LEAD.ordinal()] = 800; stock[Res.GRAPHITE.ordinal()] = 200;
            stock[Res.TITANIUM.ordinal()] = 150; stock[Res.SILICON.ordinal()] = 150;
        }
        return m.initial(stock, null, null, null, null, 0, 0);
    }

    /** Value of a final state with every stock clipped at the shard capacity: what the plan is worth without the Foundation's extra room. */
    static double shardValue(Model m, State end, double horizon) {
        double v = 0;
        for (int r = 0; r < Res.N; r++) v += m.weights[r] * Math.min(m.cap, Math.min(m.capOf(end), end.stock[r] + end.rate[r] * Math.max(0, horizon - end.t)));
        return v;
    }

    /** Finish time of the core upgrade in a plan, or NaN. */
    static double foundationAt(Planner.Result r) {
        for (Planner.Step st : r.steps()) if (st.action().kind() == Action.Kind.COREUP) return st.finish();
        return Double.NaN;
    }

    /**
     * Plays the model forward the way the live agent does: re-plan before every build with a small budget,
     * warm-started from the unexecuted rest of the previous plan, execute the first step. Returns the value reached.
     */
    static double closedLoop(Model m, State s0, double horizon, double msPerDecision, double firstMs, int depthCap, double[] foundation) {
        State s = new State(s0);
        List<Action> warm = null;
        int[] buf = new int[Res.N];
        foundation[0] = Double.NaN;
        boolean first = true;
        while (true) {
            Anytime.Result r = Anytime.plan(m, s, horizon, 0, new Anytime.Budget(first ? firstMs : msPerDecision, depthCap, 256, false), warm);
            first = false;
            List<Action> plan = Anytime.actions(r.plan());
            if (plan.isEmpty()) break;
            State c = m.step(s, plan.get(0), horizon, buf);
            if (c == null) break;
            if (plan.get(0).kind() == Action.Kind.COREUP) foundation[0] = c.t;
            s = new State(c);
            warm = plan.subList(1, plan.size());
        }
        return m.idleValue(s, horizon, 0);
    }

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("exact")) { exactGap(args.length > 1 ? Integer.parseInt(args[1]) : 8); return; }
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 16;
        double horizon = args.length > 1 ? Double.parseDouble(args[1]) : 3600;
        System.out.printf(Locale.ROOT, "== full economy: %d instances (half cold start: 200 copper; half mid-game start), horizon %.0f s%n", n, horizon);

        double[] budgets = {0, 5, 50, 500, 5000};
        double[] loopMs = {5, 25, 100};
        final double firstPlanMs = 2000;                 // extra budget for the very first plan: early mistakes cannot be undone
        int cols = 3 + budgets.length;                 // greedy, full beam32, restricted beam32, then anytime budgets
        double[][] v = new double[n][cols];
        double[] shardFull = new double[n], shardRestricted = new double[n], deepV = new double[n], deepV5 = new double[n];
        double[][] loopV = new double[n][2 * loopMs.length];
        double[][] loopFound = new double[n][2 * loopMs.length];
        double[] foundBeam = new double[n];
        double[] refV = new double[n];
        int[][] uses = new int[n][3];
        String[][] tiers = new String[n][budgets.length];
        double[] t32 = new double[n];
        IntStream.range(0, n).parallel().forEach(i -> {
            boolean rich = i % 2 == 1;
            Model m = instance(1000 + i, rich);
            State s0 = start(m, rich);
            v[i][0] = Anytime.plan(m, s0, horizon, 0, new Anytime.Budget(0, 400, 256, false), null).plan().value();
            Planner.Result full = Planner.plan(m, s0, new Planner.Config(horizon, 0, 32, true, 400));
            v[i][1] = full.value();
            t32[i] = full.millis();
            shardFull[i] = shardValue(m, full.end(), horizon);
            foundBeam[i] = foundationAt(full);
            for (Planner.Step st : full.steps()) {
                switch (st.action().kind()) {
                    case TIBELT -> uses[i][0]++;
                    case PLANT -> uses[i][1]++;
                    case COREUP -> uses[i][2]++;
                    default -> {}
                }
            }
            Model restricted = m.withActions(a -> a.kind() == Action.Kind.DRILL || a.kind() == Action.Kind.UPGRADE);
            State r0 = start(restricted, rich);
            Planner.Result rr = Planner.plan(restricted, r0, new Planner.Config(horizon, 0, 32, true, 400));
            v[i][2] = rr.value();
            shardRestricted[i] = shardValue(restricted, rr.end(), horizon);
            for (int b = 0; b < budgets.length; b++) {
                Anytime.Result r = Anytime.plan(m, s0, horizon, 0, new Anytime.Budget(budgets[b], 12, 256, false), null);
                v[i][3 + b] = r.plan().value();
                tiers[i][b] = r.tier();
            }
            deepV[i] = Anytime.plan(m, s0, horizon, 0, new Anytime.Budget(500, 400, 256, false), null).plan().value();
            deepV5[i] = Anytime.plan(m, s0, horizon, 0, new Anytime.Budget(5000, 400, 256, false), null).plan().value();
            for (int b = 0; b < loopMs.length; b++) {
                double[] f = new double[1];
                loopV[i][b] = closedLoop(m, s0, horizon, loopMs[b], loopMs[b], 400, f);
                loopFound[i][b] = f[0];
                loopV[i][loopMs.length + b] = closedLoop(m, s0, horizon, loopMs[b], firstPlanMs, 400, f);
                loopFound[i][loopMs.length + b] = f[0];
            }
            refV[i] = Planner.plan(m, s0, new Planner.Config(horizon, 0, 128, true, 400)).value();
            refV[i] = Math.max(refV[i], Math.max(v[i][1], Math.max(deepV5[i], Math.max(loopV[i][loopMs.length - 1], v[i][3 + budgets.length - 1]))));
        });

        System.out.println("\n-- what the extra actions are worth (value / restricted-model planner, both beam 32)");
        stats("full vs drills-only", ratio(v, 1, 2, n));
        double[] cappedRatio = new double[n];
        for (int i = 0; i < n; i++) cappedRatio[i] = shardFull[i] / shardRestricted[i];
        stats("  same, shard-capped", cappedRatio);
        System.out.println("  (the first row includes the Foundation's extra storage; the capped row clips both at 4000/item,");
        System.out.println("   i.e. what the plan is worth if the extra room is not counted)");
        long withTi = Arrays.stream(uses).filter(u -> u[0] > 0).count(), withPlant = Arrays.stream(uses).filter(u -> u[1] > 0).count(),
                withCore = Arrays.stream(uses).filter(u -> u[2] > 0).count();
        System.out.printf(Locale.ROOT, "instances whose plan uses titanium belts: %d/%d, production modules: %d/%d, core upgrade: %d/%d%n", withTi, n, withPlant, n, withCore, n);

        System.out.println("\n-- quality vs compute (value / best-known = beam 128 or best of this run), depth cap 12, anytime");
        System.out.printf("%-26s %8s %8s %8s  %s%n", "planner", "mean", "min", "median", "tiers used");
        stats("greedy (incumbent only)", ratio(v, 0, refV, n));
        for (int b = 0; b < budgets.length; b++) {
            Map<String, Integer> tc = new TreeMap<>();
            for (int i = 0; i < n; i++) tc.merge(tiers[i][b].replaceAll("=.*", ""), 1, Integer::sum);
            double[] r = ratio(v, 3 + b, refV, n);
            System.out.printf(Locale.ROOT, "%-26s %8.4f %8.4f %8.4f  %s%n", "anytime " + (budgets[b] == 0 ? "0 ms" : (int) budgets[b] + " ms"), mean(r), min(r), median(r), tc);
        }
        stats("beam 32 + rollout, full depth", ratio(v, 1, refV, n));
        System.out.println("-- same, full search depth instead of the depth cap");
        stats("anytime 500 ms, depth 400", rel(deepV, refV));
        stats("anytime 5000 ms, depth 400", rel(deepV5, refV));
        System.out.println("\n-- closed loop: re-plan before every build with a per-decision budget, warm-started from the previous plan");
        for (int b = 0; b < 2 * loopMs.length; b++) {
            double[] r = new double[n];
            double fm = 0; int fc = 0;
            for (int i = 0; i < n; i++) { r[i] = loopV[i][b] / refV[i]; if (!Double.isNaN(loopFound[i][b])) { fm += loopFound[i][b]; fc++; } }
            String label = "closed loop " + (int) loopMs[b % loopMs.length] + " ms/decision" + (b >= loopMs.length ? " +2 s first" : "");
            System.out.printf(Locale.ROOT, "%-34s %8.4f %8.4f %8.4f  Foundation built in %d/%d, mean at t=%.0f s%n", label, mean(r), min(r), median(r), fc, n, fc == 0 ? 0 : fm / fc);
        }
        double fm = 0; int fc = 0;
        for (double f : foundBeam) if (!Double.isNaN(f)) { fm += f; fc++; }
        System.out.printf(Locale.ROOT, "single-shot beam 32: Foundation built in %d/%d, mean at t=%.0f s%n", fc, n, fc == 0 ? 0 : fm / fc);
        System.out.printf(Locale.ROOT, "beam 32 plan time: mean %.0f ms, max %.0f ms%n", Arrays.stream(t32).average().orElse(0), Arrays.stream(t32).max().orElse(0));

        System.out.println("\n-- gap to the exact optimum (3 lanes of 3 slots, inline smelter, Foundation with 1500-1800 silicon in hand; horizon 7000 s; 16 instances)");
        exactGap(16);
    }

    /**
     * Small enough that the unbounded Pareto search finishes, but with the whole chain in play: raw coal and
     * sand lanes belted into an inline smelter, then the Foundation (3000 Cu + 3000 Pb + 2000 Si). Greedy never
     * builds a module (no income of its own), so it can never reach the Foundation.
     */
    static void exactGap(int count) {
        double[] budgets = {0, 5, 50, 500};
        double[][] ratios = new double[budgets.length + 1][count];
        IntStream.range(0, count).parallel().forEach(i -> {
            Random rnd = new Random(5000 + i);
            Site cu = Site.simple(0, "cu", Res.COPPER, ores(rnd, 3), 6 + rnd.nextInt(30), 2, 10, null);
            Site coal = Site.simple(1, "coal", Res.COAL, ores(rnd, 3), 8 + rnd.nextInt(30), 2, 10, null);
            Site sand = Site.simple(2, "sand", Res.SAND, ores(rnd, 3), 8 + rnd.nextInt(30), 2, 10, null);
            PlantSpec[] plants = {new PlantSpec(Catalog.SMELTER_INLINE, new int[]{1, 2}, 1)};
            Model m = new Model(new Site[]{cu, coal, sand}, plants, true, Model.effortWeights(), 4000, 0.5, Catalog.Calibration.DEFAULT);
            double[] stock = new double[Res.N];
            stock[Res.COPPER.ordinal()] = 3300 + rnd.nextInt(600);
            stock[Res.LEAD.ordinal()] = 3100 + rnd.nextInt(600);
            stock[Res.SILICON.ordinal()] = 1500 + rnd.nextInt(300);       // the smelter has to supply the last few hundred
            State s0 = m.initial(stock, null, null, null, null, 0, 0);
            double horizon = 7000;
            double opt = Planner.plan(m, s0, Planner.Config.exact(horizon)).value();
            for (int b = 0; b < budgets.length; b++)
                ratios[b][i] = Anytime.plan(m, s0, horizon, 0, new Anytime.Budget(budgets[b], 400, 256, false), null).plan().value() / opt;
            ratios[budgets.length][i] = Planner.plan(m, s0, new Planner.Config(horizon, 0, 32, true, 400)).value() / opt;
        });
        for (int b = 0; b < budgets.length; b++)
            System.out.printf(Locale.ROOT, "anytime %-6s reaches %.4f of the optimum on average (worst %.4f)%n", budgets[b] == 0 ? "0 ms" : (int) budgets[b] + " ms", mean(ratios[b]), min(ratios[b]));
        System.out.printf(Locale.ROOT, "beam 32          reaches %.4f of the optimum on average (worst %.4f)%n", mean(ratios[budgets.length]), min(ratios[budgets.length]));
    }

    static int[] ores(Random rnd, int slots) {
        int[] o = new int[slots];
        for (int i = 0; i < slots; i++) o[i] = 2 + rnd.nextInt(3);
        return o;
    }

    static double[] ratio(double[][] v, int a, int b, int n) {
        double[] r = new double[n];
        for (int i = 0; i < n; i++) r[i] = v[i][a] / v[i][b];
        return r;
    }

    static double[] ratio(double[][] v, int a, double[] ref, int n) {
        double[] r = new double[n];
        for (int i = 0; i < n; i++) r[i] = v[i][a] / ref[i];
        return r;
    }

    static void stats(String label, double[] r) {
        System.out.printf(Locale.ROOT, "%-26s %8.4f %8.4f %8.4f%n", label, mean(r), min(r), median(r));
    }

    static double[] rel(double[] a, double[] ref) {
        double[] r = new double[a.length];
        for (int i = 0; i < a.length; i++) r[i] = a[i] / ref[i];
        return r;
    }

    static double mean(double[] r) { return Arrays.stream(r).average().orElse(0); }
    static double min(double[] r) { return Arrays.stream(r).min().orElse(0); }
    static double median(double[] r) { double[] c = r.clone(); Arrays.sort(c); return c[c.length / 2]; }
}
