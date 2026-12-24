package qm.game;

import arc.func.*;
import arc.math.geom.*;
import arc.struct.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.ConstructBlock.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.layout.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;

/**
 * Runs one team's economy. The agent observes the world, has plans made in the background, and carries them out with its unit.
 * Planning never ends: while the first steps of a plan are carried out, the rest is improved again and again, starting from what
 * has really happened (model predictive control). All methods must be called on the game thread; {@link #update} once per tick.
 */
public final class Agent{
    public final Team team;
    public final Zone zone;
    /** Tiles that the player wants to be supplied; call {@link #changed} after changing the list. */
    public final List<Customer> customers = new ArrayList<>();
    /** Buildings of the agent: position and block. What someone else has replaced since does not belong to it any more. */
    private final IntIntMap owned = new IntIntMap();

    /** Seconds that the planner looks ahead, and the time at which the result counts if the game is going to end. */
    public double horizon = 600, finish = Double.POSITIVE_INFINITY;
    public double[] fixedPrices, reserve;
    /** Seconds of computation for the first plan, for improvements of the schedule and for new ground plans. */
    public double firstBudget = 1, refineBudget = 1.5, rebuildBudget = 4;
    /** Seconds between improvements, and how many of them pass until the ground plan is questioned as well. */
    public double pause = 12;
    public int rebuildEvery = 3;

    private final Brain brain;
    private final Strategy strategy;

    private Unit unit;
    private Drone drone;
    private Catalog cat;
    private Plan plan;
    private Works works;
    private Economy economy;
    private Economy.Start state;
    /** Steps that are still to be done, and steps whose parts have been handed to the builder. */
    private final ArrayDeque<Task> queue = new ArrayDeque<>();
    private final List<Task> active = new ArrayList<>();
    /** Number of steps that may be started while a plan is being made; everything after them may still change. */
    private int quota = Integer.MAX_VALUE;
    private Tile[] oreTile;
    private int wantedItem = -1;
    private long tick, thinkAt, starving;
    private int thoughts;
    /** Whether a new ground plan is needed, and whether the present one has been made in a hurry. */
    private boolean rebuild, hasty;
    private double[] income;
    /** Tiles where building failed, with the tick until which they are avoided. */
    private final IntIntMap avoid = new IntIntMap();
    private int coreSize;

    /** While set, the agent neither plans nor does anything. */
    public boolean paused;

    public int completed, adopted, rebuilt, failed;
    /** Receives notes about decisions, for troubleshooting; may be null. */
    public java.util.function.Consumer<String> log;

    /** A step of a plan on its way to completion. */
    public static final class Task{
        public final Works works;
        public final Economy.Step step;
        /** What has to be built, known once the task has been started. */
        List<Placement> parts;
        /** Drills that have to go. */
        List<Placement> removals = List.of();
        long issued;
        int attempts;
        /** Some parts have to wait until something else has been taken down. */
        boolean waiting;

        Task(Works works, Economy.Step step){
            this.works = works;
            this.step = step;
        }
    }

    /** Runs planning jobs; implementations decide on which thread and how the time that it takes is accounted for. */
    public interface Brain{
        void submit(Job job);

        /** Result of the job if it is available by now, else null. */
        Plan poll();

        boolean busy();
    }

    public interface Job{
        Plan run() throws InterruptedException;
    }

    /** Source of plans; replaced by baselines in the benchmarks. */
    public interface Strategy{
        Plan plan(Planner.Request q) throws InterruptedException;
    }

    public Agent(Team team, Zone zone, Brain brain, Strategy strategy){
        this.team = team;
        this.zone = zone;
        this.brain = brain;
        this.strategy = strategy;
        arc.Events.on(BlockBuildBeginEvent.class, begun);
        arc.Events.on(BlockBuildEndEvent.class, ended);
    }

    /** Has to be called when the agent is not needed any more. */
    public void dispose(){
        arc.Events.remove(BlockBuildBeginEvent.class, begun);
        arc.Events.remove(BlockBuildEndEvent.class, ended);
        if(unit != null && unit.isValid()) Call.unitDespawn(unit);
    }

    private final Cons<BlockBuildBeginEvent> begun = this::begun;
    private final Cons<BlockBuildEndEvent> ended = this::ended;

