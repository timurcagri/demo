package econ.mod;

import econ.layout.Grid;
import econ.layout.SiteLayout;
import econ.model.Res;
import econ.plan.Model;
import econ.plan.Planner;

import mindustry.game.Team;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;


/**
 * Runs the economy agent for one team in a live game.
 *
 * <p>Threading: the map snapshot is read on the game thread; layout planning and every investment decision
 * run on a single daemon worker; the game thread only observes the core, issues build plans and polls. A
 * decision therefore never stalls a frame, and with pipelining the next decision is usually ready the moment
 * the current build finishes.
 */
public final class LiveAgent {
    public enum Phase { IDLE, PLANNING_LAYOUT, RUNNING, FAILED }

    /** Raw resources worth mining on Serpulo with drills only. Scrap needs separators, so it is left out. */
    public static final List<Res> DEFAULT_WANTED = List.of(Res.COPPER, Res.LEAD, Res.SAND, Res.COAL, Res.TITANIUM);

    private final Team team;
    private final List<Res> wanted;
    private final double lookahead;
    private final ExecutorService layoutExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "econ-layout");
        t.setDaemon(true);
        return t;
    });

    private volatile Phase phase = Phase.IDLE;
    private volatile String message = "idle";
    private Future<List<SiteLayout>> layoutJob;
    private EngineAgent agent;
    private EngineAgent.Driver driver;
    private double[] weights;
    private Planner.Config template = new Planner.Config(0, 120, 32, true, 400);
    private java.util.function.DoubleUnaryOperator horizonAt;
    private EngineAgent.Options options = EngineAgent.Options.DRILLS_ONLY;
    private EngineAgent.Latency latency = EngineAgent.Latency.THREAD;
    private EngineAgent.Template reserved;
    /** per-decision budget of the anytime planner in ms (0 = plain beam search from {@link #template}) and for the first decision. */
    private double anytimeMs = 0, anytimeFirstMs = 0;

    public LiveAgent(Team team, List<Res> wanted, double lookaheadSeconds) {
        this.team = team;
        this.wanted = wanted;
        this.lookahead = lookaheadSeconds;
    }

    public Phase phase() { return phase; }

    /** Overrides the planner settings and the planning horizon (default: rolling {@code now + lookahead}); the benchmark harness uses it. */
    public LiveAgent configure(Planner.Config template, java.util.function.DoubleUnaryOperator horizonAt) {
        this.template = template;
        this.horizonAt = horizonAt;
        return this;
    }

    /** Lets the agent also build smelter modules, titanium belts and the Foundation where the map allows. */
    public LiveAgent full(boolean on) {
        options = on ? EngineAgent.Options.FULL : EngineAgent.Options.DRILLS_ONLY;
        return this;
    }

    /** How planning time is charged to game time (default: a worker thread while the game keeps ticking, as in a live game). */
    public LiveAgent latency(EngineAgent.Latency l) { this.latency = l; return this; }

    /** Switches to the finite-compute planner: {@code ms} per decision (warm-started), {@code firstMs} for the first one. */
    public LiveAgent anytime(double ms, double firstMs) {
        this.anytimeMs = ms;
        this.anytimeFirstMs = firstMs;
        return this;
    }

    /** Game thread. Snapshots the map and starts planning; {@link #update} picks the result up. */
    public void start() {
        if (phase == Phase.PLANNING_LAYOUT || phase == Phase.RUNNING) return;
        if (team.core() == null) { phase = Phase.FAILED; message = "team has no core"; return; }
        weights = Model.effortWeights();
        Grid g = MindustryAdapter.readGrid(team);
        List<Res> w = wanted;
        double[] wt = weights;
        boolean raw = options.hubSmelter();
        reserved = raw ? EngineAgent.reserveTemplate(g, team, options.foundation()) : null;
        layoutJob = layoutExec.submit(() -> EngineAgent.planLayouts(g, w, 8, wt, raw));
        phase = Phase.PLANNING_LAYOUT;
        message = "planning drill lanes";
    }

    public void stop() {
        if (driver != null) driver.close();
        if (layoutJob != null) layoutJob.cancel(true);
        driver = null;
        agent = null;
        layoutJob = null;
        phase = Phase.IDLE;
        message = "stopped";
    }

    /** Seconds of simulated game time this agent has seen (accumulated from frame deltas while playing). */
    private double clock;

    /**
     * Game thread, once per frame while the game is playing.
     *
     * @param delta frame length in game ticks ({@code arc.util.Time.delta}); {@code state.tick} is not used
     *              because the engine derives it from wall-clock frame time, which a paused or headless host
     *              does not advance.
     */
    public void update(float delta) {
        clock += delta / 60.0;
        switch (phase) {
            case PLANNING_LAYOUT -> {
                if (!layoutJob.isDone()) return;
                try {
                    List<SiteLayout> layouts = layoutJob.get();
                    if (layouts.isEmpty()) { phase = Phase.FAILED; message = "no minable ore reachable from the core"; return; }
                    agent = EngineAgent.create(team, layouts, weights, options, reserved);
                    var horizon = horizonAt != null ? horizonAt : (java.util.function.DoubleUnaryOperator) (now -> now + lookahead);
                    EngineAgent.Strategy strategy = anytimeMs > 0
                            ? new EngineAgent.AnytimeStrategy(anytimeMs, anytimeFirstMs, template.tail())
                            : EngineAgent.planner(template);
                    driver = agent.new Driver(strategy, horizon, latency, true);
                    phase = Phase.RUNNING;
                    message = layouts.size() + " drill fields planned";
                } catch (Exception e) {
                    phase = Phase.FAILED;
                    message = String.valueOf(e.getCause() != null ? e.getCause() : e);
                }
            }
            case RUNNING -> {
                if (team.core() == null) { stop(); message = "core lost"; return; }
                driver.tick(clock);
            }
            default -> {}
        }
    }

    /** What the builder is working on right now ("DRILL 3"), or "" when idle; for on-screen display. */
    public String flight() { return driver == null ? "" : driver.flight(); }

    /** Completed builds so far. */
    public int builds() { return driver == null ? 0 : driver.builds; }

    /** Time-stamped log of completed builds (shared with the driver; read on the game thread). */
    public List<String> events() { return driver == null ? List.of() : driver.events; }

    public String status() {
        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "econ agent: %s (%s)", phase, message));
        if (phase == Phase.RUNNING) {
            sb.append(String.format(Locale.ROOT, "; builds %d, decisions %d, blocked sites %d, planner time %.1f s",
                    driver.builds, driver.decisions, driver.blockedSites, driver.planMillis / 1000));
            sb.append('\n').append(EngineAgent.describe(agent.layouts));
        }
        return sb.toString();
    }
}
