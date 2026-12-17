package econ.mod;

import econ.layout.Grid;
import econ.layout.LanePlanner;
import econ.layout.LayoutValidator;
import econ.layout.SiteLayout;
import econ.model.Catalog;
import econ.model.Res;
import econ.plan.Action;
import econ.plan.Anytime;
import econ.plan.Model;
import econ.plan.Model.PlantSpec;
import econ.plan.Planner;
import econ.route.Router;
import econ.plan.Policies;
import econ.plan.State;
import mindustry.ai.types.BuilderAI;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.UnitTypes;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.DoubleUnaryOperator;

import static mindustry.Vars.*;

/**
 * Closed-loop economy agent running inside the real engine.
 *
 * <p>Every decision it (1) reads the real core inventory and real buildings into a planner {@link State},
 * (2) asks the {@link Strategy} for the next action, (3) waits until the real core can pay for it, then
 * (4) hands concrete {@link BuildPlan}s to a real alpha. Nothing here is simulated: costs, build times,
 * drill output and belt flow are the game's own.
 */
public final class EngineAgent {

    /** Chooses the next build; the three implementations below are what the benchmark compares. */
    public interface Strategy {
        String name();
        Action choose(Model m, State s, double horizon);
    }

    /** Planner strategy; remembers the value it predicted at its very first decision, to check model fidelity. */
    public static final class PlannerStrategy implements Strategy {
        private final Planner.Config template;
        public double firstPrediction = Double.NaN;
        public PlannerStrategy(Planner.Config template) { this.template = template; }
        public String name() { return "planner"; }
        public Action choose(Model m, State s, double horizon) {
            Planner.Config c = new Planner.Config(horizon, template.tail(), template.beam(), template.rollout(), template.maxDepth());
            var r = Planner.plan(m, s, c);
            if (Double.isNaN(firstPrediction)) firstPrediction = r.value();
            return r.steps().isEmpty() ? null : r.steps().get(0).action();
        }
    }

    public static PlannerStrategy planner(Planner.Config template) { return new PlannerStrategy(template); }

    /**
     * The finite-compute planner: {@link Anytime} under a per-decision wall-clock budget, warm-started from the
     * unexecuted rest of the previous plan. {@code firstMs} is spent on the very first decision, because early
     * mistakes cannot be undone later.
     */
    public static final class AnytimeStrategy implements Strategy {
        private final double ms, firstMs, tail;
        private java.util.List<Action> warm;
        private boolean first = true;
        public double firstPrediction = Double.NaN;
        public String lastTier = "";
        public AnytimeStrategy(double ms, double firstMs, double tail) { this.ms = ms; this.firstMs = firstMs; this.tail = tail; }
        public String name() { return "anytime-" + (int) ms + "ms"; }
        public synchronized Action choose(Model m, State s, double horizon) {
            Anytime.Result r = Anytime.plan(m, s, horizon, tail, Anytime.Budget.millis(first ? firstMs : ms), warm);
            first = false;
            if (Double.isNaN(firstPrediction)) firstPrediction = r.plan().value();
            lastTier = r.tier();
            java.util.List<Action> plan = Anytime.actions(r.plan());
            if (plan.isEmpty()) { warm = null; return null; }
            warm = new ArrayList<>(plan.subList(1, plan.size()));
            return plan.get(0);
        }
    }

    public static Strategy greedy() {
        return new Strategy() {
            public String name() { return "greedy-roi"; }
            public Action choose(Model m, State s, double horizon) {
                var steps = Planner.extract(Policies.greedyRoi(m, s, horizon));
                return steps.isEmpty() ? null : steps.get(0).action();
            }
        };
    }

    public static Strategy naive() {
        return new Strategy() {
            public String name() { return "naive-order"; }
            public Action choose(Model m, State s, double horizon) {
                List<Integer> order = new ArrayList<>();
                for (int i = 0; i < m.sites.length; i++) order.add(i);
                var steps = Planner.extract(Policies.scripted(m, s, horizon, order));
                return steps.isEmpty() ? null : steps.get(0).action();
            }
        };
    }

    // ------------------------------------------------------------------ setup

    public final Team team;
    public final List<SiteLayout> layouts;
    public final Model model;
    private final double[] weights;
    /** Hub smelter module position (null: none available), and the belt cells the Foundation will swallow. */
    public final Template template;
    private final List<int[]> ringBelts;