    private void begun(BlockBuildBeginEvent e){
        if(e.unit != null && e.unit == unit && !e.breaking) claim(e.tile);
    }

    private void ended(BlockBuildEndEvent e){
        if(e.unit != null && e.unit == unit){
            if(!e.breaking) claim(e.tile);
        }else if(e.breaking && e.team == team && owned.remove(e.tile.pos(), -1) != -1){
            //the player does not want the building there
            avoid.put(e.tile.pos(), until(REJECTED));
            changed();
        }
    }

    private void claim(Tile t){
        Building b = t.build;
        if(b == null || b instanceof CoreBuild) return;
        owned.put(b.pos(), b instanceof ConstructBuild c ? c.current.id : b.block.id);
    }

    /** Whether a building has been built by the agent. */
    public boolean owns(Building b){
        if(b == null || b.team != team) return false;
        int id = owned.get(b.pos(), -1);
        return id != -1 && id == (b instanceof ConstructBuild c ? c.current.id : b.block.id);
    }

    /** All buildings of the agent. */
    public List<Building> buildings(){
        List<Building> out = new ArrayList<>();
        for(IntIntMap.Entry e : owned){
            Building b = Vars.world.build(e.key);
            if(b != null && b.pos() == e.key && owns(b)) out.add(b);
        }
        return out;
    }

    /** Seconds for which tiles are avoided after attempts to build there have failed, or after the player removed something. */
    private static final int BLOCKED = 120, REJECTED = 600;

    private int until(int seconds){
        return (int)Math.min(Integer.MAX_VALUE, tick + 60L * seconds);
    }

    public Plan plan(){
        return plan;
    }

    public Economy.Start state(){
        return state;
    }

    public Works works(){
        return works;
    }

    public Drone drone(){
        return drone;
    }

    public Catalog catalog(){
        return cat;
    }

    public Collection<Task> queue(){
        return queue;
    }

    public List<Task> active(){
        return active;
    }

    /** Tells the agent that zone, demands or preferences have changed, so that the ground plan has to be reconsidered. */
    public void changed(){
        rebuild = true;
        thinkAt = 0;
        //nothing is built until there is a plan for the new situation, which might not have any use for it
        queue.clear();
        active.clear();
        dirty.clear();
        if(unit != null) unit.clearBuilding();
    }

    /** One line about what is going on, for troubleshooting. */
    public String debug(){
        StringBuilder sb = new StringBuilder("ore tiles:");
        for(int i = 0; i < oreTile.length; i++) if(oreTile[i] != null) sb.append(' ').append(cat.items[i].name).append('@').append(oreTile[i].x).append(',').append(oreTile[i].y).append(oreTile[i].block() == Blocks.air ? "" : "(covered)");
        sb.append(" | mining ").append(wantedItem == -1 ? "nothing" : cat.items[wantedItem].name).append(" unit at ").append((int)(unit.x / 8)).append(',').append((int)(unit.y / 8)).append(" stack ").append(unit.stack);
        sb.append(" plans ").append(unit.plans().size);
        if(!unit.plans().isEmpty()) sb.append(" first ").append(unit.buildPlan());
        if(!queue.isEmpty()) sb.append(" | next ").append(economy.describe(queue.peekFirst().step.token)).append(" cost ").append(Arrays.toString(queue.peekFirst().step.cost));
        for(Task t : active) sb.append(" | active ").append(economy.describe(t.step.token)).append(" missing ").append(t.works.missing(t.parts));
        return sb.toString();
    }

    public int remaining(){
        return queue.size() + active.size();
    }

    /** One tick. */
    public void update(){
        tick++;
        CoreBuild core = team.core();
        if(core == null) return;
        if(unit == null || !unit.isValid() || unit.team != team) spawn(core);
        if(cat == null) cat = CatalogReader.read(team, Vars.state.rules);
        if(oreTile == null) findOre(core);
        if(core.block.size != coreSize){
            if(coreSize != 0) grown(core);
            coreSize = core.block.size;
        }

        if(paused){
            if(!unit.plans().isEmpty()) unit.clearBuilding();
            drone.ore = null;
            drone.errand = null;
            return;
        }

        Plan next = brain.poll();
        if(next != null){
            //what has been planned for a situation that does not exist any more is of no use
            if(rebuild) thinkAt = 0;
            else adopt(next);
        }
        if(tick % 15 == 0) for(Customer c : customers) if(c.watch(this, unit, 0.25)) changed();
        if(!brain.busy() && tick >= thinkAt) think(core);

        execute(core);
        if(drone.idle() && plan != null) serve(core);
        if(tick % 30 == 0) flush();
        if(tick % 60 == 0) tidy();
    }

