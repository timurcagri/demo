package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.layout.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;

/** Runs layout search and scheduling on a map and prints the predicted course of the game. */
public final class PlanDemo{
    public static void main(String[] args){
        String map = args[0];
        int radius = Integer.parseInt(args[1]);
        long millis = Long.parseLong(args[2]);
        double horizon = Double.parseDouble(args[3]);
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            CoreBuild core = Team.sharded.core();
            Catalog cat = CatalogReader.read(Team.sharded, Vars.state.rules);
            Grid g = WorldScanner.scan(Team.sharded, Inspect.around(core, radius), core, null);
            int[] ore = Inspect.oreTiles(g, cat);
            double[] p = Prices.derive(cat, ore, null);
            double[] stock = cat.zero();
            Vars.content.items().each(i -> stock[i.id] = core.items.get(i));
            Catalog.Core coreSpec = cat.byName(cat.cores, core.block.name);
            Tech tech = new Tech(cat, ore, stock, null, coreSpec.unit);
            StringBuilder sb = new StringBuilder();
            for(var i : cat.items) if(tech.renewable[i.id]) sb.append(' ').append(i.name);
            System.out.println(map + " stock " + Inspect.vec(cat, stock) + " | renewable:" + sb);

            List<Catalog.Drill> allowed = new ArrayList<>();
            for(Catalog.Drill d : cat.drills) if(d.size == 2 && tech.affordable(d, stock)) allowed.add(d);
            Sites sites = new Sites(g, cat, allowed);
            LayoutSearch.Params prm = new LayoutSearch.Params();
            prm.price = p;
            prm.target = cat.zero();
            Arrays.fill(prm.target, 1e9);
            prm.target[cat.item("sand")] = 6;
            prm.capacity = 6.3;
            prm.iterations = 100000;
            prm.millis = millis;
            List<BlueprintBuilder.Side> sides = new ArrayList<>();
            for(int dir : new int[]{2, 3}){
                BlueprintBuilder.Side s = new BlueprintBuilder.Side(dir, 1, 2);
                if(BlueprintBuilder.sideUsable(g, s)) sides.add(s);
            }
            Layout base = new Layout(g, sites);
            BlueprintBuilder.reserve(base, sides);
            Layout l = new LayoutSearch(g, cat, sites, prm).run(base);
            Blueprint bp = new BlueprintBuilder(g, cat, tech, stock).build(l, sides, true);
            Economy.Start start = Economy.Start.fresh(bp, stock, coreSpec);
            for(int i = 0; i < stock.length; i++) start.byHand[i] = ore[i] > 0 && !Double.isNaN(coreSpec.unit.mineRate[i]);
            Economy eco = new Economy(bp, start, p, 0.2, horizon, 0.7 / horizon);
            System.out.printf("drills %d lines %d trees %d line slots %d core slots %d tokens %d%n", bp.drills.size(), bp.lineCount, bp.treeCount, bp.lineSlots.size(), bp.coreSlots.size(), eco.tokens);

            long t0 = System.nanoTime();
            Scheduler.Result r = new Scheduler(eco, 1).optimize(null, 1000000, System.currentTimeMillis() + millis);
            System.out.printf("schedule value %.0f (constructed %.0f) after %d evaluations, %.0f us each%n", r.value, r.constructed, r.evaluations, (System.nanoTime() - t0) / 1e3 / r.evaluations);
            List<Economy.Step> steps = new ArrayList<>();
            eco.simulate(r.seq, r.seq.length, steps);
            String last = "";
            int run = 0;
            double from = 0;
            for(int i = 0; i <= steps.size(); i++){
                String d = i < steps.size() ? eco.describe(steps.get(i).token) : "";
                if(!d.equals(last)){
                    if(run > 0) System.out.printf("  %6.1fs  %2dx %s%n", from, run, last);
                    run = 0;
                    if(i < steps.size()) from = steps.get(i).start;
                    last = d;
                }
                run++;
            }
            System.out.println("final stock " + Inspect.vec(cat, round(eco.stock())));
            System.out.println("net income " + Inspect.vec(cat, eco.income()));
        });
    }

    static double[] round(double[] v){
        double[] r = v.clone();
        for(int i = 0; i < r.length; i++) r[i] = Math.rint(r[i]);
        return r;
    }
}
