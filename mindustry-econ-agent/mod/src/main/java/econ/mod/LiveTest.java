package econ.mod;

import econ.model.Res;
import mindustry.game.Team;

import java.util.Locale;

import static mindustry.Vars.*;

/**
 * Drives the real mod code path ({@link LiveAgent}: worker-thread planning, pipelining, build watching)
 * against the headless engine, paced at a fixed multiple of real time so planner latency costs what it
 * would in a game. {@code LiveTest [map] [seconds] [speed] [copper] [full]}; {@code full} starts from the mid-game
 * loadout of {@link EngineFull} and runs the full economy with the anytime planner (50 ms per decision).
 */
public final class LiveTest {
    public static void main(String[] args) throws Exception {
        String map = args.length > 0 ? args[0] : "serpulo/groundZero";
        double seconds = args.length > 1 ? Double.parseDouble(args[1]) : 300;
        double speed = args.length > 2 ? Double.parseDouble(args[2]) : 2;
        int copper = args.length > 3 ? Integer.parseInt(args[3]) : 200;
        EngineBoot.start();
        EngineBoot.loadMap(map);
        Team team = EngineBoot.team();
        var core = team.core();
        boolean full = args.length > 4 && args[4].equals("full");
        core.items.clear();
        if (full) {
            int[] start = EngineFull.loadout("mid");
            for (Res r : Res.values()) if (content.item(r.id) != null && start[r.ordinal()] > 0) core.items.add(content.item(r.id), start[r.ordinal()]);
        } else core.items.add(content.item(Res.COPPER.id), copper);

        // same planner settings and fixed horizon as EngineBench, so only the threading/latency differs
        final double horizon = seconds;
        LiveAgent agent = new LiveAgent(team, LiveAgent.DEFAULT_WANTED, 900)
                .configure(new econ.plan.Planner.Config(0, 0, 32, true, 400), now -> horizon);
        if (full) agent.full(true).anytime(50, 2000);
        agent.start();
        double[] w = econ.plan.Model.effortWeights();
        long wall0 = System.nanoTime();
        int ticks = (int) (seconds * 60);
        long nanosPerTick = (long) (1e9 / 60 / speed);
        int started = -1;
        for (int t = 0; t < ticks; t++) {
            long due = wall0 + (long) t * nanosPerTick;
            agent.update(arc.util.Time.delta);
            if (agent.phase() == LiveAgent.Phase.RUNNING && started < 0) started = t;
            logic.update();
            if (t % 3600 == 0) {
                double v = 0;
                for (Res r : Res.values()) { var it = content.item(r.id); if (it != null) v += w[r.ordinal()] * core.items.get(it); }
                System.out.printf(Locale.ROOT, "t=%4ds value %7.0f  %s%n", t / 60, v, agent.status().split("\n")[0]);
            }
            long sleep = due + nanosPerTick - System.nanoTime();
            if (sleep > 0) Thread.sleep(sleep / 1_000_000, (int) (sleep % 1_000_000));
        }
        double v = 0;
        for (Res r : Res.values()) { var it = content.item(r.id); if (it != null) v += w[r.ordinal()] * core.items.get(it); }
        System.out.printf(Locale.ROOT, "FINAL (%s, %.0f s at %.1fx real time, start copper %d): value %.0f%n", map, seconds, speed, copper, v);
        System.out.println(agent.status());
        agent.stop();
        System.exit(0);
    }
}