    private void spawn(CoreBuild core){
        unit = ((CoreBlock)core.block).unitType.spawn(team, core.x, core.y);
        drone = drone == null ? new Drone() : drone.copy();
        unit.controller(drone);
        Fx.spawn.at(core);
        for(Task t : active) t.issued = 0;
    }

    /** The core has been replaced by a larger one. */
    private void grown(CoreBuild core){
        //like a player, take the better unit that comes with it
        if(unit.type != ((CoreBlock)core.block).unitType){
            Call.unitDespawn(unit);
            spawn(core);
        }
        queue.clear();
        active.removeIf(t -> t.step.type != Economy.CORE_UPGRADE);
        findOre(core);
        changed();
    }

    //region planning

    /** Has the plan improved, for the time when the result is going to be available. */
    private void think(CoreBuild core){
        boolean fresh = plan == null || rebuild;
        //steps of an older ground plan have to be finished first, because the new one takes them for granted
        if(!fresh) for(Task t : active) if(t.works != works) return;
        if(!fresh) for(Task t : queue) if(t.works != works) return;

        Planner.Request q = new Planner.Request();
        //plans for a new situation are made in a hurry; so the ground plan is questioned again soon
        q.rebuild = fresh || hasty || thoughts % rebuildEvery == 0;
        double budget = fresh ? firstBudget : q.rebuild ? rebuildBudget : refineBudget;
        hasty = fresh;
        q.millis = (long)(budget * 1000);
        Problem p = observe(core);
        q.problem = p;
        List<Economy.Step> line = new ArrayList<>();
        if(plan != null){
            Economy.Start now = works.survey(state);
            now.stock = stock(core);
            now.capacity = core.storageCapacity;
            //what has been paid for unfinished parts is going to be paid again in the simulation
            double[] open = open();
            for(Task t : active){
                double[] c = Slot.cost(cat, t.works.missing(t.parts));
                for(int i = 0; i < c.length; i++) now.stock[i] += c[i];
            }
            for(int i = 0; i < open.length; i++) now.stock[i] -= open[i];
            if(!fresh){
                for(Task t : active) line.add(t.step);
                for(Task t : queue) line.add(t.step);
            }
            Economy.Ahead ahead = plan.economy(now).ahead(line, active.size(), budget * 1.1);
            quota = fresh ? 0 : ahead.count - active.size();
            p.stock = ahead.state.stock;
            for(int k = 0; k < p.stock.length; k++) p.stock[k] = Math.max(p.stock[k], -50);
            p.standing = Works.standing(cat, p.grid, team, t -> owns(t.build));
            int dx = plan.bp.g.offX - p.grid.offX, dy = plan.bp.g.offY - p.grid.offY;
            for(int k = 0; k < ahead.count; k++) for(Placement o : plan.bp.parts(line.get(k), ahead.state.treeFast)) p.standing.replace(o.shift(dx, dy));
            p.lines = plan.bp.lines(ahead.state, p.grid, true);
            p.plannedLines = plan.bp.lines(ahead.state, p.grid, false);
            for(int k = 0; k < plan.bp.drills.size(); k++) if(ahead.state.drillLevel[k] == -1) p.plannedDrills.add(plan.bp.drills.get(k).placement(0).shift(dx, dy));
            if(!fresh){
                q.current = plan;
                q.from = ahead.state;
                q.from.byHand = p.byHand();
                q.from.reserve = p.reserve;
                q.from.otherIncome = p.otherIncome;
                q.from.demandRate = new double[plan.bp.demands.size()];
                q.from.demandCarry = new double[plan.bp.demands.size()];
                q.from.carrying = new boolean[plan.bp.demands.size()];
                for(Demand d : p.demands) for(int k = 0; k < plan.bp.demands.size(); k++) if(plan.bp.demands.get(k).id == d.id){
                    q.from.demandRate[k] = d.rate;
                    q.from.demandCarry[k] = d.carry;
                }
                //whether deliveries by hand go on is decided anew every time
                q.rest = java.util.stream.IntStream.concat(Arrays.stream(economy.deliveries(ahead.state)), line.subList(ahead.count, line.size()).stream().mapToInt(s -> s.token)).toArray();
            }
        }
        if(rebuild) queue.clear();
        rebuild = false;
        q.round = thoughts++;
        brain.submit(() -> strategy.plan(q));
    }

