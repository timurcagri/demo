package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;
import java.util.concurrent.*;

/** Lets the agent play on a map in the real engine and compares the outcome with its own prediction. */
public final class Play{
    /** Plans on the calling thread and hands the result over after as many ticks as planning took. */
    static final class ChargedBrain implements Agent.Brain{
        private Plan plan;
        private long due;
        long tick;
        /** Wall clock seconds per second that the same work takes with all processors. */
        double slowdown = 1;

        @Override
        public void submit(Agent.Job job){
            long t0 = System.nanoTime();
            try{
                plan = job.run();
            }catch(InterruptedException e){
                throw new RuntimeException(e);
            }
            due = tick + (long)((System.nanoTime() - t0) / 1e9 * 60 / slowdown);
        }

        @Override
        public Plan poll(){
            if(plan == null || tick < due) return null;
            Plan p = plan;
            plan = null;
            return p;
        }

        @Override
        public boolean busy(){
            return plan != null;
        }
    }

    public static void main(String[] args){
        String map = args[0];
        int radius = Integer.parseInt(args[1]);
        long millis = Long.parseLong(args[2]);
        int seconds = Integer.parseInt(args[3]);
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            CoreBuild core = Team.sharded.core();
            //several runs can share the machine; each then gets one thread and proportionally more time
            int threads = Integer.getInteger("qm.threads", 4);
            double slowdown = 4.0 / threads;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            Planner planner = new Planner(pool, threads);
            planner.seed = Integer.getInteger("qm.seed", 1);
            planner.limitVariants = Integer.getInteger("qm.variants", 99);
            ChargedBrain brain = new ChargedBrain();
            brain.slowdown = slowdown;
            Agent agent = new Agent(Team.sharded, Inspect.around(core, radius), brain, p -> planner.plan(p, (long)(millis * slowdown)));
            agent.horizon = args.length > 4 ? Double.parseDouble(args[4]) : 600;
            Catalog cat = CatalogReader.read(Team.sharded, Vars.state.rules);
            int adopted = -1;
            Economy.Step[] pred = null;
            for(int t = 0; t <= seconds * 60; t++){
                brain.tick = t;
                agent.update();
                Headless.tick();
                if(adopted == -1 && agent.plan() != null){
                    adopted = t;
                    Plan p = agent.plan();
                    System.out.printf("plan after %.1fs: variant %s value %.0f steps %d evaluations %d%n", t / 60.0, p.bp.variant, p.value, p.steps.size(), p.evaluations);
                    pred = p.steps.toArray(new Economy.Step[0]);
                }
                if(t % (60 * Integer.getInteger("qm.every", 60)) == 0 && agent.plan() != null){
                    Plan p = agent.plan();
                    double at = (t - adopted) / 60.0;
                    int due = 0;
                    for(Economy.Step s : pred) if(s.finish <= at) due++;
                    Economy eco = p.economy(p.start);
                    double[] predicted = eco.stockAt(p.seq, at);
                    double[] real = cat.zero();
                    core = Team.sharded.core();
                    for(int i = 0; i < real.length; i++) real[i] = core.items.get(i);
                    if(args.length > 5) System.out.println("      " + agent.debug());
                    System.out.printf("%4ds steps %3d/%3d (due %3d) | real %s | predicted %s%n", t / 60, agent.completed, pred.length, due, Inspect.vec(cat, real), Inspect.vec(cat, PlanDemo.round(predicted)));
                }
            }
            if(Boolean.getBoolean("qm.show")) PlanDemo.describe(agent.plan());
            System.out.printf("unit: building %.1fs mining %.1fs mined %s%n", agent.drone().building / 60.0, agent.drone().mining / 60.0, Arrays.toString(Arrays.copyOf(agent.drone().mined, 10)));
            pool.shutdownNow();
        });
    }
}
