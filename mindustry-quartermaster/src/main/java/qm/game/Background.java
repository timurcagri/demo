package qm.game;

import arc.util.*;
import qm.plan.*;

import java.util.concurrent.*;

/** Makes plans on a thread of its own, so that the game goes on in the meantime. */
public final class Background implements Agent.Brain{
    /** Milliseconds without new plans after a failure. */
    private static final long REST = 10_000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(quiet("Quartermaster"));
    private final ExecutorService[] helpers;
    private Future<Plan> job;
    private long failed;

    /** @param helpers pools of the planner, closed together with this */
    public Background(ExecutorService... helpers){
        this.helpers = helpers;
    }

    /** Creates threads that do not keep the game from closing and that leave the processor to the game when it is short. */
    public static ThreadFactory quiet(String name){
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        };
    }

    @Override
    public void submit(Agent.Job work){
        job = worker.submit(work::run);
    }

    @Override
    public Plan poll(){
        if(job == null || !job.isDone()) return null;
        try{
            return job.get();
        }catch(CancellationException | InterruptedException e){
            return null;
        }catch(ExecutionException e){
            failed = System.currentTimeMillis();
            Log.err("Quartermaster could not make a plan and tries again in a moment", e.getCause());
            return null;
        }finally{
            job = null;
        }
    }

    @Override
    public boolean busy(){
        return job != null || System.currentTimeMillis() - failed < REST;
    }

    @Override
    public void close(){
        if(job != null) job.cancel(true);
        worker.shutdownNow();
        for(ExecutorService e : helpers) e.shutdownNow();
    }
}