    /** Copies the current situation. */
    public Problem observe(CoreBuild core){
        Problem p = new Problem();
        p.cat = cat;
        Rect built = null;
        for(Building b : buildings()){
            int o = (b.block.size - 1) / 2;
            Rect r = new Rect(b.tile.x - o, b.tile.y - o, b.block.size, b.block.size);
            built = built == null ? r : built.merge(r);
        }
        p.grid = WorldScanner.scan(team, zone, core, t -> owns(t.build), built);
        for(IntIntMap.Entry e : avoid){
            int x = Point2.x(e.key) - p.grid.offX, y = Point2.y(e.key) - p.grid.offY;
            if(e.value > tick && p.grid.in(x, y)) p.grid.free[p.grid.idx(x, y)] = false;
        }
        p.core = cat.byName(cat.cores, core.block.name);
        p.capacity = core.storageCapacity;
        p.stock = stock(core);
        p.otherIncome = cat.zero();
        p.reserve = reserve == null ? cat.zero() : reserve.clone();
        p.fixedPrices = fixedPrices;
        p.horizon = Math.min(horizon, Math.max(20, finish - tick / 60.0));
        p.handTile = new int[cat.itemCount()];
        for(int i = 0; i < p.handTile.length; i++){
            Tile o = oreTile[i];
            p.handTile[i] = o == null || !p.grid.in(o.x - p.grid.offX, o.y - p.grid.offY) ? -1 : p.grid.idx(o.x - p.grid.offX, o.y - p.grid.offY);
        }
        for(Customer c : customers){
            Demand d = c.demand(this, unit, p.grid.offX, p.grid.offY);
            if(d != null) p.demands.add(d);
        }
        return p;
    }

    private double[] stock(CoreBuild core){
        double[] s = cat.zero();
        for(int i = 0; i < s.length; i++) s[i] = core.items.get(i);
        return s;
    }

    private void adopt(Plan p){
        //steps that were promised to the planner stay in front of the new ones
        while(queue.size() > Math.max(0, quota)) queue.removeLast();
        queue.removeIf(t -> t.step.type == Economy.CARRY);
        quota = Integer.MAX_VALUE;
        if(plan == null || p.bp != plan.bp){
            works = new Works(p.bp, team);
            if(plan != null){
                rebuilt++;
                if(log != null) log.accept("new ground plan " + p.bp.variant + ", value " + Math.round(p.value));
            }
        }
        plan = p;
        economy = p.economy(p.start);
        state = works.survey(p.start);
        boolean first = true;
        for(Economy.Step s : p.steps){
            first &= s.type == Economy.CARRY;
            if(first) state.carrying[s.object] = true;
            else queue.add(new Task(works, s));
        }
        measure();
        adopted++;
        thinkAt = pause > 1e6 ? Long.MAX_VALUE : tick + (long)((hasty ? 0.5 : pause) * 60);
    }

    //endregion
    //region execution

    /** What the builder is still going to take from the core for the orders that it has. */
    private double[] open(){
        double[] open = cat.zero();
        for(BuildPlan b : unit.plans()){
            if(b.breaking || b.block == null) continue;
            for(ItemStack s : b.block.requirements) open[s.item.id] += left(b, s);
        }
        return open;
    }

    /** How many items of a kind an order still needs. The builder takes whole items only, and always after the progress that they pay for. */
    private static double left(BuildPlan b, ItemStack s){
        return Math.ceil(Math.round(s.amount * Vars.state.rules.buildCostMultiplier) * (1 - b.progress) - 1e-4);
    }

