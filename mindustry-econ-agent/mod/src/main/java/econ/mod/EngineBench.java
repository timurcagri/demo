package econ.mod;

import econ.model.Res;
import econ.plan.Model;
import econ.plan.Planner;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static mindustry.Vars.*;

/**
 * Runs the planner and the baselines on a real Mindustry map under identical conditions and prints the
 * outcome. Usage: {@code EngineBench [map] [seconds] [copper] [beam]}.
 */
public final class EngineBench {

    /** {planner, greedy, naive, plannerPredictionAtT0} for one scenario, each strategy on a fresh copy of the map. */
    static double[] runScenario(String map, double seconds, int copper, int beam, boolean verbose) {
        double[] w = Model.effortWeights();
        List<Res> wanted = LiveAgent.DEFAULT_WANTED;
        int[] start = new int[Res.N];
        start[Res.COPPER.ordinal()] = copper;
        EngineAgent.PlannerStrategy ps = EngineAgent.planner(new Planner.Config(seconds, 0, beam, true, 400));
        List<EngineAgent.Strategy> strategies = List.of(ps, EngineAgent.greedy(), EngineAgent.naive());
        double[] out = new double[7];
        for (int i = 0; i < strategies.size(); i++) {
            EngineBoot.loadMap(map);
            EngineAgent a = EngineAgent.create(wanted, 8, w);
            EngineAgent.Result r = a.run(strategies.get(i), seconds, start);
            out[i] = r.value();
            out[4 + i] = timeToValue(r.curve(), THRESHOLD);
            if (verbose) System.out.printf(Locale.ROOT, "  %-12s value %8.0f builds %3d plan time %6.0f ms%n", r.strategy(), r.value(), r.builds(), r.planMillis());
        }
        out[3] = ps.firstPrediction;
        return out;
    }

    /** The "how fast" metric: game time at which the core first holds this much effort-weighted value. */
    static final double THRESHOLD = 4000;

    /** First time the sampled curve reaches {@code v}, linearly interpolated; NaN if it never does. */
    static double timeToValue(List<EngineAgent.Sample> curve, double v) {
        for (int i = 1; i < curve.size(); i++) {
            var a = curve.get(i - 1);
            var b = curve.get(i);
            if (b.value() >= v) return a.t() + (b.t() - a.t()) * (v - a.value()) / Math.max(1e-9, b.value() - a.value());
        }
        return Double.NaN;
    }

    /** Sweep: {@code EngineBench sweep [horizons,csv] [startCopper,csv] [maps,csv]}. */
    static void sweep(String[] args) {
        String[] maps = args.length > 3 ? args[3].split(",") : new String[] {"serpulo/groundZero", "serpulo/frozenForest"};
        double[] horizons = args.length > 1 ? java.util.Arrays.stream(args[1].split(",")).mapToDouble(Double::parseDouble).toArray() : new double[] {600, 1200};
        int[] coppers = args.length > 2 ? java.util.Arrays.stream(args[2].split(",")).mapToInt(Integer::parseInt).toArray() : new int[] {100, 200};
        System.out.printf("%-22s %6s %6s | %8s %8s %8s | %7s %7s | %7s | %s%n", "map", "T[s]", "cu0", "planner", "greedy", "naive", "p/greedy", "p/naive", "model%",
                "seconds to reach value " + (int) THRESHOLD + " (planner/greedy/naive)");
        for (String map : maps)
            for (double T : horizons)
                for (int cu : coppers) {
                    double[] r = runScenario(map, T, cu, 32, false);
                    System.out.printf(Locale.ROOT, "%-22s %6.0f %6d | %8.0f %8.0f %8.0f | %7.3f %7.3f | %+6.1f | %5.0f / %5.0f / %5.0f%n", map, T, cu, r[0], r[1], r[2],
                            r[0] / r[1], r[0] / r[2], 100 * (r[0] - r[3]) / r[3], r[4], r[5], r[6]);
                    System.out.flush();
                }
    }

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("sweep")) { sweep(args); return; }
        String map = args.length > 0 ? args[0] : "serpulo/groundZero";
        double seconds = args.length > 1 ? Double.parseDouble(args[1]) : 600;
        int copper = args.length > 2 ? Integer.parseInt(args[2]) : 200;
        int beam = args.length > 3 ? Integer.parseInt(args[3]) : 32;

        EngineBoot.loadMap(map);
        double[] w = Model.effortWeights();
        List<Res> wanted = LiveAgent.DEFAULT_WANTED;
        EngineAgent probe = EngineAgent.create(wanted, 8, w);
        System.out.println("map " + map + ", horizon " + seconds + " s, start copper " + copper + ", sites:");
        System.out.print(EngineAgent.describe(probe.layouts));

        int[] start = new int[Res.N];
        start[Res.COPPER.ordinal()] = copper;

        EngineAgent.PlannerStrategy ps = EngineAgent.planner(new Planner.Config(seconds, 0, beam, true, 400));
        List<EngineAgent.Strategy> strategies = List.of(ps, EngineAgent.greedy(), EngineAgent.naive());
        List<EngineAgent.Result> results = new ArrayList<>();
        for (EngineAgent.Strategy s : strategies) {
            EngineBoot.loadMap(map);
            EngineAgent a = EngineAgent.create(wanted, 8, w);
            long t0 = System.nanoTime();
            EngineAgent.Result r = a.run(s, seconds, start);
            results.add(r);
            System.out.printf(Locale.ROOT, "%-12s value %8.0f  builds %3d  decisions %3d  plan time %6.0f ms  wall %.1f s%n",
                    r.strategy(), r.value(), r.builds(), r.decisions(), r.planMillis(), (System.nanoTime() - t0) / 1e9);
        }
        System.out.println("\nvalue over time (every 60 s):");
        System.out.printf("%6s", "t");
        for (var r : results) System.out.printf(Locale.ROOT, " %12s", r.strategy());
        System.out.println();
        int rows = results.get(0).curve().size();
        for (int i = 0; i < rows; i++) {
            if (i % 6 != 0 && i != rows - 1) continue;
            System.out.printf(Locale.ROOT, "%6.0f", results.get(0).curve().get(i).t());
            for (var r : results) System.out.printf(Locale.ROOT, " %12.0f", r.curve().get(Math.min(i, r.curve().size() - 1)).value());
            System.out.println();
        }
        System.out.printf(Locale.ROOT, "model fidelity: planner predicted %.0f at t=0, engine delivered %.0f (%.1f%% error)%n",
                ps.firstPrediction, results.get(0).value(), 100 * (results.get(0).value() - ps.firstPrediction) / ps.firstPrediction);
        double base = results.get(1).value();
        System.out.printf(Locale.ROOT, "%nplanner / greedy = %.3f   planner / naive = %.3f%n", results.get(0).value() / base, results.get(0).value() / results.get(2).value());
    }
}
