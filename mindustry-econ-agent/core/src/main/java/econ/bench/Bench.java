package econ.bench;

import econ.model.Catalog;
import econ.model.Res;
import econ.plan.Model;
import econ.plan.Planner;
import econ.plan.Policies;
import econ.plan.Site;
import econ.plan.State;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * Planner benchmark on randomised drill-economy instances. Every strategy is scored by the same exact
 * fluid model, so differences are due to decisions alone.
 *
 * <pre>
 *   gradle :core:run --args="60"        # 60 random instances
 * </pre>
 */
public final class Bench {

    public static Model randomModel(Random rnd, int minSites, int maxSites, int maxSlots) {
        int k = minSites + rnd.nextInt(maxSites - minSites + 1);
        Res[] pool = {Res.COPPER, Res.COPPER, Res.LEAD, Res.SAND, Res.COAL, Res.SCRAP, Res.TITANIUM};
        Site[] sites = new Site[k];
        for (int i = 0; i < k; i++) {
            Res item = i == 0 ? Res.COPPER : pool[rnd.nextInt(pool.length)];
            if (i == 1 && k >= 3) item = Res.COAL;                       // keep the graphite chain in play
            int slots = 3 + rnd.nextInt(Math.max(1, maxSlots - 2));
            int[] ore = new int[slots];
            for (int s = 0; s < slots; s++) {
                double u = rnd.nextDouble();
                ore[s] = u < 0.45 ? 4 : u < 0.75 ? 3 : u < 0.92 ? 2 : 1;
            }
            int trunk = 4 + rnd.nextInt(40);
            sites[i] = Site.simple(i, item.id + i, item, ore, trunk, 1 + rnd.nextInt(2), trunk * 0.8,
                    item == Res.COAL ? Catalog.GRAPHITE_PRESS : null);
        }
        return new Model(sites, Model.effortWeights(), Catalog.SHARD_CAPACITY, 0.5, Catalog.Calibration.DEFAULT);
    }

    static State start(Model m, double copper) {
        double[] stock = new double[Res.N];
        stock[Res.COPPER.ordinal()] = copper;
        return m.initial(stock, null, null, 0);
    }

    record Row(double greedy, double scripted, double beamIdle, double beamRoll, double wide, double ms, double wideMs) {}

    public static void main(String[] args) {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 40;
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 12345;
        System.out.println("== random instances: " + n + " (seed " + seed + "), values are idle-value at horizon, higher is better");

        List<Row> rows = IntStream.range(0, n).parallel().mapToObj(i -> {
            Random rnd = new Random(seed * 1000 + i);
            Model m = randomModel(rnd, 4, 9, 11);
            double horizon = new double[]{600, 900, 1200}[rnd.nextInt(3)];
            State s0 = start(m, new double[]{100, 200, 400}[rnd.nextInt(3)]);

            double greedy = m.idleValue(Policies.greedyRoi(m, s0, horizon), horizon, 0);
            List<Integer> order = new ArrayList<>();
            for (int j = 0; j < m.sites.length; j++) order.add(j);
            double scripted = m.idleValue(Policies.scripted(m, s0, horizon, order), horizon, 0);

            Planner.Result idle = Planner.plan(m, s0, new Planner.Config(horizon, 0, 64, false, 400));
            Planner.Result roll = Planner.plan(m, s0, new Planner.Config(horizon, 0, 32, true, 400));
            Planner.Result wide = Planner.plan(m, s0, new Planner.Config(horizon, 0, 256, true, 400));
            return new Row(greedy, scripted, idle.value(), roll.value(), wide.value(), roll.millis(), wide.millis());
        }).toList();

        report("beam-idle(64)   vs greedy ", rows, r -> r.beamIdle / r.greedy);
        report("beam-rollout(32) vs greedy", rows, r -> r.beamRoll / r.greedy);
        report("beam-rollout(256) vs greedy", rows, r -> r.wide / r.greedy);
        report("naive fixed order vs greedy", rows, r -> r.scripted / r.greedy);
        report("rollout(32) vs rollout(256)", rows, r -> r.beamRoll / r.wide);
        double ms = rows.stream().mapToDouble(r -> r.ms).average().orElse(0);
        double mx = rows.stream().mapToDouble(r -> r.ms).max().orElse(0);
        System.out.printf("plan time rollout(32): mean %.0f ms, max %.0f ms; rollout(256): mean %.0f ms%n", ms, mx,
                rows.stream().mapToDouble(r -> r.wideMs).average().orElse(0));

        exactGap(Math.max(10, n / 2), seed);
    }

    /** On instances small enough for the exact solver, measure how far each heuristic is from the true optimum. */
    static void exactGap(int count, long seed) {
        System.out.println("\n== exact-solver gap on small instances (3 sites, <=4 slots), " + count + " instances");
        double[] sumGreedy = new double[1], sumBeam = new double[1], worstBeam = {1.0}, worstGreedy = {1.0};
        int[] solved = {0};
        IntStream.range(0, count).parallel().forEach(i -> {
            Random rnd = new Random(seed * 77 + i);
            Model m = randomModel(rnd, 3, 3, 4);
            double horizon = 420 + rnd.nextInt(3) * 180;
            State s0 = start(m, new double[]{60, 120, 250}[rnd.nextInt(3)]);
            double exact = Planner.plan(m, s0, Planner.Config.exact(horizon)).value();
            double greedy = m.idleValue(Policies.greedyRoi(m, s0, horizon), horizon, 0);
            double beam = Planner.plan(m, s0, new Planner.Config(horizon, 0, 32, true, 400)).value();
            synchronized (sumGreedy) {
                solved[0]++;
                sumGreedy[0] += greedy / exact;
                sumBeam[0] += beam / exact;
                worstBeam[0] = Math.min(worstBeam[0], beam / exact);
                worstGreedy[0] = Math.min(worstGreedy[0], greedy / exact);
            }
        });
        System.out.printf("greedy  reaches %.2f%% of the optimum on average (worst %.2f%%)%n", 100 * sumGreedy[0] / solved[0], 100 * worstGreedy[0]);
        System.out.printf("beam32  reaches %.2f%% of the optimum on average (worst %.2f%%)%n", 100 * sumBeam[0] / solved[0], 100 * worstBeam[0]);
    }

    interface F { double of(Row r); }

    static void report(String label, List<Row> rows, F f) {
        double[] v = rows.stream().mapToDouble(f::of).sorted().toArray();
        double mean = 0;
        int wins = 0, ties = 0, losses = 0;
        for (double x : v) {
            mean += x;
            if (x > 1.0005) wins++; else if (x < 0.9995) losses++; else ties++;
        }
        mean /= v.length;
        System.out.printf("%-30s mean x%.3f  median x%.3f  min x%.3f  max x%.3f   win/tie/loss %d/%d/%d%n",
                label, mean, v[v.length / 2], v[0], v[v.length - 1], wins, ties, losses);
    }
}