    /**
     * Whether all orders wait for items. The unit cannot mine while it builds, so it has to leave the building sites until it is
     * possible to complete one of them, or else it might wait forever for something that nobody but itself can supply.
     */
    private boolean starved(double[] stock){
        if(unit.plans().isEmpty()) return false;
        for(BuildPlan b : unit.plans()){
            boolean lacks = false;
            if(!b.breaking && b.block != null) for(ItemStack s : b.block.requirements){
                double left = left(b, s);
                lacks |= left > 0 && stock[s.item.id] < (drone.starved ? left : 1);
            }
            if(!lacks) return false;
        }
        return true;
    }

    private boolean finished(CoreBuild core, Task t){
        return t.step.type == Economy.CORE_UPGRADE ? core.block.size >= t.step.core.size : t.works.missing(t.parts).isEmpty() && Blueprint.gone(t.removals, t.works);
    }

    private void execute(CoreBuild core){
        double[] stock = stock(core);
        if(plan == null){
            //raw material for the first buildings is never wasted
            mine(firstNeed(stock));
            return;
        }
        boolean changed = false;
        for(int k = 0; k < active.size(); k++){
            Task t = active.get(k);
            if(!finished(core, t)) continue;
            active.remove(k--);
            completed++;
            changed = true;
        }
        if(changed){
            state = works.survey(state);
            measure();
        }
        double[] open = open(), need = null;
        if(starved(stock)){
            if(!drone.starved) starving = tick;
            drone.starved = true;
            need = cat.zero();
            boolean hope = false;
            for(int i = 0; i < need.length; i++){
                need[i] = Math.max(0, open[i] - stock[i]);
                hope |= need[i] > 0 && (oreTile[i] != null || income[i] > 0);
            }
            if(!hope && tick - starving > 60 * 30){
                //what has been begun is taken down again, and the next plan starts from what there is
                changed();
                return;
            }
            mine(bottleneck(need));
            return;
        }
        drone.starved = false;
        while(!queue.isEmpty() && active.size() < 3 && quota > 0){
            Task t = queue.peekFirst();
            if(t.step.type == Economy.CARRY){
                queue.removeFirst();
                if(quota != Integer.MAX_VALUE) quota--;
                state.carrying[t.step.object] = true;
                measure();
                continue;
            }
            List<Placement> parts = t.works.missing(t.works.bp.parts(t.step, state.treeFast));
            double[] cost = t.step.type == Economy.CORE_UPGRADE ? t.step.core.cost : Slot.cost(cat, parts);
            boolean ok = true;
            for(int i = 0; i < cost.length; i++) if(cost[i] > 0 && stock[i] - open[i] - reserve(i) < cost[i]) ok = false;
            if(!ok){
                need = cost.clone();
                for(int i = 0; i < need.length; i++) need[i] = cost[i] <= 0 ? 0 : cost[i] + open[i] + reserve(i) - stock[i];
                break;
            }
            queue.removeFirst();
            if(quota != Integer.MAX_VALUE) quota--;
            t.parts = parts;
            if(!possible(t)){
                abandon(t);
                return;
            }
            t.removals = t.works.bp.removals(t.step);
            active.add(t);
            issue(core, t);
            for(int i = 0; i < cost.length; i++) open[i] += cost[i];
        }
        //orders can get lost when something is in the way; try again a few times
        for(int k = 0; k < active.size(); k++){
            Task t = active.get(k);
            if(t.waiting && !demolishing(t)){
                issue(core, t);
                continue;
            }
            if(t.issued != 0 && (tick - t.issued < 60 || pending(core, t))) continue;
            if(++t.attempts > 4 || !possible(t)){
                abandon(t);
                return;
            }
            issue(core, t);
        }
        mine(need == null ? best(stock, core.storageCapacity) : bottleneck(need));
    }

    /** Whether everything that is missing can be built inside of the zone and without touching buildings of others. */
    private boolean possible(Task t){
        for(Placement p : t.works.missing(t.parts)) if(!possible(t.works, p)) return false;
        return true;
    }

    private boolean possible(Works w, Placement p){
        Tile o = w.origin(p);
        int x0 = o.x - p.block.origin(), y0 = o.y - p.block.origin();
        for(int y = y0; y < y0 + p.block.size; y++){
            for(int x = x0; x < x0 + p.block.size; x++){
                Building b = Vars.world.build(x, y);
                if(!zone.get(x, y) || b != null && !owns(b)) return false;
            }
        }
        return true;
    }

