package qm.game;

import arc.math.*;
import arc.math.geom.*;
import mindustry.*;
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
    /** Items delivered by hand since the start, per item. */
    public final int[] mined = new int[Vars.content.items().size];
    /** Ticks spent building and mining, for statistics. */
    public int building, mining;

    /** Stack size at which mined items are sent to the core. */
    private static final int BATCH = 5;

    @Override
    public void updateTargeting(){
        //the unit is not used for fighting
    }

    @Override
    public void updateMovement(){
        CoreBuild core = unit.closestCore();
        if(core == null) return;
        unit.updateBuilding = true;
        BuildPlan plan = unit.buildPlan();
        if(plan != null){
            //stay where everything that is needed next is in reach
            moveTo(plan, unit.type.buildRange * 0.8f);
            if(unit.activelyBuilding()) building++;
        }else if(ore != null){
            vec.set(core).sub(ore.worldx(), ore.worldy());
            float far = vec.len();
            vec.setLength(Math.min(far, unit.type.mineRange * 0.7f)).add(ore.worldx(), ore.worldy());
            unitTo(vec.x, vec.y);
        }
        mine(core);
    }

    private void unitTo(float x, float y){
        moveTo(goal.set(x, y), 12f, 20f);
    }

    private final Vec2 goal = new Vec2();

    private void mine(CoreBuild core){
        Item held = unit.stack.amount > 0 ? unit.item() : null;
        Item wanted = ore == null ? null : ore.drop();
        if(held != null && (unit.stack.amount >= BATCH || wanted != held || unit.activelyBuilding()) && unit.within(core, Vars.mineTransferRange)){
            int accepted = core.acceptStack(held, unit.stack.amount, unit);
            if(accepted > 0){
                mined[held.id] += accepted;
                Call.transferItemTo(unit, held, accepted, unit.x + Mathf.range(4f), unit.y + Mathf.range(4f), core);
            }else{
                unit.clearItem();
            }
        }
        if(ore != null && unit.validMine(ore)){
            if(unit.mineTile != ore) unit.mineTile = ore;
            if(unit.mining()) mining++;
        }else if(unit.mineTile != null){
            unit.mineTile = null;
        }
    }

    /** Controller for a new unit that continues where this one ended. */
    Drone copy(){
        Drone d = new Drone();
        d.ore = ore;
        d.building = building;
        d.mining = mining;
        System.arraycopy(mined, 0, d.mined, 0, mined.length);
        return d;
    }

    public Unit unit(){
        return unit;
    }
}
