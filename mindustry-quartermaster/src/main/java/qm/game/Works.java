package qm.game;

import arc.math.geom.*;
import mindustry.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.storage.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;

/** Connects a blueprint with the world: what of it stands, and which orders would build the rest. Game thread only. */
public final class Works implements Blueprint.Ground{
    public final Blueprint bp;
    /** Which trees have fast belts and where, as of the last survey. */
    private int[] belts;
    private final Team team;
    private final Grid g;
    private final Catalog cat;

    public Works(Blueprint bp, Team team){
        this.bp = bp;
        this.team = team;
        g = bp.g;
        cat = bp.cat;
    }

    /** World tile that the game uses as the position of a placement. */
    public Tile origin(Placement p){
        int o = p.block.origin();
        return Vars.world.tile(p.x + g.offX + o, p.y + g.offY + o);
    }

    /** Building with its lower left corner on a local tile, translated for the planner. */
    @Override
    public Placement at(int x, int y){
        return read(cat, g, Vars.world.build(x + g.offX, y + g.offY), team, x, y);
    }

    @Override
    public boolean core(int x, int y){
        return Vars.world.build(x + g.offX, y + g.offY) instanceof CoreBlock.CoreBuild c && c.team == team;
    }

    static Placement read(Catalog cat, Grid g, Building b, Team team, int x, int y){
        if(b == null || b.team != team) return null;
        int o = (b.block.size - 1) / 2;
        if(b.tile.x - o - g.offX != x || b.tile.y - o - g.offY != y) return null;
        Catalog.Block c = cat.block(b.block.id);
        if(c == null) return null;
        Object config = b.config();
        if(config instanceof Item i) return Placement.item(c, x, y, i.id);
        if(config instanceof Point2 q && b instanceof ItemBridge.ItemBridgeBuild i && i.link != -1) return Placement.link(c, x, y, 0, q.x, q.y);
        return new Placement(c, x, y, b.block.rotate ? b.rotation : 0);
    }

    /** Whether the placement, or something at least as good, stands. */
    public boolean stands(Placement p){
        return bp.stands(p, this);
    }

    /** Parts that are not standing. */
    public List<Placement> missing(List<Placement> parts){
        List<Placement> out = new ArrayList<>();
        for(Placement p : parts) if(!stands(p)) out.add(p);
        return out;
    }

    /** Order for the builder. */
    public BuildPlan order(Placement p){
        Tile t = origin(p);
        Object config = switch(p.configKind){
            case Placement.ITEM -> Vars.content.item(p.configA);
            case Placement.LINK -> new Point2(p.configA, p.configB);
            default -> null;
        };
        return new BuildPlan(t.x, t.y, p.rotation, CatalogReader.block(p.block), config);
    }

    /** Buildings of the team that have to be taken down before the placement is possible. */
    public List<Building> obstacles(Placement p){
        List<Building> out = new ArrayList<>();
        Block want = CatalogReader.block(p.block);
        for(int dy = 0; dy < p.block.size; dy++){
            for(int dx = 0; dx < p.block.size; dx++){
                Building b = Vars.world.build(p.x + g.offX + dx, p.y + g.offY + dy);
                if(b == null || b.team != team || b instanceof CoreBlock.CoreBuild || out.contains(b)) continue;
                if(b instanceof mindustry.world.blocks.ConstructBlock.ConstructBuild c && c.current == want) continue;
                int o = (b.block.size - 1) / 2, bx = b.tile.x - o - g.offX, by = b.tile.y - o - g.offY;
                boolean inside = bx >= p.x && by >= p.y && bx + b.block.size <= p.x + p.block.size && by + b.block.size <= p.y + p.block.size;
                if(!inside || !want.canReplace(b.block)) out.add(b);
            }
        }
        return out;
    }

    /** Reads the state of the blueprint from the world. */
    public Economy.Start survey(Economy.Start like){
        Economy.Start s = bp.survey(this, like);
        belts = s.treeBelts;
        return s;
    }

    /** What a step still has to build. The step may belong to a ground plan that has been replaced in the meantime. */
    public List<Placement> missing(Economy.Step s){
        return missing(bp.parts(s, belts));
    }

    /** All buildings of the agent within the grid. */
    public static Standing standing(Catalog cat, Grid g, Team team, WorldScanner.Own mine){
        Standing s = new Standing(g);
        for(int y = 0; y < g.h; y++){
            for(int x = 0; x < g.w; x++){
                Building b = Vars.world.build(x + g.offX, y + g.offY);
                if(b == null || !mine.owns(b.tile)) continue;
                Placement p = read(cat, g, b, team, x, y);
                if(p != null) s.put(p);
            }
        }
        return s;
    }
}