    public record Sample(double t, double value, int[] items) {}

    /** What beyond drills the agent may build in the engine. */
    public record Options(boolean hubSmelter, boolean foundation) {
        public static final Options DRILLS_ONLY = new Options(false, false);
        public static final Options FULL = new Options(true, true);
    }

    /** Bottom-left tiles of the hub smelter module: smelter (2x2), combustion generator, coal and sand unloaders. */
    public record Template(int[] smelter, int[] gen, int[] coal, int[] sand) {}

    public EngineAgent(Team team, List<SiteLayout> layouts, Model model, double[] weights) {
        this(team, layouts, model, weights, null, List.of());
    }

    private EngineAgent(Team team, List<SiteLayout> layouts, Model model, double[] weights, Template template, List<int[]> ringBelts) {
        this.team = team;
        this.layouts = layouts;
        this.model = model;
        this.weights = weights;
        this.template = template;
        this.ringBelts = ringBelts;
    }

    /**
     * Plans every drill field of a grid snapshot. Pure function of the snapshot (no engine access), so the
     * live mod runs it on a worker thread.
     */
    public static List<SiteLayout> planLayouts(Grid g, List<Res> wanted, int maxSites, double[] weights) {
        return planLayouts(g, wanted, maxSites, weights, false);
    }

    /** {@code rawCoal}: coal is delivered to the core as coal (a smelter module consumes it) instead of being pressed on the way. */
    public static List<SiteLayout> planLayouts(Grid g, List<Res> wanted, int maxSites, double[] weights, boolean rawCoal) {
        LanePlanner.Config cfg = new LanePlanner.Config();
        cfg.weights = weights;
        cfg.maxSites = maxSites;
        cfg.rawCoal = rawCoal;
        List<SiteLayout> layouts = new LanePlanner(g, cfg).plan(wanted);
        List<String> problems = LayoutValidator.validate(g, layouts);
        if (!problems.isEmpty()) throw new IllegalStateException("layout invalid: " + problems);
        return layouts;
    }

    /** Builds the planner model for planned layouts. Game thread only (reads the core). */
    public static EngineAgent create(Team team, List<SiteLayout> layouts, double[] weights) {
        return create(team, layouts, weights, Options.DRILLS_ONLY);
    }

    private static long key(int x, int y) { return ((long) x << 32) ^ (y & 0xffffffffL); }

    private static void addBox(Set<Long> out, int bx, int by, int size) {
        for (int i = 0; i < size; i++) for (int j = 0; j < size; j++) out.add(key(bx + i, by + j));
    }

    /** True when (x,y) is 4-adjacent to the box [x0..x1]x[y0..y1] (and outside it). */
    private static boolean touches(int x, int y, int x0, int y0, int x1, int y1) {
        boolean inside = x >= x0 && x <= x1 && y >= y0 && y <= y1;
        if (inside) return false;
        int dx = x < x0 ? x0 - x : Math.max(0, x - x1), dy = y < y0 ? y0 - y : Math.max(0, y - y1);
        return dx + dy == 1;
    }

    /**
     * Finds a free side of the core for the E6 module. With a Foundation planned, the module must stay clear
     * of its larger footprint (it grows one tile west/south and two east/north) and remain adjacent to both.
     */
    static Template findTemplate(Team team, List<SiteLayout> layouts, boolean foundation) {
        Set<Long> belts = new HashSet<>(), solids = new HashSet<>();
        for (SiteLayout l : layouts) {
            for (Router.Cell c : l.belts) belts.add(key(c.x(), c.y()));
            for (SiteLayout.Slot sl : l.slots) addBox(solids, sl.bx(), sl.by(), 2);
            if (l.press != null) addBox(solids, l.press[0], l.press[1], 2);
        }
        return pick(team, belts, solids, foundation);
    }

