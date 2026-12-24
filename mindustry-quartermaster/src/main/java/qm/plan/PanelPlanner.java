package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;

/**
 * Finds places for solar panels. A panel shares power with everything that it touches, so a patch of panels beside a factory or
 * drill supplies it without cables. Panels that stand already are used first.
 */
final class PanelPlanner{
    /** Cost of a tile, of one with ore below it that a drill might want one day, and of one close to the core, where belts have to pass. */
    private static final int TILE = 10, ORE = 20, CROWDED = 30;

    private final Layout l;
    private final Grid g;
    private final Catalog.Generator panel;
    private final Standing ground;
    /** Tiles whose panels belong to somebody. */
    private final boolean[] taken;

    /** @param panel generator that needs nothing, may be null */
    PanelPlanner(Layout l, Catalog.Generator panel, Standing ground){
        this.l = l;
        g = l.g;
        this.panel = panel;
        this.ground = ground;
        taken = new boolean[g.w * g.h];
    }

    /** Tiles that may be used although they are reserved. */
    interface Extra{
        boolean allows(int x, int y);
    }

    /** Number of panels that supply the given power. */
    int count(double power){
        return (int)Math.ceil(power / panel.power - 1e-6);
    }

    /**
     * A patch of so many panels, or of fewer if there is no space, beside a square. Every beginning of the list is connected with the
     * square, so a consumer that needs less can use the first ones only. Nothing is reserved yet.
     */
    List<Placement> patch(int x, int y, int size, int count, Extra extra){
        List<Placement> out = new ArrayList<>();
        if(panel == null || count == 0) return out;
        int[] cost = new int[g.w * g.h];
        Arrays.fill(cost, Integer.MAX_VALUE);
        PriorityQueue<int[]> open = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        for(int k = 0; k < size; k++){
            reach(x - 1, y + k, 0, cost, open, extra);
            reach(x + size, y + k, 0, cost, open, extra);
            reach(x + k, y - 1, 0, cost, open, extra);
            reach(x + k, y + size, 0, cost, open, extra);
        }
        while(!open.isEmpty() && out.size() < count){
            int[] o = open.poll();
            int t = o[1], tx = t % g.w, ty = t / g.w;
            if(o[0] > cost[t]) continue;
            out.add(new Placement(panel, tx, ty, 0));
            for(int s = 0; s < 4; s++) reach(tx + Dir.DX[s], ty + Dir.DY[s], o[0], cost, open, extra);
        }
        return out;
    }

    private void reach(int x, int y, int from, int[] cost, PriorityQueue<int[]> open, Extra extra){
        if(!g.in(x, y)) return;
        int t = g.idx(x, y), c = from;
        if(taken[t]) return;
        Placement p = ground.at(x, y);
        if(p == null || p.block != panel){
            if(!l.isBuildable(x, y) && (extra == null || !extra.allows(x, y))) return;
            c += TILE;
            if(g.ore[t] >= 0 && !l.sites.cat.items[g.ore[t]].lowPriority) c += ORE;
            if(g.coreDistance(x, y) <= 2) c += CROWDED;
        }
        if(c >= cost[t]) return;
        cost[t] = c;
        open.add(new int[]{c, t});
    }

    /** Keeps everything else away from the places. */
    void take(List<Placement> patch){
        for(Placement p : patch){
            taken[g.idx(p.x, p.y)] = true;
            l.reserve(p.x, p.y, 1);
        }
    }
}
