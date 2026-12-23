package qm.plan;

import qm.model.*;

import java.util.*;

/** Buildings that stand, found by the tile of their lower left corner. */
public final class Standing implements Blueprint.Ground{
    private final Map<Integer, Placement> at = new HashMap<>();
    private final Grid g;

    public Standing(Grid g){
        this.g = g;
    }

    public void put(Placement p){
        if(g.in(p.x, p.y)) at.put(g.idx(p.x, p.y), p);
    }

    @Override
    public Placement at(int x, int y){
        return g.in(x, y) ? at.get(g.idx(x, y)) : null;
    }

    @Override
    public boolean core(int x, int y){
        return g.isCore(x, y);
    }

    /** Takes everything away that overlaps a square, then puts the placement there. */
    public void replace(Placement p){
        at.values().removeIf(o -> o.x < p.x + p.block.size && p.x < o.x + o.block.size && o.y < p.y + p.block.size && p.y < o.y + o.block.size);
        put(p);
    }

    public void remove(Placement p){
        at.remove(g.idx(p.x, p.y), p);
    }

    public Collection<Placement> all(){
        return at.values();
    }
}