    /**
     * Picks the module's side before any lane is planned and marks its cells, and the cells next to its
     * unloaders (which would push coal and sand into any belt there), as blocked in {@code g}, so the lane
     * planner routes around it. Costs the lanes some of the core's perimeter entrances. Returns null if no side fits.
     */
    public static Template reserveTemplate(Grid g, Team team, boolean foundation) {
        Template t = pick(team, Set.of(), Set.of(), foundation);
        if (t == null) return null;
        Set<Long> cells = new HashSet<>();
        addBox(cells, t.smelter()[0], t.smelter()[1], 2);
        for (int[] c : new int[][] {t.gen(), t.coal(), t.sand()}) cells.add(key(c[0], c[1]));
        Set<Long> block = new HashSet<>(cells);
        for (int[] u : new int[][] {t.coal(), t.sand()})
            for (int d = 0; d < 4; d++) block.add(key(u[0] + Grid.DX[d], u[1] + Grid.DY[d]));
        for (long c : block) {
            int x = (int) (c >> 32), y = (int) c;
            if (g.in(x, y) && !g.isCore(x, y)) g.kind[g.idx(x, y)] = Grid.Kind.BLOCKED;
        }
        return t;
    }

    private static Template pick(Team team, Set<Long> belts, Set<Long> solids, boolean foundation) {
        CoreBuild core = team.core();
        if (core.block.size != 3) return null;
        int cx = core.tileX(), cy = core.tileY();
        for (int rot : new int[] {2, 3, 0, 1}) {
            int[] smelter = Plants.place(cx, cy, 2, 1, 2, rot), coal = Plants.place(cx, cy, 2, 0, 1, rot),
                    sand = Plants.place(cx, cy, 1, 2, 1, rot), gen = Plants.place(cx, cy, 3, 0, 1, rot);
            if (!Build.validPlace(Blocks.siliconSmelter, team, smelter[0], smelter[1], 0)
                    || !Build.validPlace(Blocks.combustionGenerator, team, gen[0], gen[1], 0)
                    || !Build.validPlace(Blocks.unloader, team, coal[0], coal[1], 0)
                    || !Build.validPlace(Blocks.unloader, team, sand[0], sand[1], 0)) continue;
            Set<Long> cells = new HashSet<>();
            addBox(cells, smelter[0], smelter[1], 2);
            cells.add(key(gen[0], gen[1])); cells.add(key(coal[0], coal[1])); cells.add(key(sand[0], sand[1]));
            boolean clash = false;
            for (long c : cells) if (belts.contains(c) || solids.contains(c)) clash = true;
            // an unloader would push coal / sand into any belt or drill next to it
            for (int[] u : new int[][] {coal, sand})
                for (int d = 0; d < 4; d++) {
                    long nb = key(u[0] + Grid.DX[d], u[1] + Grid.DY[d]);
                    if (belts.contains(nb) || solids.contains(nb)) clash = true;
                }
            int x0 = cx - 1, y0 = cy - 1;
            for (int[] box : foundation ? new int[][] {{x0, y0, cx + 1, cy + 1}, {x0, y0, cx + 2, cy + 2}} : new int[][] {{x0, y0, cx + 1, cy + 1}}) {
                for (int[] u : new int[][] {coal, sand}) if (!touches(u[0], u[1], box[0], box[1], box[2], box[3])) clash = true;
                boolean smelterTouches = false;
                for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) smelterTouches |= touches(smelter[0] + i, smelter[1] + j, box[0], box[1], box[2], box[3]);
                if (!smelterTouches) clash = true;
                if (foundation && box[2] == cx + 2)
                    for (long c : cells) {
                        int x = (int) (c >> 32), y = (int) c;
                        if (x >= box[0] && x <= box[2] && y >= box[1] && y <= box[3]) clash = true;
                    }
            }
            if (!clash) return new Template(smelter, gen, coal, sand);
        }
        return null;
    }

    /**
     * Belt cells inside the Foundation footprint (they must be removed before the upgrade), or null when the
     * upgrade cannot be done: a drill or press stands there, or the terrain does not allow building.
     */
    static List<int[]> foundationRing(Team team, List<SiteLayout> layouts) {
        CoreBuild core = team.core();
        if (core.block.size != 3 || !(core.block == Blocks.coreShard)) return null;
        int cx = core.tileX(), cy = core.tileY();
        Set<Long> belts = new HashSet<>(), solids = new HashSet<>();
        List<int[]> ring = new ArrayList<>();
        for (SiteLayout l : layouts) {
            for (Router.Cell c : l.belts) belts.add(key(c.x(), c.y()));
            for (SiteLayout.Slot sl : l.slots) addBox(solids, sl.bx(), sl.by(), 2);
            if (l.press != null) addBox(solids, l.press[0], l.press[1], 2);
        }
        for (int x = cx - 1; x <= cx + 2; x++)
            for (int y = cy - 1; y <= cy + 2; y++) {
                if (x <= cx + 1 && y <= cy + 1) continue;               // the shard itself
                if (solids.contains(key(x, y))) return null;
                if (belts.contains(key(x, y))) { ring.add(new int[] {x, y}); continue; }
                if (!Build.validPlace(Blocks.conveyor, team, x, y, 0)) return null;
            }
        return ring;
    }

    public static EngineAgent create(Team team, List<SiteLayout> layouts, double[] weights, Options opts) {
        return create(team, layouts, weights, opts, null);
    }

    /** {@code reserved}: the module position picked by {@link #reserveTemplate} before the lanes were planned (else one is searched for afterwards). */
    public static EngineAgent create(Team team, List<SiteLayout> layouts, double[] weights, Options opts, Template reserved) {
        CoreBuild core = team.core();
        econ.plan.Site[] sites = new econ.plan.Site[layouts.size()];
        for (int i = 0; i < sites.length; i++) {
            SiteLayout l = layouts.get(i);
            SiteLayout.Slot s0 = l.slots.get(0);
            double dist = Math.hypot(s0.bx() - core.tileX(), s0.by() - core.tileY());
            sites[i] = l.toSite(dist);
        }
        List<int[]> ring = opts.foundation() ? foundationRing(team, layouts) : null;
        Template tpl = !opts.hubSmelter() ? null : reserved != null ? reserved : findTemplate(team, layouts, ring != null);
        PlantSpec[] specs = tpl == null ? new PlantSpec[0] : new PlantSpec[] {new PlantSpec(Catalog.SMELTER_HUB, new int[0], 1)};
        Model m = new Model(sites, specs, ring != null, weights, core.storageCapacity, UnitTypes.alpha.buildSpeed, Catalog.Calibration.DEFAULT);
        return new EngineAgent(team, layouts, m, weights, tpl, ring == null ? List.of() : ring);
    }

    /** Reads the loaded map, plans every drill field once, and builds the planner model. */
    public static EngineAgent create(List<Res> wanted, int maxSites, double[] weights) {
        Grid g = MindustryAdapter.readGrid(Team.sharded);
        return create(Team.sharded, planLayouts(g, wanted, maxSites, weights), weights);
    }

    // ------------------------------------------------------------------ observation

    private int builtSlots(int site) {
        SiteLayout l = layouts.get(site);
        int n = 0;
        for (SiteLayout.Slot s : l.slots) {
            if (drillAt(s) != null) n++; else break;
        }
        return n;
    }

    private mindustry.world.Block drillAt(SiteLayout.Slot s) {
        BuildPlan mech = MindustryAdapter.drillPlan(s.bx(), s.by(), false);
        Tile t = world.tile(mech.x, mech.y);
        if (t == null || t.build == null || t.team() != team || t.build instanceof ConstructBuild) return null;
        return t.block() == Blocks.mechanicalDrill || t.block() == Blocks.pneumaticDrill ? t.block() : null;
    }

    private State observe(double now) {
        CoreBuild core = team.core();
        double[] stock = new double[Res.N];
        for (Res r : Res.values()) {
            var item = content.item(r.id);
            if (item != null) stock[r.ordinal()] = core.items.get(item);
        }
        int[] n = new int[layouts.size()], p = new int[layouts.size()];
        for (int i = 0; i < layouts.size(); i++) {
            n[i] = builtSlots(i);
            for (int k = 0; k < n[i]; k++) if (drillAt(layouts.get(i).slots.get(k)) == Blocks.pneumaticDrill) p[i]++;
        }
        int[] belt = new int[layouts.size()];
        for (int i = 0; i < belt.length; i++) belt[i] = titaniumBelt(i, n[i]) ? 1 : 0;
        int[] plant = new int[model.plants.length];
        if (template != null && plant.length > 0) plant[0] = templateBuilt() ? 1 : 0;
        return model.initial(stock, n, p, belt, plant, core.block == Blocks.coreFoundation ? 1 : 0, now);
    }

    /** True when every plain conveyor the first {@code built} slots need is a titanium one. */
    private boolean titaniumBelt(int site, int built) {
        if (built == 0) return false;
        SiteLayout l = layouts.get(site);
        int need = l.slots.get(built - 1).beltsNeeded();
        boolean any = false;
        for (int i = 0; i < need; i++) {
            Router.Cell c = l.belts.get(i);
            if (c.kind() != Grid.Kind.CONVEYOR) continue;
            any = true;
            Tile ct = world.tile(c.x(), c.y());
            if (ct.block() != Blocks.titaniumConveyor || ct.team() != team) return false;
        }
        return any;
    }

    private boolean blockBuilt(Block b, int[] bl) {
        Tile t = world.tile(bl[0] + (b.size == 1 ? 0 : -b.sizeOffset), bl[1] + (b.size == 1 ? 0 : -b.sizeOffset));
        return t != null && t.block() == b && t.build != null && t.team() == team && !(t.build instanceof ConstructBuild);
    }

    private boolean templateBuilt() {
        return blockBuilt(Blocks.siliconSmelter, template.smelter()) && blockBuilt(Blocks.combustionGenerator, template.gen())
                && blockBuilt(Blocks.unloader, template.coal()) && blockBuilt(Blocks.unloader, template.sand());
    }

    /** True when a plan has been carried out: a block stands there, or (for removals) the tile is empty. */
    private boolean done(BuildPlan p) {
        if (!p.breaking) return MindustryAdapter.built(p, team);
        Tile t = world.tile(p.x, p.y);
        return t == null || t.block() == Blocks.air || t.block() instanceof mindustry.world.blocks.storage.CoreBlock;
    }

    // ------------------------------------------------------------------ execution

    private List<BuildPlan> plansFor(State s, Action a) {
        List<BuildPlan> plans = new ArrayList<>();
        switch (a.kind()) {
            case DRILL -> {
                SiteLayout l = layouts.get(a.site());
                int k = s.n[a.site()];
                SiteLayout.Slot slot = l.slots.get(k);
                if (k == 0 && l.press != null) plans.add(MindustryAdapter.pressPlan(l.press[0], l.press[1]));
                for (BuildPlan b : MindustryAdapter.beltPlans(l, 0, slot.beltsNeeded(), team))
                    plans.add(s.belt[a.site()] == 1 && b.block == Blocks.conveyor ? new BuildPlan(b.x, b.y, b.rotation, Blocks.titaniumConveyor) : b);
                plans.add(MindustryAdapter.drillPlan(slot.bx(), slot.by(), !model.sites[a.site()].mechOk));
            }
            case UPGRADE -> {
                SiteLayout l = layouts.get(a.site());
                int best = -1;
                for (int k = 0; k < s.n[a.site()]; k++) {
                    SiteLayout.Slot slot = l.slots.get(k);
                    if (drillAt(slot) != Blocks.mechanicalDrill) continue;
                    if (best < 0 || slot.ore() > l.slots.get(best).ore()) best = k;
                }
                if (best >= 0) plans.add(MindustryAdapter.drillPlan(l.slots.get(best).bx(), l.slots.get(best).by(), true));
            }
            case TIBELT -> {
                SiteLayout l = layouts.get(a.site());
                int need = l.slots.get(s.n[a.site()] - 1).beltsNeeded();
                for (int i = 0; i < need; i++) {
                    Router.Cell c = l.belts.get(i);
                    if (c.kind() != Grid.Kind.CONVEYOR) continue;
                    BuildPlan p = new BuildPlan(c.x(), c.y(), c.rot(), Blocks.titaniumConveyor);
                    if (!MindustryAdapter.built(p, team)) plans.add(p);
                }
            }
            case PLANT -> {
                plans.add(Plants.plan(Blocks.siliconSmelter, template.smelter(), null));
                plans.add(Plants.plan(Blocks.combustionGenerator, template.gen(), null));
                plans.add(Plants.plan(Blocks.unloader, template.coal(), Items.coal));
                plans.add(Plants.plan(Blocks.unloader, template.sand(), Items.sand));
            }
            case COREUP -> {
                for (int[] c : ringBelts) if (world.tile(c[0], c[1]).block() != Blocks.air) plans.add(new BuildPlan(c[0], c[1]));
                CoreBuild core = team.core();
                plans.add(new BuildPlan(core.tileX(), core.tileY(), 0, Blocks.coreFoundation));
            }
        }
        return plans;
    }

    private boolean affordable(State s, Action a) {
        int[] c = new int[Res.N];
        model.cost(s, a, c);
        CoreBuild core = team.core();
        for (Res r : Res.values()) {
            var item = content.item(r.id);
            if (item != null && c[r.ordinal()] > 0 && core.items.get(item) < c[r.ordinal()]) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ main loop

    public record Result(String strategy, double value, double income, int builds, List<Sample> curve, double planMillis, int decisions,
                         int[] byKind, List<String> events) {}

    private double valueNow() {
        CoreBuild core = team.core();
        double v = 0;
        for (Res r : Res.values()) {
            var item = content.item(r.id);
            if (item != null) v += weights[r.ordinal()] * core.items.get(item);
        }
        return v;
    }

    /** How planning time is charged to game time. */
    public enum Latency {
        /** planning is free (decision lands the instant it is asked for): the idealised benchmark. */
        NONE,
        /** planning runs inline but its measured wall-clock time is charged as game time, as in a live game. */
        EMULATED,
        /** planning runs on a worker thread; the game keeps ticking (the real mod). */
        THREAD
    }

    /**
     * The closed-loop controller, advanced by {@link #tick}. It owns one alpha with {@link BuilderAI}, asks
     * the strategy for the next build, waits until the real core can pay, issues the build plans and watches
     * them complete. When {@code pipeline} is on it starts planning the <em>next</em> build from the
     * predicted post-build state while the current one is under construction, so the builder never waits on
     * the planner.
     */
    public final class Driver {
        private static final double POLL = 0.1;          // seconds between controller checks
        private static final double STALE = 20;          // a held, still-unaffordable decision is re-planned after this
        private final Strategy strategy;
        private final DoubleUnaryOperator horizonAt;
        private final Latency latency;
        private final boolean pipeline;
        private final ExecutorService exec;
        private Unit builder;

        private final List<BuildPlan> inFlight = new ArrayList<>();
        private int flightSite = -1, flightSlot = -1;
        private Action.Kind flightKind = Action.Kind.DRILL;
        /** drills finished but not yet delivering: {site, slot, finishTime}. The observed stock lacks what they will still take to arrive. */
        private final List<double[]> recent = new ArrayList<>();
        private double flightSince, flightEta;
        private State predicted;                         // state once the in-flight build completes

        private Future<Action> job;
        private boolean haveResult;
        private Action result;
        private double resultAt;
        private boolean resultFromPredicted;

        // online estimate of income the model does not know about (see Model.background)
        private double bgT = -1;
        private final double[] bgStock = new double[Res.N], bgStruct = new double[Res.N], bgSpent = new double[Res.N];

        private Action pending;
        private double pendingSince, nextAsk, nextPoll;
        private boolean predictedPlanned;

        /** What the builder is working on right now ("DRILL 3"), or "" when idle; for display. */
        public synchronized String flight() { return inFlight.isEmpty() ? "" : flightKind + " " + flightSite; }

        public int builds, decisions, blockedSites;
        /** completed builds per {@link Action.Kind}, and a time-stamped log of them. */
        public final int[] byKind = new int[Action.Kind.values().length];
        public final List<String> events = new ArrayList<>();
        public double planMillis;

        public Driver(Strategy strategy, DoubleUnaryOperator horizonAt, Latency latency, boolean pipeline) {
            this.strategy = strategy;
            this.horizonAt = horizonAt;
            this.latency = latency;
            this.pipeline = pipeline;
            this.exec = latency == Latency.THREAD
                    ? Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "econ-planner"); t.setDaemon(true); return t; })
                    : null;
        }

        public void close() { if (exec != null) exec.shutdownNow(); }

        private void ensureBuilder() {
            CoreBuild core = team.core();
            if (core == null) return;
            boolean wrongKind = builder != null && builder.isAdded() && builder.type != ((mindustry.world.blocks.storage.CoreBlock) core.block).unitType;
            if (wrongKind) builder.remove();                  // the Foundation's builder is faster: swap alpha for beta
            if (builder == null || builder.dead() || !builder.isAdded() || wrongKind) {
                builder = ((mindustry.world.blocks.storage.CoreBlock) core.block).unitType.spawn(team, core.x, core.y);
                builder.controller(new BuilderAI());
                inFlight.clear();                         // plans died with the old unit
                flightSite = -1; flightSlot = -1;
            }
        }

        /**
         * Income of a resource no modelled structure produces is, by elimination, someone else's: compare the
         * stock now with the stock at the last quiet moment (nothing under construction, so every payment has
         * landed), add back what we spent, and divide by the time. Only for resources with no modelled producer
         * at either end of the window and not near the core cap; 60 s minimum so integer rounding stays small.
         */
        private void estimateBackground(State s, double now) {
            double cap = model.capOf(s);
            if (bgT >= 0 && now - bgT >= 60) {
                for (int r = 0; r < Res.N; r++) {
                    double structural = s.rate[r] - model.background[r];
                    if (structural > 1e-9 || bgStruct[r] > 1e-9 || s.stock[r] > 0.9 * cap || bgStock[r] > 0.9 * cap) continue;
                    double est = Math.max(0, (s.stock[r] - bgStock[r] + bgSpent[r]) / (now - bgT));
                    if (est < 0.03) est = 0;                   // rounding noise
                    double avg = model.background[r] == 0 ? est : 0.5 * model.background[r] + 0.5 * est;
                    model.background[r] = avg < 0.03 ? 0 : avg;
                }
            }
            if (bgT < 0 || now - bgT >= 60) {
                bgT = now;
                for (int r = 0; r < Res.N; r++) { bgStock[r] = s.stock[r]; bgStruct[r] = s.rate[r] - model.background[r]; bgSpent[r] = 0; }
            }
        }

        /** Books the production the model expects but the core has not received yet (see {@code Site.latency}). */
        private void applyRecent(State s, double now) {
            recent.removeIf(r -> now >= r[2] + model.sites[(int) r[0]].latency((int) r[1], s.belt[(int) r[0]]));
            for (double[] r : recent) {
                int i = (int) r[0], k = (int) r[1];
                econ.plan.Site site = model.sites[i];
                if (k >= s.n[i]) continue;
                int p = Math.min(s.p[i], k + 1), p0 = Math.min(p, k);
                double gain = site.output(k + 1, p) - site.output(k, p0);
                s.stock[site.delivers().ordinal()] -= gain * (r[2] + site.latency(k, s.belt[i]) - now);
            }
        }

        private void submit(State s, double now, boolean fromPredicted) {
            double horizon = horizonAt.applyAsDouble(now);
            decisions++;
            if (exec != null) {
                long t0 = System.nanoTime();
                job = exec.submit(() -> {
                    Action a = strategy.choose(model, s, horizon);
                    synchronized (Driver.this) { planMillis += (System.nanoTime() - t0) / 1e6; }
                    return a;
                });
            } else {
                long t0 = System.nanoTime();
                result = strategy.choose(model, s, horizon);
                double ms = (System.nanoTime() - t0) / 1e6;
                planMillis += ms;
                haveResult = true;
                resultAt = now + (latency == Latency.EMULATED ? ms / 1000.0 : 0);
            }
            resultFromPredicted = fromPredicted;
        }

        private void collect(double now) {
            if (job != null && job.isDone()) {
                try { result = job.get(); } catch (Exception e) { result = null; }
                job = null;
                haveResult = true;
                resultAt = now;
            }
        }

        /** Advance the controller to game time {@code now} (seconds). Cheap; call every game tick. */
        public void tick(double now) {
            if (now < nextPoll || team.core() == null) return;
            nextPoll = now + POLL;
            if (builder == null) ensureBuilder();
            int[] scratch = new int[Res.N];

            if (!inFlight.isEmpty()) {
                boolean busy = false;
                for (BuildPlan p : inFlight) if (!done(p)) { busy = true; break; }
                if (!busy) {
                    if (flightSlot >= 0) recent.add(new double[] {flightSite, flightSlot, now});
                    byKind[flightKind.ordinal()]++;
                    events.add(String.format(Locale.ROOT, "%7.1f s  %-6s %d", now, flightKind, flightSite));
                    inFlight.clear(); builds++; flightSite = -1; flightSlot = -1; predicted = null;
                } else if (now - flightSince > 2 * flightEta + 45) {
                    // never finished: tile occupied, unreachable, ... give this site up and re-plan
                    events.add(String.format(Locale.ROOT, "%7.1f s  GAVE UP on %s %d (not finished after %.0f s)", now, flightKind, flightSite, now - flightSince));
                    switch (flightKind) {
                        case PLANT -> model.blockedPlant[flightSite] = true;
                        case COREUP -> model.blockedCore = true;
                        default -> model.blocked[flightSite] = true;
                    }
                    blockedSites++;
                    builder.clearBuilding();
                    inFlight.clear(); flightSite = -1; flightSlot = -1; predicted = null; pending = null;
                    if (job != null) { job.cancel(true); job = null; }
                    haveResult = false; result = null;
                }
            }
            ensureBuilder();                                  // after the completion check: the Foundation swap replaces the builder
            boolean idle = inFlight.isEmpty();
            collect(now);

            // an answer computed from a predicted state is only meaningful if that build actually went as predicted
            if (haveResult && now >= resultAt && pending == null) {
                pending = result; pendingSince = now;
                haveResult = false; result = null;
                if (pending == null) nextAsk = now + 5;       // nothing worth building: look again in 5 s
            }
            if (pending != null && now - pendingSince > STALE) pending = null;

            if (idle) {
                State s = observe(now);
                estimateBackground(s, now);
                applyRecent(s, now);
                if (pending != null) {
                    if (!model.legal(s, pending)) pending = null;
                    else if (affordable(s, pending)) {
                        List<BuildPlan> plans = plansFor(s, pending);
                        if (!plans.isEmpty()) {
                            for (BuildPlan p : plans) builder.addBuild(p);
                            inFlight.addAll(plans);
                            flightSite = pending.index();
                            flightKind = pending.kind();
                            flightSlot = pending.kind() == Action.Kind.DRILL ? s.n[pending.site()] : -1;
                            flightSince = now;
                            flightEta = model.cost(s, pending, scratch);
                            for (int r = 0; r < Res.N; r++) bgSpent[r] += scratch[r];
                            predicted = pipeline ? model.step(s, pending, Double.MAX_VALUE, scratch) : null;
                            predictedPlanned = false;
                        }
                        pending = null;
                    }
                }
                if (pending == null && job == null && !haveResult && now >= nextAsk) {
                    submit(s, now, false);
                    if (haveResult && now >= resultAt) nextPoll = now;   // inline answer is ready: act on it next tick
                }
            } else if (pipeline && predicted != null && !predictedPlanned && job == null && !haveResult && pending == null && now >= nextAsk) {
                predictedPlanned = true;
                submit(predicted, now, true);
            }
        }
    }

    /** Plays {@code seconds} of game time under {@code strategy} and reports the outcome. */
    public Result run(Strategy strategy, double seconds, int[] startItems) {
        return run(strategy, seconds, startItems, Latency.NONE, false);
    }

    public Result run(Strategy strategy, double seconds, int[] startItems, Latency latency, boolean pipeline) {
        CoreBuild core = team.core();
        core.items.clear();
        for (Res r : Res.values()) {
            var item = content.item(r.id);
            if (item != null && startItems[r.ordinal()] > 0) core.items.add(item, startItems[r.ordinal()]);
        }
        Driver driver = new Driver(strategy, now -> seconds, latency, pipeline);
        int totalTicks = (int) (seconds * 60);
        List<Sample> curve = new ArrayList<>();
        for (int tick = 0; tick < totalTicks; tick++) {
            double now = tick / 60.0;
            if (tick % 600 == 0) curve.add(new Sample(now, valueNow(), itemsNow()));
            driver.tick(now);
            logic.update();
        }
        driver.close();
        double v = valueNow();
        double income = curve.size() >= 2 ? (v - curve.get(curve.size() - 1).value()) / Math.max(1, seconds - curve.get(curve.size() - 1).t()) : 0;
        curve.add(new Sample(seconds, v, itemsNow()));
        return new Result(strategy.name(), v, income, driver.builds, curve, driver.planMillis, driver.decisions, driver.byKind, driver.events);
    }

    private int[] itemsNow() {
        CoreBuild core = team.core();
        int[] out = new int[Res.N];
        for (Res r : Res.values()) {
            var item = content.item(r.id);
            if (item != null) out[r.ordinal()] = core.items.get(item);
        }
        return out;
    }

    public static String describe(List<SiteLayout> layouts) {
        StringBuilder sb = new StringBuilder();
        for (SiteLayout l : layouts)
            sb.append(String.format(Locale.ROOT, "  site %d: %s x%d slots, trunk %d tiles%s, belts %d%n", l.id, l.item.id, l.slots.size(), l.trunkLength,
                    l.press != null ? " +press" : "", l.belts.size()));
        return sb.toString();
    }
}
