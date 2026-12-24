package qm.bench;

import mindustry.*;
import mindustry.content.*;
import mindustry.ctype.*;
import mindustry.game.*;
import mindustry.world.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.layout.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * Plans for many random situations without the engine: demands appear and vanish, the zone changes, and the player builds in the
 * middle of everything. Sometimes nothing happens, and the planner questions a ground plan that is being carried out. After each
 * plan a random part of it is carried out and checked by {@link Audit}. Arguments: maps.
 */
public final class Stress{
    private final Planner planner;
    private final long budget = Long.getLong("qm.budget", 200);
    /** The only scene that matters, or -1; and how many faulty plans are printed. */
    private final long only;
    private final int show;
    /** Whether only a random part of all blocks has been researched. */
    boolean research = Boolean.getBoolean("qm.research");

    final Map<String, Integer> problems = new TreeMap<>(), broken = new TreeMap<>();
    /** Description of the first faulty plan. */
    String example;
    int scenes, plans, bad;
    private int ways, demands, linked, water, calm, rebuilt;

    Stress(ExecutorService pool, long only, int show){
        this.only = only;
        this.show = show;
        planner = new Planner(pool, 1);
        planner.limitVariants = 1;
        planner.repeatable = true;
    }

    public static void main(String[] args){
        double seconds = Double.parseDouble(System.getProperty("qm.seconds", "50"));
        int seed = Integer.getInteger("qm.seed", 1);
        Headless.run(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            Stress s = new Stress(pool, Long.getLong("qm.only", -1), Integer.getInteger("qm.show", 2));
            for(String map : args) s.run(map, seed, 1000, System.currentTimeMillis() + (long)(seconds * 1000 / args.length));
            System.out.printf("scenes %d plans %d with errors %d | questioned %d replaced %d | extensions of water nets %d | demands %d with a source %d | problems %s%n", s.scenes, s.plans, s.bad, s.calm, s.rebuilt, s.water, s.demands, s.linked, s.problems);
            s.broken.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(12).forEach(e -> System.out.println("  " + e.getValue() + "x " + e.getKey()));
            pool.shutdownNow();
        });
    }

    /** Goes through scenes on a map until there have been enough of them or the time is up. */
    void run(String map, int seed, int most, long end) throws InterruptedException{
        Headless.loadMap(map, 1);
        CoreBuild core = Team.sharded.core();
        for(int scene = 0; scene < most && (only != -1 || System.currentTimeMillis() < end); scene++){
            long id = seed * 1000L + scene;
            if(only != -1 && id != only) continue;
            scenes++;
            Random r = new Random(id);
            if(research) research(new Random(id));
            Problem p = problem(core, 12 + r.nextInt(16));
            if(r.nextBoolean()) for(int i = 0; i < p.stock.length; i++) if(p.cat.items[i].buildable) p.stock[i] += r.nextInt(600);
            Situation s = new Situation(p, r);
            for(int round = 0; round < 4 && (only != -1 || System.currentTimeMillis() < end); round++) if(!round(map, id, round, s)) break;
        }
    }

    /** Bans blocks as if they had not been researched yet: whatever depends on something unknown is unknown as well. */
    static void research(Random r){
        double chance = 0.4 + r.nextDouble() * 0.55;
        Set<UnlockableContent> known = new HashSet<>();
        Vars.state.rules.bannedBlocks.clear();
        for(TechTree.TechNode n : TechTree.all){
            if(n.parent == null || known.contains(n.parent.content) && (n.content.alwaysUnlocked || r.nextDouble() < chance)) known.add(n.content);
        }
        for(TechTree.TechNode n : TechTree.all) if(n.content instanceof Block b && !known.contains(b)) Vars.state.rules.bannedBlocks.add(b);
    }

    /** Changes the situation, makes a plan for it, and carries out a part of that. Returns false if there is none. */
    private boolean round(String map, long id, int round, Situation s) throws InterruptedException{
        Planner.Request q = s.last == null || s.r.nextInt(3) > 0 ? null : s.question(budget * 3);
        if(q == null) s.disturb(round);
        planner.seed = id * 10 + round;
        if(Boolean.getBoolean("qm.trace")) System.out.println("scene " + id + " round " + round);
        long begin = System.nanoTime();
        Plan plan = q == null ? planner.plan(s.p, budget) : planner.answer(q);
        if(Boolean.getBoolean("qm.trace")) System.out.printf("%6d ms for scene %d round %d%n", (System.nanoTime() - begin) / 1000000, id, round);
        if(plan == null) return false;
        plans++;
        if(q != null){
            calm++;
            if(plan.bp != q.current.bp) rebuilt++;
        }
        int blocked = -1;
        for(int k = 0; k < plan.bp.demands.size(); k++){
            demands++;
            String why = plan.bp.problems[k];
            if(why == null) continue;
            problems.merge(why.replaceAll("yields .*", "yields it"), 1, Integer::sum);
            if(why.startsWith("no ")) blocked = k;
        }
        Set<Integer> nets = new HashSet<>();
        for(SupplyPlanner.Link l : plan.bp.links) nets.add(l.net);
        for(Blueprint.Drill d : plan.bp.drills) if(!d.ghost && d.line != -1) for(SupplyPlanner.Outlet o : plan.bp.outlets) if(plan.bp.treeOf[d.line] == plan.bp.treeOf[o.line]) nets.add(o.net);
        for(SupplyPlanner.Outlet o : plan.bp.outlets) if(nets.contains(o.net)) linked++;
        if(only != -1 && show >= 0) describe(plan);
        Problem before = s.p;
        Audit a = s.carryOut(plan);
        a.remembers(plan, s.state, planner.again(s.p, plan));
        water += s.water;
        s.water = 0;
        if(blocked != -1 && ++ways <= Integer.getInteger("qm.ways", 0)){
            Demand d = before.demands.get(blocked);
            System.out.println("== " + map + " scene " + id + " round " + round + " " + plan.bp.problems[blocked] + ": " + before.cat.items[d.item].name + " to " + (d.x + before.grid.offX) + "," + (d.y + before.grid.offY) + " size " + d.size);
            System.out.println(a.draw(before.grid.idx(d.x, d.y), 12));
        }
        if(a.errors.isEmpty()) return true;
        bad++;
        for(String e : a.errors) broken.merge(e.replaceAll("[0-9]+", "#"), 1, Integer::sum);
        StringBuilder sb = new StringBuilder("== " + map + " scene " + id + " round " + round + " " + plan.bp.variant);
        for(int i = 0; i < Math.min(6, a.errors.size()); i++) sb.append("\n   ").append(a.errors.get(i));
        if(a.where != -1) sb.append('\n').append(a.draw(a.where, only == -1 ? 9 : 60));
        if(example == null) example = sb.toString();
        if(bad <= show) System.out.println(sb);
        return true;
    }

    /** Prints what a plan does for the demands. */
    private static void describe(Plan plan){
        Grid g = plan.problem.grid;
        Blueprint bp = plan.bp;
        System.out.println("-- plan with " + bp.lineCount + " belts, " + plan.steps.size() + " steps, clears " + bp.clears);
        for(int k = 0; k < bp.demands.size(); k++){
            Demand d = bp.demands.get(k);
            System.out.printf("   demand %d: %s to %d,%d size %d: %s%n", d.id, plan.problem.cat.items[d.item].name, d.x + g.offX, d.y + g.offY, d.size, bp.problems[k]);
        }
        for(Line l : plan.problem.lines) if(l.demand != -1) System.out.println("   before: " + line(plan.problem, l));
        for(Line l : bp.layout.lines) if(l.demand != -1 || Boolean.getBoolean("qm.lines")) System.out.println("   now:    " + line(plan.problem, l) + (Boolean.getBoolean("qm.lines") ? path(plan.problem, l) : ""));
        for(Blueprint.Water w : bp.waters){
            StringBuilder sb = new StringBuilder("   water: net " + w.net + " " + w.parts.size() + " parts for");
            for(int i : w.drills) sb.append(' ').append(bp.drills.get(i).x + g.offX).append(',').append(bp.drills.get(i).y + g.offY).append(bp.drills.get(i).ghost ? " ghost" : "");
            for(int i : w.thirsty) sb.append(" not ").append(bp.drills.get(i).x + g.offX).append(',').append(bp.drills.get(i).y + g.offY);
            if(Boolean.getBoolean("qm.lines")){
                sb.append(": ");
                for(Placement q : w.parts) sb.append(q.block.name).append(' ').append(q.x + g.offX).append(',').append(q.y + g.offY).append(' ');
            }
            System.out.println(sb);
        }
        if(Boolean.getBoolean("qm.lines")) for(Economy.Step t : plan.steps) System.out.printf("   step at %.0f: %s%n", t.start, plan.economy(plan.start).describe(t.token));
        for(SupplyPlanner.Link l : bp.links) System.out.println("   source: net " + l.net + " line " + l.line + " at " + l.pos + (l.core ? " core" : l.outlet != -1 ? " branch" : " trunk " + l.trunk + " at " + l.trunkPos) + " " + l.parts + " removes " + l.removes);
    }

    /** Where a line turns, crosses or jumps over something. */
    private static String path(Problem p, Line l){
        StringBuilder sb = new StringBuilder(" via");
        for(int k = 0; k < l.length(); k++){
            boolean turn = k == 0 || k == l.length() - 1 || l.dirs[k] != l.dirs[k - 1];
            if(!turn && l.roles[k] == Line.BELT) continue;
            sb.append(' ').append(l.tiles[k] % p.grid.w + p.grid.offX).append(',').append(l.tiles[k] / p.grid.w + p.grid.offY).append(">^<v".charAt(l.dirs[k]));
            if(l.roles[k] != Line.BELT) sb.append(l.roles[k] == Line.BRIDGE_IN ? "in" : "out");
        }
        return sb.toString();
    }

    private static String line(Problem p, Line l){
        Grid g = p.grid;
        int a = l.tiles[0], b = l.tiles[l.length() - 1];
        return "demand " + l.demand + " " + (l.only == -1 ? "any" : p.cat.items[l.only].name) + " " + (a % g.w + g.offX) + "," + (a / g.w + g.offY) + " to " + (b % g.w + g.offX) + "," + (b / g.w + g.offY) + " length " + l.length() + " open " + l.open + " join " + l.join;
    }

    /** The situation at the start of a game, as the agent sees it. */
    static Problem problem(CoreBuild core, int radius){
        Problem[] out = {null};
        Agent agent = new Agent(Team.sharded, Inspect.around(core, radius), new Play.ChargedBrain(), q -> {
            out[0] = q.problem;
            return null;
        });
        agent.update();
        agent.dispose();
        return out[0];
    }

    /** A game in progress, reduced to what matters for planning. */
    private static final class Situation{
        final Random r;
        Problem p;
        int ids;
        /** Extensions of water nets that stand. */
        int water;
        /** The last plan, what has been built of it, and the steps that are left. */
        Plan last;
        Economy.Start state;
        int[] rest;
        /** What stood beside buildings of the player when they were put there. */
        final Set<Placement> excused = new HashSet<>();

        Situation(Problem p, Random r){
            this.p = p;
            this.r = r;
            p.standing = new Standing(p.grid);
        }

        private int free(int size){
            Grid g = p.grid;
            for(int tries = 0; tries < 300; tries++){
                int x = r.nextInt(g.w), y = r.nextInt(g.h);
                boolean ok = g.coreDistance(x, y) > 1 + size;
                for(int dy = 0; dy < size; dy++) for(int dx = 0; dx < size; dx++) ok &= g.in(x + dx, y + dy) && g.usable(x + dx, y + dy) && !g.isCore(x + dx, y + dy);
                for(int t : p.handTile) if(t != -1 && t % g.w >= x && t % g.w < x + size && t / g.w >= y && t / g.w < y + size) ok = false;
                if(ok) return g.idx(x, y);
            }
            return -1;
        }

        /** The player puts a building somewhere, possibly over something that the agent has built. */
        private int build(int size){
            int t = free(size);
            if(t == -1) return -1;
            Grid g = p.grid;
            int x = t % g.w, y = t / g.w;
            p.standing.all().removeIf(o -> o.x < x + size && x < o.x + o.block.size && o.y < y + size && y < o.y + o.block.size);
            for(Placement q : p.standing.all()) if(q.x <= x + size && x <= q.x + q.block.size && q.y <= y + size && y <= q.y + q.block.size) excused.add(q);
            for(int dy = 0; dy < size; dy++) for(int dx = 0; dx < size; dx++){
                g.free[g.idx(x + dx, y + dy)] = false;
                g.accepts[g.idx(x + dx, y + dy)] = true;
                g.water[g.idx(x + dx, y + dy)] = 0;
            }
            return t;
        }

        void disturb(int round){
            Grid g = p.grid;
            if(!p.demands.isEmpty() && r.nextInt(3) == 0) p.demands.remove(r.nextInt(p.demands.size()));
            for(int n = r.nextInt(3); n > 0; n--){
                Demand d = new Demand();
                d.id = ++ids;
                int size = r.nextInt(4), t = size == 0 ? free(1) : build(size);
                if(t == -1) continue;
                d.x = t % g.w;
                d.y = t / g.w;
                d.bx = d.x;
                d.by = d.y;
                d.size = size;
                List<Integer> items = new ArrayList<>();
                int[] ore = p.oreTiles();
                for(Catalog.Item i : p.cat.items) if(ore[i.id] > 0 || p.stock[i.id] > 50 || i.name.equals("graphite") || i.name.equals("silicon")) items.add(i.id);
                d.item = items.get(r.nextInt(items.size()));
                d.rate = 0.3 + r.nextDouble() * 2;
                if(size > 0) d.carry = r.nextBoolean() ? 0.05 : 0;
                p.demands.add(d);
            }
            if(r.nextInt(3) == 0) build(1 + r.nextInt(3));
            if(round > 0 && r.nextInt(4) == 0){
                //the zone loses or gets back one side
                int side = r.nextInt(4), at = 3 + r.nextInt(6);
                boolean on = r.nextBoolean();
                for(int t = 0; t < g.zone.length; t++){
                    int x = t % g.w, y = t / g.w;
                    int out = side == 0 ? x - g.coreX - g.coreSize : side == 1 ? y - g.coreY - g.coreSize : side == 2 ? g.coreX - x : g.coreY - y;
                    if(out >= at) g.zone[t] = on;
                }
            }
        }

        /** Asks for a better way to go on. */
        Planner.Request question(long millis){
            Planner.Request q = new Planner.Request();
            q.problem = p;
            q.current = last;
            q.from = state;
            q.rest = rest;
            q.rebuild = true;
            q.millis = millis;
            return q;
        }

        /** Carries out a random part of the plan and prepares the next problem. */
        Audit carryOut(Plan plan){
            Blueprint bp = plan.bp;
            Standing s = p.standing;
            if(last == null || last.bp != bp) for(Placement c : bp.clears) s.remove(c);
            tidy(bp, s);
            int steps = r.nextInt(3) == 0 ? plan.steps.size() : r.nextInt(plan.steps.size() + 1);
            Economy.Start state = bp.survey(s, plan.start);
            List<String> violations = new ArrayList<>();
            last = plan;
            rest = plan.steps.stream().mapToInt(t -> t.token).toArray();
            for(int k = 0; k < steps; k++){
                Economy.Step step = plan.steps.get(k);
                if(step.type == Economy.CORE_UPGRADE) break;
                rest = Arrays.copyOfRange(rest, 1, rest.length);
                for(Placement o : bp.parts(step, state.treeBelts)){
                    if(!bp.stands(o, s) && !p.grid.usable(o.x, o.y, o.block.size) && !(p.grid.zone[p.grid.idx(o.x, o.y)] && p.grid.water[p.grid.idx(o.x, o.y)] > 0 && Set.of("conduit", "liquid-router", "bridge-conduit", "mechanical-pump").contains(o.block.name))) violations.add("builds " + o + (p.grid.zone[p.grid.idx(o.x, o.y)] ? " on something of the player" : " outside of the zone") + " instead of " + s.at(o.x, o.y));
                }
                bp.carryOut(step, state.treeBelts, s, p.grid);
                state = bp.survey(s, state);
            }
            tidy(bp, s);
            state = bp.survey(s, state);
            this.state = state;
            Audit a = new Audit(p, s.all(), excused);
            a.errors.addAll(violations);
            a.compare(bp, state);
            a.water(bp, state);
            for(int k = 0; k < bp.waterNets; k++) water += state.waterDone[k];

            Problem n = new Problem();
            n.cat = p.cat;
            n.grid = p.grid;
            n.core = p.core;
            n.capacity = p.capacity;
            n.stock = p.stock.clone();
            n.otherIncome = p.otherIncome;
            n.reserve = p.reserve;
            n.handTile = p.handTile;
            n.demands = new ArrayList<>(p.demands);
            n.horizon = p.horizon;
            n.standing = s;
            bp.describe(state, n);
            p = n;
            return a;
        }

        /** What the agent does with belts that are left over from earlier plans. */
        private void tidy(Blueprint bp, Standing s){
            Grid g = p.grid;
            for(Placement q : new ArrayList<>(s.all())){
                if(!g.zone[g.idx(q.x, q.y)] && bp.layout.isBelt(q.x, q.y)) continue;
                if((q.block == p.cat.junction || q.block == p.cat.bridge) && bp.leaks(q.x, q.y, s)) s.remove(q);
                if(!(q.block instanceof Catalog.Belt)) continue;
                int x = q.x + Dir.DX[q.rotation], y = q.y + Dir.DY[q.rotation];
                if(bp.harmful(q.x, q.y, q.rotation, g.in(x, y) && g.accepts[g.idx(x, y)], s) || bp.fouled(q.x, q.y, s)) s.remove(q);
            }
        }
    }
}