    /** Updates what the model says about the present state. */
    private void measure(){
        state.stock = stock(team.core());
        income = economy.income(state);
        double[][] supply = economy.supply(state);
        for(Customer c : customers){
            c.belt = c.hand = 0;
            c.problem = null;
            for(int k = 0; k < supply[0].length; k++){
                if(plan.bp.demands.get(k).id != c.id) continue;
                c.belt = supply[0][k];
                c.hand = supply[1][k];
                c.problem = plan.bp.problems[k];
            }
        }
    }

    /** Has the unit bring items to the customer that waits for them most urgently. */
    private void serve(CoreBuild core){
        Drone.Errand best = null;
        double most = 0, open[] = null;
        for(Customer c : customers){
            Building b = c.building(this);
            if(b == null || c.due < 1 || c.byHand(b) <= 0 || !b.allowDeposit() || !Customer.takes(b, c.item)) continue;
            int batch = c.batch(b, unit), room = b.acceptStack(c.item, batch, unit);
            int least = c.load(b, unit, customers.size());
            if(Math.min(room, c.due) < least) continue;
            if(open == null) open = open();
            int amount = (int)Math.min(Math.min(room, c.due), core.items.get(c.item) - open[c.item.id] - reserve(c.item.id));
            if(amount < least) continue;
            double score = c.weight * plan.price[c.item.id] * amount / Drone.tripSeconds(unit, b);
            if(score <= most) continue;
            most = score;
            best = new Drone.Errand(c, b, amount);
        }
        if(best != null) drone.errand = best;
    }

    private double reserve(int i){
        return reserve == null ? 0 : reserve[i];
    }

    /** Whether something of the agent is in the way of the task and going to be taken down. */
    private boolean demolishing(Task t){
        for(Placement p : t.works.missing(t.parts)){
            for(Building b : t.works.obstacles(p)) if(owns(b) && ordered(b.tile, true)) return true;
        }
        return false;
    }

    /** Whether the builder still has orders for the task. */
    private boolean pending(CoreBuild core, Task t){
        if(t.step.type == Economy.CORE_UPGRADE) return ordered(core.tile, false);
        for(Placement p : t.works.missing(t.parts)) if(!ordered(t.works.origin(p), false)) return false;
        return true;
    }

    private boolean ordered(Tile t, boolean breaking){
        for(BuildPlan b : unit.plans()) if(b.x == t.x && b.y == t.y && b.breaking == breaking) return true;
        return false;
    }

    /**
     * Belts to demands carry one item only. Anything else on them, for example from a belt that used to lead somewhere else, would
     * block them for good, so such belts are taken down and built again.
     */
    private void flush(){
        if(plan == null) return;
        for(int k = dirty.size() - 1; k >= 0; k--){
            BuildPlan o = dirty.get(k);
            Tile t = Vars.world.tile(o.x, o.y);
            if(t.build != null){
                if(!ordered(t, true)) dirty.remove(k);
                continue;
            }
            unit.addBuild(o, false);
            dirty.remove(k);
        }
        Grid g = plan.bp.g;
        for(int l = 0; l < plan.bp.lineCount; l++){
            Line line = plan.bp.layout.lines.get(l);
            if(line.only == -1) continue;
            for(int k = state.lineBuilt[l]; k < line.length(); k++){
                Building b = Vars.world.build(line.tiles[k] % g.w + g.offX, line.tiles[k] / g.w + g.offY);
                if(!(b instanceof Conveyor.ConveyorBuild c) || !owns(b)) continue;
                boolean foreign = false;
                for(int i = 0; i < c.len; i++) foreign |= c.ids[i].id != line.only;
                if(!foreign || ordered(b.tile, true)) continue;
                dirty.add(new BuildPlan(b.tile.x, b.tile.y, b.rotation, b.block));
                unit.addBuild(new BuildPlan(b.tile.x, b.tile.y), false);
                flushed++;
            }
        }
    }

