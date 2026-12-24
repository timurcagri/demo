package qm.bench;

import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;
import java.util.concurrent.*;

/** Measures only the schedule search: value reached on one fixed blueprint for different time budgets and seeds. */
public final class SchedBench{
    public static void main(String[] args){
        String map = args[0];
        int radius = Integer.parseInt(args[1]);
        double horizon = Double.parseDouble(args[2]);
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            CoreBuild core = Team.sharded.core();
            ExecutorService one = Executors.newFixedThreadPool(1);
            Planner planner = new Planner(one, 1);
            planner.limitVariants = 1;
            planner.repeatable = true;
            planner.seed = Integer.getInteger("qm.seed", 1);
            Play.ChargedBrain brain = new Play.ChargedBrain();
            Plan[] out = {null};
            Agent agent = new Agent(Team.sharded, Inspect.around(core, radius), brain, q -> out[0] = planner.plan(q.problem, 3000));
            agent.horizon = horizon;
            agent.update();
            Plan p = out[0];
            StringBuilder sb = new StringBuilder(String.format("%-22s %s tokens %d", map, p.bp.variant, p.economy(p.start).tokens));
            double top = 0;
            Scheduler.Result champion = null;
            for(int a = 3; a < args.length; a++){
                long ms = Long.parseLong(args[a]);
                double sum = 0, best = 0, evals = 0;
                int runs = 5;
                for(int k = 0; k < runs; k++){
                    Scheduler.Result r = new Scheduler(p.economy(p.start), 100 + k, new Clock(true)).optimize(null, Integer.MAX_VALUE, ms);
                    sum += r.value;
                    best = Math.max(best, r.value);
                    if(champion == null || r.value > champion.value) champion = r;
                    evals += r.evaluations;
                }
                top = Math.max(top, best);
                sb.append(String.format(" | %d ms: mean %.0f best %.0f (%.0f evals/ms)", ms, sum / runs, best, evals / runs / ms));
            }
            System.out.println(sb);
            if(Boolean.getBoolean("qm.show")){
                p.seq = champion.seq;
                p.value = champion.value;
                p.steps.clear();
                p.economy(p.start).simulate(p.seq, p.seq.length, p.steps);
                PlanDemo.describe(p);
                Economy eco = p.economy(p.start);
                for(int t = 60; t <= horizon; t += 60){
                    eco.horizon = t;
                    eco.simulate(p.seq, p.seq.length, null);
                    System.out.println("  t=" + t + " " + Inspect.vec(p.problem.cat, PlanDemo.round(eco.stock())) + " | income " + Inspect.vec(p.problem.cat, eco.income()));
                }
            }
            one.shutdownNow();
        });
    }
}
