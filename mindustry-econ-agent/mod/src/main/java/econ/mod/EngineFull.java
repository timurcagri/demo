package econ.mod;

import econ.layout.Grid;
import econ.layout.SiteLayout;
import econ.model.Res;
import econ.plan.Model;
import mindustry.game.Team;

import java.util.List;
import java.util.Locale;

/**
 * The full-economy agent against the real engine: smelter module, titanium belts and Foundation upgrade, planned
 * under a finite compute budget, compared with the same layouts planned drills-only and with the greedy policy.
 * Usage: {@code EngineFull [map] [seconds] [cold|mid] [msPerDecision] [firstMs]}.
 */
public final class EngineFull {
    static int[] loadout(String kind) {
        int[] s = new int[Res.N];
        if (kind.equals("cold")) { s[Res.COPPER.ordinal()] = 200; return s; }
        s[Res.COPPER.ordinal()] = 1500; s[Res.LEAD.ordinal()] = 800; s[Res.GRAPHITE.ordinal()] = 200;
        s[Res.TITANIUM.ordinal()] = 150; s[Res.SILICON.ordinal()] = 150;
        return s;
    }

    record Variant(String name, EngineAgent.Options opts, boolean greedy) {}

    /** {value, predicted, builds...} per variant; prints a table row. */
    static double[] run(String map, double seconds, int[] start, Variant v, double ms, double firstMs, boolean verbose) {
        EngineBoot.loadMap(map);
        double[] w = Model.effortWeights();
        Grid g = MindustryAdapter.readGrid(Team.sharded);
        // every variant plans the same lanes (module cells reserved even when unused), so they differ only in what they may build
        EngineAgent.Template tpl = EngineAgent.reserveTemplate(g, Team.sharded, true);
        List<SiteLayout> layouts = EngineAgent.planLayouts(g, LiveAgent.DEFAULT_WANTED, 10, w, true);
        EngineAgent a = EngineAgent.create(Team.sharded, layouts, w, v.opts(), tpl);
        // diagnostic: -Decon.oracleSilicon=1.09 tells the model about silicon income the map provides, to separate model error from planner quality
        String oracle = System.getProperty("econ.oracleSilicon");
        if (oracle != null) a.model.background[Res.SILICON.ordinal()] = Double.parseDouble(oracle);
        EngineAgent.AnytimeStrategy any = new EngineAgent.AnytimeStrategy(ms, firstMs, 0);
        EngineAgent.Strategy strat = v.greedy() ? EngineAgent.greedy() : any;
        long t0 = System.nanoTime();
        EngineAgent.Result r = a.run(strat, seconds, start);
        double wall = (System.nanoTime() - t0) / 1e9;
        int[] k = r.byKind();
        double capped = 0;                                         // the same stock clipped at the shard's 4000 per item: what is worth if the Foundation's room is not counted
        int[] last = r.curve().get(r.curve().size() - 1).items();
        for (Res res : Res.values()) capped += w[res.ordinal()] * Math.min(4000, last[res.ordinal()]);
        System.out.printf(Locale.ROOT, "%-34s value %8.0f (shard-capped %8.0f)  predicted %8.0f | drills %2d upg %2d tibelt %d plant %d core %d | plan %6.0f ms, wall %.0f s%n",
                v.name(), r.value(), capped, any.firstPrediction, k[0], k[1], k[2], k[3], k[4], r.planMillis(), wall);
        double[] bg = a.model.background;
        StringBuilder bgs = new StringBuilder();
        for (Res res : Res.values()) if (bg[res.ordinal()] > 0) bgs.append(String.format(Locale.ROOT, " %s %.2f/s", res.id, bg[res.ordinal()]));
        if (bgs.length() > 0) System.out.println("  estimated background income:" + bgs);
        if (verbose) {
            System.out.print(EngineAgent.describe(layouts));
            System.out.println("  hub module template: " + (a.template != null) + ", core upgrade on the menu: " + a.model.coreUpgrade);
            for (String e : r.events()) System.out.println("    " + e);
            StringBuilder hdr = new StringBuilder(String.format("%6s", "t"));
            for (Res res : Res.values()) hdr.append(String.format(" %8s", res.id));
            System.out.println(hdr + "    value");
            for (var smp : r.curve()) {
                if (((int) smp.t()) % 200 != 0) continue;
                StringBuilder row = new StringBuilder(String.format("%6.0f", smp.t()));
                for (int it : smp.items()) row.append(String.format(" %8d", it));
                System.out.println(row + String.format(Locale.ROOT, " %8.0f", smp.value()));
            }
        }
        return new double[] {r.value(), any.firstPrediction};
    }

