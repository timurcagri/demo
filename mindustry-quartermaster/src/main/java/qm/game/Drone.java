package qm.game;

import arc.math.*;
import arc.math.geom.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.entities.units.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.storage.CoreBlock.*;

/**
 * Controls the unit of the agent. It gets the same unit that a player would get from the core and obeys the same rules: it has to
 * be within reach to build, pays from the core, and cannot mine while it builds.
 */
public final class Drone extends AIController{
    /** Ore tile to mine when nothing is being built, or null. */
    public Tile ore;
    /** Whether mining comes first, because the items for all building sites have run out. */
    public boolean starved;
    /** Items delivered by hand since the start, per item. */
    public final int[] mined = new int[Vars.content.items().size];
    /** Items taken from the core to be carried somewhere, per item. */
    final int[] taken = new int[mined.length];
    /** Ticks spent building and mining, for statistics. */
    public int building, mining;

    /** Stack size at which mined items are sent to the core. */
    private static final int BATCH = 5;

    /** Something that is to be carried from the core to a building. */
    static final class Errand{
        final Customer customer;
        final Building target;
        final int amount;
        boolean loaded;

        Errand(Customer customer, Building target, int amount){
            this.customer = customer;
            this.target = target;
            this.amount = amount;
        }
    }

    Errand errand;
    /** Ticks until the next item transfer is allowed, and ticks since the unit has mined something. */
    private float cooldown, sinceMining;
    /** Ticks spent carrying, for statistics. */
    public int carrying;

    @Override
    public void updateTargeting(){
        //the unit is not used for fighting
    }

    @Override
    public void updateMovement(){
        CoreBuild core = unit.closestCore();
        if(core == null) return;
        unit.updateBuilding = !starved;
        BuildPlan plan = unit.buildPlan();
        cooldown -= Time.delta;
        sinceMining += Time.delta;
        if(errand != null) carry(core);
        Building to = errand == null ? null : errand.loaded ? errand.target : core;
        if(to != null && !unit.within(to, REACH)){
            moveTo(to, REACH * 0.9f);
        }else if(plan != null && !starved){
            //stay where everything that is needed next is in reach
            moveTo(plan, unit.type.buildRange * 0.8f);
            if(unit.activelyBuilding()) building++;
        }else if(ore != null){
            vec.set(core).sub(ore.worldx(), ore.worldy());
            float far = vec.len();
            vec.setLength(Math.min(far, unit.type.mineRange * 0.7f)).add(ore.worldx(), ore.worldy());
            unitTo(vec.x, vec.y);
        }
        if(errand == null){
            mine(core);
        }else{
            unit.mineTile = null;
            carrying++;
        }
    }

    /** Ticks that a mined item takes to reach the unit. */
    private static final float IN_FLIGHT = Fx.itemTransfer.lifetime + 1;

    /** Distance over which players can take and hand over items. */
    private static final float REACH = Vars.itemTransferRange * 0.97f;

    /** Time that the unit needs to bring one load from the core to a building. */
    static double tripSeconds(Unit unit, Building to){
        CoreBuild core = unit.team.core();
        double flight = core == null ? 0 : Math.max(0, core.dst(to) - 2 * REACH) / Math.max(0.1, unit.type.speed * 60);
        return 2 * (Vars.state.rules.itemDepositCooldown + flight) + IN_FLIGHT / 60 + 0.1;
    }

    /** Whether the unit can start another errand. */
    boolean idle(){
        return errand == null && cooldown <= 0;
    }

    /** Takes items from the core, or hands them over, under the rules that apply to players. */
    private void carry(CoreBuild core){
        Building target = errand.target;
        Item item = errand.customer.item;
        if(!target.isValid() || target.team != unit.team){
            errand = null;
            return;
        }
        if(cooldown > 0) return;
        if(!errand.loaded){
            //mined items that are still on their way to the unit would replace whatever it holds when they arrive
            if(!unit.within(core, Vars.itemTransferRange) || sinceMining < IN_FLIGHT) return;
            if(unit.stack.amount > 0 && unit.item() != item) putAway(core);
            int n = Math.min(Math.min(errand.amount, core.items.get(item)), unit.maxAccepted(item));
            if(n <= 0){
                errand = null;
                return;
            }
            Call.takeItems(core, item, n, unit);
            taken[item.id] += n;
            errand.loaded = true;
        }else{
            if(!unit.within(target, Vars.itemTransferRange)) return;
            int n = unit.item() == item ? target.acceptStack(item, unit.stack.amount, unit) : 0;
            if(n > 0){
                Call.transferItemTo(unit, item, n, unit.x, unit.y, target);
                errand.customer.carried += n;
                errand.customer.due -= n;
            }
            errand = null;
        }
        cooldown = Vars.state.rules.itemDepositCooldown * 60;
    }

    /** Puts what the unit holds into the core. */
    private void putAway(CoreBuild core){
        Item held = unit.item();
        int accepted = core.acceptStack(held, unit.stack.amount, unit);
        if(accepted > 0){
            mined[held.id] += accepted;
            Call.transferItemTo(unit, held, accepted, unit.x + Mathf.range(4f), unit.y + Mathf.range(4f), core);
        }
        unit.clearItem();
    }

    private void unitTo(float x, float y){
        moveTo(goal.set(x, y), 12f, 20f);
    }

    private final Vec2 goal = new Vec2();

    private void mine(CoreBuild core){
        Item held = unit.stack.amount > 0 ? unit.item() : null;
        Item wanted = ore == null ? null : ore.drop();
        if(held != null && (unit.stack.amount >= BATCH || wanted != held || unit.activelyBuilding()) && unit.within(core, Vars.mineTransferRange)){
            putAway(core);
        }
        if(ore != null && unit.validMine(ore)){
            if(unit.mineTile != ore) unit.mineTile = ore;
            if(unit.mining()){
                mining++;
                sinceMining = 0;
            }
        }else if(unit.mineTile != null){
            unit.mineTile = null;
        }
    }

    /** Controller for a new unit that continues where this one ended. */
    Drone copy(){
        Drone d = new Drone();
        d.ore = ore;
        d.starved = starved;
        d.building = building;
        d.mining = mining;
        d.carrying = carrying;
        System.arraycopy(mined, 0, d.mined, 0, mined.length);
        System.arraycopy(taken, 0, d.taken, 0, taken.length);
        return d;
    }

    public Unit unit(){
        return unit;
    }
}
