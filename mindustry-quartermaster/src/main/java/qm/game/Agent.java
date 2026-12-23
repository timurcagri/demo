package qm.game;

import arc.struct.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;

/**
 * Runs one team's economy: observes the world, has plans made, and carries them out with its unit. All methods must be called on
 * the game thread; {@link #update} once per tick.
 */
public final class Agent{
    public final Team team;
    public final Zone zone;
    public final List<Demand> demands = new ArrayList<>();
    /** World positions of buildings that the agent has built. */
    public final IntSet owned = new IntSet();
    /** Where planning happens. */
    private final Brain brain;

    public double horizon = 600;
    public double[] fixedPrices, reserve;

    private Unit unit;
    private Drone drone;
    private Catalog cat;
    private Plan plan;
    private Works works;
    private Economy economy;
    private Economy.Start state;
    /** Steps that are still to be done. */
    private final ArrayDeque<Economy.Step> steps = new ArrayDeque<>();
    /** Steps whose parts have been handed to the builder. */
    private final List<Economy.Step> active = new ArrayList<>();
    private Tile[] oreTile;
    private int wantedItem = -1;
    private long tick;
    private double[] income;
    public int completed;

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
        Plan plan(Problem p) throws InterruptedException;
    }

    private final Strategy strategy;

    public Agent(Team team, Zone zone, Brain brain, Strategy strategy){
        this.team = team;
        this.zone = zone;
        this.brain = brain;
        this.strategy = strategy;
    }

    public Plan plan(){
        return plan;
    }

    public Drone drone(){
        return drone;
    }

    /** One line about what is going on, for troubleshooting. */
    public String debug(){
        StringBuilder sb = new StringBuilder("ore tiles:");
        for(int i = 0; i < oreTile.length; i++) if(oreTile[i] != null) sb.append(' ').append(cat.items[i].name).append('@').append(oreTile[i].x).append(',').append(oreTile[i].y).append(oreTile[i].block() == Blocks.air ? "" : "(covered)");
        sb.append(" | mining ").append(wantedItem == -1 ? "nothing" : cat.items[wantedItem].name).append(" unit at ").append((int)(unit.x / 8)).append(',').append((int)(unit.y / 8)).append(" stack ").append(unit.stack);
        sb.append(" plans ").append(unit.plans().size);
        if(!unit.plans().isEmpty()) sb.append(" first ").append(unit.buildPlan());
        if(!steps.isEmpty()) sb.append(" | next ").append(economy.describe(steps.peekFirst().token)).append(" cost ").append(Arrays.toString(steps.peekFirst().cost));
        for(Economy.Step s : active) sb.append(" | active ").append(economy.describe(s.token)).append(" missing ").append(works.missing(s, state.treeFast));
        return sb.toString();
    }

    public int remaining(){
        return steps.size() + active.size();
    }

    /** One tick. */
    public void update(){
        tick++;
        CoreBuild core = team.core();
        if(core == null) return;
        if(unit == null || !unit.isValid() || unit.team != team) spawn(core);
        if(cat == null) cat = CatalogReader.read(team, Vars.state.rules);
        if(oreTile == null) findOre(core);

        if(plan == null && !brain.busy()){
            Problem p = observe(core);
            brain.submit(() -> strategy.plan(p));
        }
        Plan next = brain.poll();
        if(next != null) adopt(next);

        execute(core);
    }

    private void spawn(CoreBuild core){
        unit = ((CoreBlock)core.block).unitType.spawn(team, core.x, core.y);
        drone = new Drone();
        unit.controller(drone);
        Fx.spawn.at(core);
        for(Economy.Step s : active) steps.addFirst(s);
        active.clear();
    }

    /** Copies the current situation. */
    public Problem observe(CoreBuild core){
        Problem p = new Problem();
        p.cat = cat;
        p.grid = WorldScanner.scan(team, zone, core, t -> t.build != null && owned.contains(t.build.pos()));
        p.core = cat.byName(cat.cores, core.block.name);
        p.capacity = core.storageCapacity;
        p.stock = stock(core);
        p.otherIncome = cat.zero();
        p.reserve = reserve == null ? cat.zero() : reserve.clone();
        p.fixedPrices = fixedPrices;
        p.horizon = horizon;
        p.handTile = new int[cat.itemCount()];
        for(int i = 0; i < p.handTile.length; i++) p.handTile[i] = oreTile[i] == null ? -1 : p.grid.idx(oreTile[i].x - p.grid.offX, oreTile[i].y - p.grid.offY);
        for(Demand d : demands){
            Demand c = d.copy();
            c.x -= p.grid.offX;
            c.y -= p.grid.offY;
            p.demands.add(c);
        }
        return p;
    }

    private double[] stock(CoreBuild core){
        double[] s = cat.zero();
        for(int i = 0; i < s.length; i++) s[i] = core.items.get(i);
        return s;
    }

    private void adopt(Plan p){
        plan = p;
        works = new Works(p.bp, team);
        economy = p.economy(p.start);
        state = works.survey(p.start);
        steps.clear();
        steps.addAll(p.steps);
        income = economy.income(state);
    }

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
                    Tile o = Vars.world.tile(x + arc.math.geom.Geometry.d8(k).x, y + arc.math.geom.Geometry.d8(k).y);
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

    private void execute(CoreBuild core){
        double[] stock = stock(core);
        if(plan == null){
            //raw material for the first buildings is never wasted
            mine(firstNeed(stock));
            return;
        }
        //finished steps
        boolean changed = false;
        for(int k = 0; k < active.size(); k++){
            Economy.Step s = active.get(k);
            if(s.type == Economy.CORE_UPGRADE ? core.block.size >= plan.bp.coreUpgrades.get(s.object - 1).size : works.missing(s, state.treeFast).isEmpty()){
                if(s.type == Economy.FAST_BELT) state.treeFast[s.object] = true;
                active.remove(k--);
                completed++;
                changed = true;
            }
        }
        if(changed){
            state = works.survey(state);
            income = economy.income(state);
        }
        //what the running steps are still going to take
        double[] open = cat.zero();
        for(BuildPlan b : unit.plans()){
            if(b.breaking || b.block == null) continue;
            for(ItemStack s : b.block.requirements) open[s.item.id] += Math.round(s.amount * Vars.state.rules.buildCostMultiplier) * (1 - b.progress);
        }
        double[] need = null;
        while(!steps.isEmpty() && active.size() < 3){
            Economy.Step s = steps.peekFirst();
            List<Placement> parts = works.missing(s, state.treeFast);
            double[] cost = s.type == Economy.CORE_UPGRADE ? s.cost : Slot.cost(cat, parts);
            boolean ok = true;
            for(int i = 0; i < cost.length; i++){
                if(cost[i] > 0 && stock[i] - open[i] - reserve(i) < cost[i]) ok = false;
            }
            if(!ok){
                need = cost.clone();
                for(int i = 0; i < need.length; i++) need[i] = cost[i] <= 0 ? 0 : cost[i] + open[i] + reserve(i) - stock[i];
                break;
            }
            steps.removeFirst();
            active.add(s);
            issue(core, s, parts);
            for(int i = 0; i < cost.length; i++) open[i] += cost[i];
        }
        //a builder without orders although steps are open: something was in the way, try again
        if(!active.isEmpty() && unit.plans().isEmpty()){
            for(Economy.Step s : active) issue(core, s, works.missing(s, state.treeFast));
        }
        mine(need == null ? best(stock, core.storageCapacity) : bottleneck(need));
    }

    private double reserve(int i){
        return reserve == null ? 0 : reserve[i];
    }

    private void issue(CoreBuild core, Economy.Step s, List<Placement> parts){
        if(s.type == Economy.CORE_UPGRADE){
            unit.addBuild(new BuildPlan(core.tile.x, core.tile.y, 0, CatalogReader.block(plan.bp.coreUpgrades.get(s.object - 1))));
            return;
        }
        for(Placement p : parts){
            for(Building b : works.obstacles(p)) if(owned.contains(b.pos())) unit.addBuild(new BuildPlan(b.tile.x, b.tile.y));
            BuildPlan o = works.order(p);
            unit.addBuild(o);
            owned.add(arc.math.geom.Point2.pack(o.x, o.y));
        }
    }

    //region hand mining

    private int firstNeed(double[] stock){
        int best = -1;
        for(Catalog.Item i : cat.items){
            if(oreTile[i.id] == null || cat.drills.isEmpty() || cat.drills.get(0).cost[i.id] <= 0) continue;
            if(best == -1 || cat.drills.get(0).cost[i.id] > cat.drills.get(0).cost[best]) best = i.id;
        }
        return best;
    }

    /** Item that the next step has to wait for longest if it is not mined; stays with one item until it is complete. */
    private int bottleneck(double[] need){
        double[] hand = cat.byName(cat.cores, team.core().block.name).unit.mineRate;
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
        double[] hand = cat.byName(cat.cores, team.core().block.name).unit.mineRate;
        int best = -1;
        for(int i = 0; i < stock.length; i++){
            if(oreTile[i] == null || Double.isNaN(hand[i]) || stock[i] >= capacity) continue;
            if(best == -1 || hand[i] * plan.price[i] > hand[best] * plan.price[best]) best = i;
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