    /** Takes down what is left of earlier plans where it does harm, and buildings that have been begun but are not wanted any more. */
    private void tidy(){
        if(plan == null || rebuild) return;
        for(Placement c : works.bp.clears){
            Building b = works.origin(c).build;
            if(owns(b) && b.block == CatalogReader.block(c.block)) demolish(b);
        }
        boolean removing = false;
        for(Task t : active) removing |= !t.removals.isEmpty();
        for(Building b : buildings()){
            if(!zone.get(b.tile.x, b.tile.y)) continue;
            if(b instanceof ConstructBuild){
                if(!ordered(b.tile, false) && !wanted(b.tile)) demolish(b);
            }else if(b instanceof Conveyor.ConveyorBuild c && !(c.next instanceof CoreBuild)){
                Grid g = works.bp.g;
                int x = b.tile.x - g.offX, y = b.tile.y - g.offY;
                if(works.bp.harmful(x, y, c.rotation, c.next != null && !owns(c.next)) || !removing && works.bp.fouled(x, y, works)) demolish(b);
            }else if(b.block == CatalogReader.block(cat.junction) || b.block == CatalogReader.block(cat.bridge)){
                if(works.bp.leaks(b.tile.x - works.bp.g.offX, b.tile.y - works.bp.g.offY)) demolish(b);
            }
        }
    }

    private void demolish(Building b){
        if(ordered(b.tile, true)) return;
        if(log != null) log.accept("takes down " + b.block.name + " at " + b.tile.x + "," + b.tile.y);
        unit.addBuild(new BuildPlan(b.tile.x, b.tile.y), false);
    }

    /** Whether a task in progress builds something on the tile. */
    private boolean wanted(Tile t){
        for(Task a : active){
            if(a.step.type == Economy.CORE_UPGRADE) return true;
            for(Placement p : a.parts) if(a.works.origin(p) == t) return true;
        }
        return false;
    }

    /** Belts that have been taken down to get rid of what was on them. */
    private final List<BuildPlan> dirty = new ArrayList<>();
    public int flushed;

    private void issue(CoreBuild core, Task t){
        t.issued = tick;
        if(t.step.type == Economy.CORE_UPGRADE){
            unit.addBuild(new BuildPlan(core.tile.x, core.tile.y, 0, CatalogReader.block(t.step.core)));
            return;
        }
        t.waiting = false;
        for(Placement p : t.removals){
            Building b = t.works.origin(p).build;
            if(owns(b) && b.block instanceof mindustry.world.blocks.production.Drill) unit.addBuild(new BuildPlan(b.tile.x, b.tile.y));
        }
        for(Placement p : t.works.missing(t.parts)){
            boolean blocked = false;
            for(Building b : t.works.obstacles(p)){
                if(!owns(b)) continue;
                if(!ordered(b.tile, true)) unit.addBuild(new BuildPlan(b.tile.x, b.tile.y));
                blocked = true;
            }
            //the builder keeps only one order per tile, so building has to wait until the place is clear
            if(blocked){
                t.waiting = true;
                continue;
            }
            unit.addBuild(t.works.order(p));
        }
    }

    /** Gives up on a step and keeps away from the place for a while. */
    private void abandon(Task t){
        failed++;
        if(log != null){
            StringBuilder sb = new StringBuilder("gave up on ").append(Economy.typeName(t.step.type)).append(':');
            if(t.parts != null) for(Placement p : t.works.missing(t.parts)){
                Tile o = t.works.origin(p);
                sb.append(' ').append(p.block.name).append('@').append(o.x).append(',').append(o.y).append(" r").append(p.rotation).append(" (there: ").append(o.block().name).append(o.build == null ? "" : " r" + o.build.rotation + (owns(o.build) ? " mine" : " foreign")).append(')');
            }
            log.accept(sb.toString());
        }
        if(t.parts != null){
            boolean known = !possible(t);
            for(Placement p : t.works.missing(t.parts)){
                Tile o = t.works.origin(p);
                if(!known || !possible(t.works, p)) avoid.put(Point2.pack(o.x, o.y), until(BLOCKED));
            }
        }
        changed();
    }

    //endregion
    //region hand mining

