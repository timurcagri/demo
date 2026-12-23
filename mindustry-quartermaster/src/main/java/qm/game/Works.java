package qm.game;

import arc.math.geom.*;
import mindustry.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.storage.*;
import qm.layout.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;

/** Connects a blueprint with the world: what of it stands, and which orders would build the rest. Game thread only. */
public final class Works{
    public final Blueprint bp;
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

    /** Whether the placement, or something at least as good, stands. */
    public boolean stands(Placement p){
        Tile t = origin(p);
        if(t == null || t.build == null || t.build.team != team || t.build.tile != t) return false;
        Block want = CatalogReader.block(p.block), is = t.block();
        if(p.block instanceof Catalog.Belt){
            if(is instanceof OverflowGate && !(want instanceof OverflowGate)) return true;
            return is instanceof Conveyor c && c.speed >= ((Conveyor)want).speed - 1e-6f && t.build.rotation == p.rotation;
        }
        if(p.block instanceof Catalog.Drill d){
            return is instanceof Drill b && is.size == want.size && (is == want || b.tier >= d.tier);
        }
        if(is != want || want.rotate && t.build.rotation != p.rotation) return false;
        if(p.configKind == Placement.ITEM) return t.build.config() == Vars.content.item(p.configA);
        if(p.configKind == Placement.LINK) return t.build.config() instanceof Point2 q && q.x == p.configA && q.y == p.configB;
        return true;
    }

    /** Parts of a step that are not standing. */
    public List<Placement> missing(Economy.Step s, boolean[] treeFast){
        List<Placement> out = new ArrayList<>();
        for(Placement p : bp.parts(s, treeFast)) if(!stands(p)) out.add(p);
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
        Economy.Start s = Economy.Start.fresh(bp, like.stock, like.core);
        s.capacity = like.capacity;
        s.byHand = like.byHand;
        s.otherIncome = like.otherIncome;
        s.reserve = like.reserve;
        boolean[] slow = new boolean[bp.treeCount], any = new boolean[bp.treeCount];
        for(int l = 0; l < bp.lineCount; l++){
            Line line = bp.layout.lines.get(l);
            int k = line.length();
            while(k > 0 && stands(bp.belt(l, k - 1, false))){
                k--;
                if(bp.fast != null && bp.wide[l][k]){
                    any[bp.treeOf[l]] = true;
                    if(!stands(bp.belt(l, k, true))) slow[bp.treeOf[l]] = true;
                }
            }
            s.lineBuilt[l] = k;
        }
        for(int k = 0; k < bp.treeCount; k++) s.treeFast[k] = like.treeFast[k] || any[k] && !slow[k];
        for(int i = 0; i < bp.drills.size(); i++){
            Blueprint.Drill d = bp.drills.get(i);
            if(d.line != -1 && s.lineBuilt[d.line] > d.pos) continue;
            for(int v = d.levels.length - 1; v >= 0; v--){
                if(!stands(d.placement(v))) continue;
                s.drillLevel[i] = v;
                break;
            }
        }
        for(int i = 0; i < bp.lineSlots.size(); i++) s.lineSlot[i] = recipe(bp.lineSlots.get(i));
        for(int i = 0; i < bp.coreSlots.size(); i++){
            Slot slot = bp.coreSlots.get(i);
            int r = recipe(slot);
            if(r == -1) continue;
            boolean ok = true;
            for(Placement p : slot.shared) ok &= stands(p);
            if(!ok) continue;
            s.coreSlot[i] = r;
            s.coreSlotPanels[i] = cat.crafters.get(r).power > 0 && (slot.generator == null || !stands(slot.generator));
        }
        for(int i = 0; i < bp.demands.size(); i++){
            boolean ok = true;
            for(Placement p : bp.demands.get(i).parts) ok &= stands(p);
            s.demandDone[i] = ok;
        }
        return s;
    }

    private int recipe(Slot slot){
        for(int r = 0; r < slot.parts.length; r++){
            if(slot.parts[r] == null) continue;
            boolean ok = true;
            for(Placement p : slot.parts[r]) ok &= stands(p);
            if(ok) return r;
        }
        return -1;
    }
}
