package qm.bench;

import mindustry.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.plan.*;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The game for tests. It is started when it is needed for the first time and stays until the process ends; everything that
 * touches it has to happen on its thread.
 */
final class Engine{
    private static final BlockingQueue<FutureTask<Void>> jobs = new LinkedBlockingQueue<>();
    private static final CompletableFuture<Void> broken = new CompletableFuture<>();
    private static boolean started;

    private Engine(){}

    /** Runs something on the thread of the game, and fails like it does. */
    static synchronized void run(Headless.Body body) throws Throwable{
        if(!started){
            started = true;
            Headless.start(() -> {
                while(true) jobs.take().run();
            }, broken::completeExceptionally);
        }
        FutureTask<Void> job = new FutureTask<>(() -> {
            try{
                body.run();
            }catch(Exception | Error e){
                throw e;
            }catch(Throwable t){
                throw new RuntimeException(t);
            }
            return null;
        });
        jobs.add(job);
        try{
            while(!job.isDone()){
                try{
                    job.get(1, TimeUnit.SECONDS);
                }catch(TimeoutException e){
                    if(broken.isDone()) broken.join();
                }
            }
            job.get();
        }catch(ExecutionException e){
            throw e.getCause();
        }
    }

    /** Goes through random scenes on a map, or only through one of them, and fails if anything that was built does not work as planned. */
    static void scenes(String map, int seed, long only, int most, boolean research) throws Throwable{
        run(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            try{
                Stress s = new Stress(pool, only, only == -1 ? 0 : -1);
                s.research = research;
                s.run(map, seed, most, Long.MAX_VALUE);
                assertTrue(s.plans >= (only == -1 ? 6 : 1), "only " + s.plans + " plans");
                assertEquals(0, s.bad, () -> s.bad + " of " + s.plans + " plans have mistakes, for example\n" + s.example);
            }finally{
                pool.shutdownNow();
            }
        });
    }

    /** Makes everything unavailable except for these blocks and cores, as if nothing else had been researched. */
    static void only(Block... known){
        Vars.state.rules.bannedBlocks.clear();
        for(Block b : Vars.content.blocks()) if(!(b instanceof CoreBlock) && !Arrays.asList(known).contains(b)) Vars.state.rules.bannedBlocks.add(b);
    }

    interface Game{
        void run(Match m) throws Throwable;
    }

    /** Runs a game on the thread of the engine. The area is a square around the core with this radius. */
    static void play(String map, int radius, Game body) throws Throwable{
        run(() -> {
            Match m = new Match(map, radius);
            try{
                body.run(m);
            }finally{
                m.close();
            }
        });
    }

    /** A game in which an agent runs the economy of the player. Planning costs game time, but not the time that it really takes. */
    static final class Match{
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final Play.ChargedBrain brain = new Play.ChargedBrain();
        final Agents agents;
        Customers customers;
        private int ticks;

        Match(String map, int radius){
            Headless.loadMap(map, 1);
            Planner planner = new Planner(pool, 2);
            planner.seed = 1;
            planner.repeatable = true;
            agents = new Agents(team -> {
                Agent a = new Agent(team, Zone.ofWorld(), brain, q -> {
                    brain.nominal = q.millis / 1000.0;
                    return planner.answer(q);
                });
                //fewer plans than usual, to save time
                a.pause = 25;
                return a;
            });
            CoreBuild core = core();
            if(radius > 0) agent().zone.rect(core.tile.x - radius, core.tile.y - radius, core.tile.x + radius, core.tile.y + radius, true);
            customers = new Customers("", core, agent());
        }

        static CoreBuild core(){
            return Team.sharded.core();
        }

        Agent agent(){
            return agents.get(Team.sharded);
        }

        /** Lets time pass. */
        void play(double seconds){
            for(int end = ticks + (int)(seconds * 60); ticks < end; ticks++){
                brain.tick = ticks;
                agent().update();
                Headless.tick();
                customers.update(ticks);
            }
        }

        /** Items per second that the core gets from what the agent has built. */
        double income(){
            double sum = 0;
            for(double v : agent().income()) sum += Math.max(0, v);
            return sum;
        }

        /** What is in the core, in units of copper. */
        static double worth(){
            double sum = 0;
            for(var i : Vars.content.items()) sum += core().items.get(i) * (i == Items.copper || i == Items.lead ? 1 : i == Items.sand || i == Items.scrap || i == Items.coal ? 0.5 : 2);
            return sum;
        }

        void close(){
            agents.clear();
            pool.shutdownNow();
        }
    }
}