    /** Closest free ore tile in the zone for each item that the unit can mine. */
    private void findOre(CoreBuild core){
        oreTile = new Tile[cat.itemCount()];
        UnitType type = unit.type;
        double[] best = new double[oreTile.length];
        float reach = (Vars.mineTransferRange + type.mineRange * 0.6f) / Vars.tilesize;
        int r = (int)reach + 1;
        for(int y = core.tile.y - r; y <= core.tile.y + r; y++){
            for(int x = core.tile.x - r; x <= core.tile.x + r; x++){
                Tile t = Vars.world.tile(x, y);
                if(t == null || !zone.get(x, y) || t.block() != Blocks.air || t.drop() == null || !unit.canMine(t.drop())) continue;
                //the same restriction that applies to players
                if(t.floor().playerUnmineable && t.overlay().itemDrop == null) continue;
                double d = Math.hypot(x - core.tile.x, y - core.tile.y);
                if(d > reach) continue;
                int i = t.drop().id;
                //tiles with few neighbours of the same kind are of little use for drills
                int same = 0;
                for(int k = 0; k < 8; k++){
                    Tile o = Vars.world.tile(x + Geometry.d8(k).x, y + Geometry.d8(k).y);
                    if(o != null && o.drop() == t.drop()) same++;
                }
                double score = d + same * 1.5 + (planned(x, y) ? 100 : 0);
                if(oreTile[i] == null || score < best[i]){
                    oreTile[i] = t;
                    best[i] = score;
                }
            }
        }
    }

    /** Whether the current plan covers a tile. */
    private boolean planned(int x, int y){
        return plan != null && plan.bp.layout.g.in(x - plan.bp.g.offX, y - plan.bp.g.offY) && !plan.bp.layout.isFree(x - plan.bp.g.offX, y - plan.bp.g.offY);
    }

    private int firstNeed(double[] stock){
        int best = -1;
        for(Catalog.Item i : cat.items){
            if(oreTile[i.id] == null || cat.drills.isEmpty() || cat.drills.get(0).cost[i.id] <= 0) continue;
            if(best == -1 || cat.drills.get(0).cost[i.id] > cat.drills.get(0).cost[best]) best = i.id;
        }
        return best;
    }

    private double[] handRate(){
        return cat.byName(cat.cores, team.core().block.name).unit.mineRate;
    }

    /** Item that the next step has to wait for longest if it is not mined; stays with one item until it is complete. */
    private int bottleneck(double[] need){
        double[] hand = handRate();
        double wait = 0;
        for(int iter = 0; iter < 4; iter++){
            double work = 0, fixed = 0;
            for(int i = 0; i < need.length; i++){
                if(need[i] <= 0) continue;
                if(oreTile[i] == null || Double.isNaN(hand[i])) fixed = Math.max(fixed, income[i] > 0 ? need[i] / income[i] : 1e9);
                else work += Math.max(0, need[i] - income[i] * wait) / hand[i];
            }
            wait = Math.max(work, fixed);
        }
        int best = -1;
        double most = 0;
        for(int i = 0; i < need.length; i++){
            if(need[i] <= 0 || oreTile[i] == null || Double.isNaN(hand[i])) continue;
            double w = (need[i] - Math.max(0, income[i]) * wait * 0.5) / hand[i];
            if(w <= 0) continue;
            if(i == wantedItem) w *= 1000;
            if(w > most){
                most = w;
                best = i;
            }
        }
        return best != -1 ? best : best(stock(team.core()), team.core().storageCapacity);
    }

    /** Item with the highest value per second that still fits into the core. */
    private int best(double[] stock, int capacity){
        double[] hand = handRate();
        int best = -1;
        double most = 0;
        for(int i = 0; i < stock.length; i++){
            if(oreTile[i] == null || Double.isNaN(hand[i]) || stock[i] >= capacity) continue;
            double v = hand[i] * plan.price[i] * (1 - Economy.SATIATION * stock[i] / capacity);
            if(i == wantedItem) v *= 1.1;
            if(v > most){
                most = v;
                best = i;
            }
        }
        return best;
    }

    private void mine(int item){
        if(item != -1 && (oreTile[item] == null || oreTile[item].block() != Blocks.air)) findOre(team.core());
        wantedItem = item;
        drone.ore = item == -1 ? null : oreTile[item];
    }

    //endregion
}
