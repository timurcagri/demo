package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.model.*;
import qm.plan.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Plans on a map without playing and prints the predicted course of the game. Arguments: map, radius, milliseconds, horizon, image. */
public final class PlanDemo{
    public static void main(String[] args){
        String map = args[0];
        int radius = Integer.parseInt(args[1]);
        long millis = Long.parseLong(args[2]);
        double horizon = Double.parseDouble(args[3]);
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            CoreBuild core = Team.sharded.core();
            int threads = Integer.getInteger("qm.threads", 4);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            Planner planner = new Planner(pool, threads);
            planner.verbose = true;
            planner.seed = Integer.getInteger("qm.seed", 1);
            planner.repeatable = Boolean.parseBoolean(System.getProperty("qm.repeatable", "true"));
            Play.ChargedBrain brain = new Play.ChargedBrain();
            Plan[] out = {null};
            Agent agent = new Agent(Team.sharded, Inspect.around(core, radius), brain, q -> out[0] = planner.plan(q.problem, (long)(millis * 4.0 / threads)));
            agent.horizon = horizon;
            agent.update();
            Plan p = out[0];
            Catalog cat = p.problem.cat;
            System.out.println(map + " stock " + Inspect.vec(cat, p.problem.stock) + " values " + Inspect.vec(cat, only(p.price, p.problem.oreTiles(), cat)));
            describe(p);
            if(args.length > 4) LayoutDemo.render(p.bp.layout, p.bp, cat, new File(args[4] + "-" + map.replace('/', '-') + ".png"));
            pool.shutdownNow();
        });
    }

    static double[] only(double[] v, int[] ore, Catalog cat){
        double[] r = v.clone();
        for(int i = 0; i < r.length; i++) if(ore[i] == 0 && cat.crafterFor(i) == null) r[i] = 0;
        return r;
    }

    static void describe(Plan p){
        Catalog cat = p.problem.cat;
        Economy eco = p.economy(p.start);
        StringBuilder sb = new StringBuilder();
        for(int c = 0; c < eco.tokens; c++) if(eco.tType[c] >= Economy.FAST_BELT) sb.append(" | ").append(eco.tMax[c]).append("x ").append(eco.describe(c));
        System.out.printf("variant %s value %.0f evaluations %d drills %d trees %d%s%n", p.bp.variant, p.value, p.evaluations, p.bp.drills.size(), p.bp.treeCount, sb);
        Map<String, Integer> kinds = new TreeMap<>();
        for(Blueprint.Drill d : p.bp.drills) kinds.merge(cat.items[d.item].name + " " + d.levels[d.levels.length - 1].name, 1, Integer::sum);
        System.out.println("  drills " + kinds);
        for(int n = 0; n < p.bp.waterNets; n++){
            StringBuilder w = new StringBuilder("  water net " + n + ":");
            for(Blueprint.Water o : p.bp.waters) if(o.net == n) w.append(' ').append(o.drills.length).append('/').append(o.parts.size()).append('(').append(o.parts.stream().filter(q -> q.block == cat.pump).count()).append(')');
            System.out.println(w + " drills/parts(pumps) per stage");
        }
        eco.simulate(p.seq, p.seq.length, null);
        String last = "";
        int run = 0;
        double from = 0;
        for(int i = 0; i <= p.steps.size(); i++){
            String d = i < p.steps.size() ? eco.describe(p.steps.get(i).token) : "";
            if(!d.equals(last)){
                if(run > 0) System.out.printf("  %6.1fs  %2dx %s%n", from, run, last);
                run = 0;
                if(i < p.steps.size()) from = p.steps.get(i).start;
                last = d;
            }
            run++;
        }
        System.out.println("  final stock " + Inspect.vec(cat, round(eco.stock())));
        System.out.println("  net income " + Inspect.vec(cat, eco.income()));
        System.out.println("  " + eco.audit());
        double h = p.problem.horizon, d = p.problem.impatience / h, sum = 0;
        StringBuilder w = new StringBuilder("  wealth over time:");
        for(double t = 2.5; t < h; t += 5){
            double v = eco.value(eco.stockAt(p.seq, t));
            sum += v * 5 * Math.exp(-d * t) * d;
            if((int)(t / 5) % 8 == 0) w.append(String.format(" %.0f:%.0f", t, v));
        }
        System.out.printf("%s | integrated again %.0f%n", w, sum);
        if(eco.imbalance() > 1) System.out.println("  MODEL ERROR: items created from nothing: " + eco.imbalance());
    }

    static double[] round(double[] v){
        double[] r = v.clone();
        for(int i = 0; i < r.length; i++) r[i] = Math.rint(r[i]);
        return r;
    }
}
