package qm.game;

import arc.math.geom.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.model.*;

/** Copies the relevant part of the world into a {@link Grid}. Must run on the game thread. */
public final class WorldScanner{
    private WorldScanner(){}

    /**
     * @param mine tells which existing buildings belong to the agent and may therefore be planned over; may be null
     * @param include area in tiles that has to be covered as well, because the agent has built there; may be null
     */
    public static Grid scan(Team team, Zone zone, CoreBuild core, Own mine, Rect include){
        Rect b = zone.bounds();
        if(include != null) b = b == null ? include : b.merge(include);
        int half = (core.block.size - 1) / 2;
        int cx = core.tile.x - half, cy = core.tile.y - half, cs = core.block.size;
        int margin = 4;
        int x1 = cx - margin, y1 = cy - margin, x2 = cx + cs + margin, y2 = cy + cs + margin;
        if(b != null){
            x1 = Math.min(x1, (int)b.x - 1);
            y1 = Math.min(y1, (int)b.y - 1);
            x2 = Math.max(x2, (int)(b.x + b.width) + 1);
            y2 = Math.max(y2, (int)(b.y + b.height) + 1);
        }
        x1 = Math.max(0, x1);
        y1 = Math.max(0, y1);
        x2 = Math.min(Vars.world.width(), x2);
        y2 = Math.min(Vars.world.height(), y2);

        Grid g = new Grid(x2 - x1, y2 - y1, x1, y1);
        g.coreX = cx - x1;
        g.coreY = cy - y1;
        g.coreSize = cs;
        for(int y = 0; y < g.h; y++){
            for(int x = 0; x < g.w; x++){
                Tile t = Vars.world.tile(x + x1, y + y1);
                int i = g.idx(x, y);
                g.zone[i] = zone.get(x + x1, y + y1);
                Item drop = t.drop();
                if(drop != null) g.ore[i] = drop.id;
                g.free[i] = isFree(team, t, mine);
                boolean others = t.build != null && (mine == null || !mine.owns(t));
                g.emits[i] = others && emits(t.block());
                g.accepts[i] = others && t.team() == team && (t.block().hasItems || t.block().acceptsItems) && !(t.block() instanceof Drill) && !(t.block() instanceof CoreBlock);
                if(others && (t.block() instanceof Conveyor || t.block() instanceof Duct)){
                    int fx = x + Geometry.d4x(t.build.rotation), fy = y + Geometry.d4y(t.build.rotation);
                    if(g.in(fx, fy)) g.fed[g.idx(fx, fy)] = true;
                }
                if(t.floor().liquidDrop == Liquids.water && (mine != null && mine.owns(t) || t.block() == Blocks.air && Build.validPlaceIgnoreUnits(Blocks.mechanicalPump, team, t.x, t.y, 0, true, true))) g.water[i] = t.floor().liquidMultiplier;
            }
        }
        return g;
    }

    /** Whether a block passes items to neighbours without being asked. */
    private static boolean emits(Block b){
        return b instanceof Drill || b instanceof GenericCrafter || b instanceof Separator || b instanceof Router || b instanceof Sorter
            || b instanceof OverflowGate || b instanceof Unloader || b instanceof ItemBridge || b instanceof Junction || b instanceof MassDriver;
    }

    private static boolean isFree(Team team, Tile t, Own mine){
        if(t.floor().isDeep()) return false;
        if(mine != null && mine.owns(t)) return true;
        if(t.block() != Blocks.air && !t.block().alwaysReplace) return false;
        return Build.validPlaceIgnoreUnits(Blocks.conveyor, team, t.x, t.y, 0, true, true);
    }

    /** Ownership test for buildings. */
    public interface Own{
        boolean owns(Tile tile);
    }
}