    /** {@code EngineFull sweep [seconds] [maps,csv]}: the value reached under each planning budget, with and without the extra actions. */
    static void sweep(String[] args) {
        double seconds = args.length > 1 ? Double.parseDouble(args[1]) : 3600;
        String[] maps = args.length > 2 ? args[2].split(",") : new String[] {"serpulo/facility32m", "serpulo/overgrowth", "serpulo/frontier"};
        int[] start = loadout("mid");
        Variant full = new Variant("full", EngineAgent.Options.FULL, false), plain = new Variant("plain", EngineAgent.Options.DRILLS_ONLY, false),
                greedy = new Variant("greedy", EngineAgent.Options.FULL, true), greedyPlain = new Variant("greedy-plain", EngineAgent.Options.DRILLS_ONLY, true);
        System.out.printf("engine, %.0f s, mid-game start; value = effort-weighted core stock at the end%n", seconds);
        System.out.printf("%-22s | %9s %9s %9s %9s | %9s %9s | %s%n", "map", "greedy", "any 5ms", "any 50ms", "any 250ms", "plain 50ms", "plain gr.", "model error at 50 ms");
        for (String map : maps) {
            double gr = run(map, seconds, start, greedy, 0, 0, false)[0];
            double a5 = run(map, seconds, start, full, 5, 0, false)[0];
            double[] a50 = run(map, seconds, start, full, 50, 2000, false);
            double a250 = run(map, seconds, start, full, 250, 2000, false)[0];
            double p50 = run(map, seconds, start, plain, 50, 2000, false)[0];
            double pg = run(map, seconds, start, greedyPlain, 0, 0, false)[0];
            System.out.printf(Locale.ROOT, "%-22s | %9.0f %9.0f %9.0f %9.0f | %9.0f %9.0f | %+.1f%%%n", map, gr, a5, a50[0], a250, p50, pg, 100 * (a50[0] - a50[1]) / a50[1]);
            System.out.flush();
        }
    }

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("sweep")) { sweep(args); return; }
        String map = args.length > 0 ? args[0] : "serpulo/facility32m";
        double seconds = args.length > 1 ? Double.parseDouble(args[1]) : 1800;
        String kind = args.length > 2 ? args[2] : "mid";
        double ms = args.length > 3 ? Double.parseDouble(args[3]) : 50;
        double firstMs = args.length > 4 ? Double.parseDouble(args[4]) : 2000;
        boolean verbose = args.length > 5;
        int[] start = loadout(kind);
        System.out.printf(Locale.ROOT, "map %s, %.0f s, %s start, anytime %.0f ms/decision (+%.0f ms first)%n", map, seconds, kind, ms, firstMs);
        Variant[] variants = {
                new Variant("full action set, anytime", EngineAgent.Options.FULL, false),
                new Variant("drills only, anytime", EngineAgent.Options.DRILLS_ONLY, false),
                new Variant("full action set, greedy ROI", EngineAgent.Options.FULL, true),
                new Variant("drills only, greedy ROI", EngineAgent.Options.DRILLS_ONLY, true)};
        for (Variant v : variants) run(map, seconds, start, v, ms, firstMs, verbose && v == variants[0]);
    }
}
