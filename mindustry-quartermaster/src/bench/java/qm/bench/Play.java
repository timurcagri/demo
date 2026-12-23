package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * Lets the agent play on a map in the real engine. Arguments: map, radius of the allowed zone, seconds. With -Dqm.open=true the
 * first plan is carried out without corrections, which shows how good the predictions of the model are.
 */
public final class Play{
    /** Plans on the calling thread and hands the result over after as many ticks as planning took. */
    static final class ChargedBrain implements Agent.Brain{
        private Plan plan;
        private long due;
        long tick;
        /** Wall clock seconds per second that the same work takes with all processors. */
        double slowdown = 1;
        double spent;

        @Override
        public void submit(Agent.Job job){
            long t0 = System.nanoTime();
            try{
                plan = job.run();
            }catch(InterruptedException e){
                throw new RuntimeException(e);
            }
            double took = (System.nanoTime() - t0) / 1e9 / slowdown;
            spent += took;
            due = tick + (long)(took * 60);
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
        int seconds = Integer.parseInt(args[2]);
        boolean open = Boolean.getBoolean("qm.open");
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            CoreBuild core = Team.sharded.core();
            //with a slowdown of 4, one thread stands in for four, so that several runs can share the machine
            int threads = Integer.getInteger("qm.threads", 4);
            double slowdown = Double.parseDouble(System.getProperty("qm.slowdown", "1"));
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            Planner planner = new Planner(pool, threads);
            planner.seed = Integer.getInteger("qm.seed", 1);
            planner.verbose = Boolean.getBoolean("qm.verbose");
            planner.limitVariants = Integer.getInteger("qm.variants", 99);
            ChargedBrain brain = new ChargedBrain();
            brain.slowdown = slowdown;
            Agent agent = new Agent(Team.sharded, Inspect.around(core, radius), brain, q -> {
                q.millis = (long)(q.millis * slowdown);
                return planner.answer(q);
            });
            agent.horizon = Double.parseDouble(System.getProperty("qm.horizon", "600"));
            agent.firstBudget = Double.parseDouble(System.getProperty("qm.first", open ? "3" : "1"));
            agent.pause = open ? 1e9 : Double.parseDouble(System.getProperty("qm.pause", "12"));
            agent.finish = Double.parseDouble(System.getProperty("qm.finish", "Infinity"));
            Catalog cat = CatalogReader.read(Team.sharded, Vars.state.rules);
            String prices = System.getProperty("qm.price", "");
            if(!prices.isEmpty()){
                agent.fixedPrices = cat.zero();
                Arrays.fill(agent.fixedPrices, Double.NaN);
                for(String s : prices.split(";")) agent.fixedPrices[Vars.content.item(s.split(":")[0]).id] = Double.parseDouble(s.split(":")[1]);
            }
            int every = Integer.getInteger("qm.every", 60);
            int[] now = {0};
            int size = core.block.size;
            if(Boolean.getBoolean("qm.log")) agent.log = s -> System.out.printf("%7.1fs %s%n", now[0] / 60.0, s);
            Customers customers = new Customers(System.getProperty("qm.demand", ""), core, agent);
            Events events = new Events(System.getProperty("qm.events", ""), agent, customers);
            Plan first = null;
            int from = 0;
            //the planner's objective, measured on what really happens
            double discount = 0.7 / seconds, average = 0;
            for(int t = 0; t <= seconds * 60; t++){
                brain.tick = now[0] = t;
                agent.update();
                Headless.tick();
                customers.update(t);
                events.update(t);
                if(agent.log != null) customers.inspect(t);
                if(first == null && agent.plan() != null){
                    from = t;
                    first = agent.plan();
                    System.out.printf("plan after %.1fs: variant %s value %.0f steps %d evaluations %d%n", t / 60.0, first.bp.variant, first.value, first.steps.size(), first.evaluations);
                }
                double[] real = null;
                if(t % 60 == 0){
                    real = cat.zero();
                    core = Team.sharded.core();
                    for(int i = 0; i < real.length; i++) real[i] = core.items.get(i);
                    if(first != null) average += Economy.worth(real, first.price, core.storageCapacity) * Math.exp(-discount * t / 60) * discount;
                    if(t == seconds * 60) System.out.printf("SCORE %.0f (time average %.0f, final %.0f)%n", average + Economy.worth(real, first.price, core.storageCapacity) * Math.exp(-discount * seconds), average, Economy.worth(real, first.price, core.storageCapacity));
                }
                if(t % (60 * every) == 0 && first != null){
                    if(Boolean.getBoolean("qm.debug")) System.out.println("      " + agent.debug());
                    String more;
                    if(open) more = "predicted " + Inspect.vec(cat, PlanDemo.round(first.economy(first.start).stockAt(first.seq, (t - from) / 60.0)));
                    else more = "income " + Inspect.vec(cat, agent.plan().economy(agent.plan().start).income(agent.state()));
                    System.out.printf("%5ds done %3d open %3d plans %d/%d failed %d worth %.0f | %s%s | %s%n", t / 60, agent.completed, agent.remaining(), agent.adopted, agent.rebuilt, agent.failed, Prices.worth(real, first.price), Inspect.vec(cat, real), core.block.size == size ? "" : " core " + core.block.name, more);
                    if(!customers.isEmpty()) System.out.println("       " + customers.report());
                }
            }
            if(Boolean.getBoolean("qm.maps")) customers.maps();
            if(Boolean.getBoolean("qm.show")) PlanDemo.describe(open ? first : agent.plan());
            if(System.getProperty("qm.image") != null) LayoutDemo.render(agent.plan().bp.layout, cat, new java.io.File(System.getProperty("qm.image") + "-" + map.replace('/', '-') + ".png"));
            System.out.printf("unit: building %.1fs mining %.1fs carrying %.1fs flushed %d mined %s | thinking %.1fs%n", agent.drone().building / 60.0, agent.drone().mining / 60.0, agent.drone().carrying / 60.0, agent.flushed, Arrays.toString(Arrays.copyOf(agent.drone().mined, 10)), brain.spent);
            if(events.outside + events.harmed > 0) System.out.println("RULES BROKEN: " + events.outside + " outside of the zone, " + events.harmed + " buildings of the player lost");
            pool.shutdownNow();
        });
    }
}
