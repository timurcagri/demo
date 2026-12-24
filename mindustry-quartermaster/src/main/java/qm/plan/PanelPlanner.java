package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;

/**
 * Finds places for solar panels. A panel shares power with everything that it touches, so a patch of panels beside a factory or
 * drill supplies it without cables, and patches that touch each other act as one. Panels that stand already are used first, but not
 * those that others depend on.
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
    /** Who has been using a standing panel so far, and the buildings that conduct power, by tile. */
    private final Map<Integer, Placement> users = new HashMap<>(), wired = new HashMap<>();

    /** @param panel generator that needs nothing, may be null */
    PanelPlanner(Layout l, Catalog.Generator panel, Standing ground){
        this.l = l;
        g = l.g;
        this.panel = panel;
        this.ground = ground;
        taken = new boolean[g.w * g.h];
        if(panel != null) assign();
    }

    /**
     * Finds out which standing panel supplies whom. Power gets to everything that is connected, so it only matters that the panels of a
     * patch are enough for as many as possible. Those who have a generator beside them only get what the others leave.
     */
    private void assign(){
        List<Placement> all = new ArrayList<>();
        for(Placement p : ground.all()){
            boolean uses = power(p.block) > 0;
            if(uses) all.add(p);
            if(!uses && !(p.block instanceof Catalog.Generator)) continue;
            for(int dy = 0; dy < p.block.size; dy++) for(int dx = 0; dx < p.block.size; dx++) if(g.in(p.x + dx, p.y + dy)) wired.put(g.idx(p.x + dx, p.y + dy), p);
        }
        all.sort(Comparator.<Placement>comparingInt(p -> burns(p) ? 1 : 0).thenComparingInt(p -> count(power(p.block))).thenComparingInt(p -> g.idx(p.x, p.y)));
        for(int pass = 0; pass < 2; pass++){
            for(Placement p : all){
                if(pass == 1 && users.containsValue(p)) continue;
                List<Integer> found = spare(p);
                if(pass == 1 || found.size() == count(power(p.block))) for(int t : found) users.put(t, p);
            }
        }
    }

    /** Standing panels connected with a consumer that nobody uses yet, the closest ones first, and not more than it needs. */
    private List<Integer> spare(Placement consumer){
        List<Integer> out = new ArrayList<>();
        int need = count(power(consumer.block));
        Set<Placement> seen = new HashSet<>(Set.of(consumer));
        ArrayDeque<Placement> open = new ArrayDeque<>(seen);
        while(!open.isEmpty() && out.size() < need){
            Placement p = open.poll();
            if(p.block == panel && !users.containsKey(g.idx(p.x, p.y))) out.add(g.idx(p.x, p.y));
            for(int[] t : around(p)){
                Placement q = g.in(t[0], t[1]) ? wired.get(g.idx(t[0], t[1])) : null;
                if(q != null && (power(p.block) == 0 || power(q.block) == 0) && seen.add(q)) open.add(q);
            }
        }
        return out;
    }

    /** Tiles that share an edge with a building. */
    private static int[][] around(Placement p){
        int n = p.block.size;
        int[][] r = new int[4 * n][];
        for(int k = 0; k < n; k++){
            r[4 * k] = new int[]{p.x - 1, p.y + k};
            r[4 * k + 1] = new int[]{p.x + n, p.y + k};
            r[4 * k + 2] = new int[]{p.x + k, p.y - 1};
            r[4 * k + 3] = new int[]{p.x + k, p.y + n};
        }
        return r;
    }

    private static double power(Catalog.Block b){
        return b instanceof Catalog.Crafter c ? c.power : b instanceof Catalog.Drill d ? d.power : 0;
    }

    /** Whether there is a panel already. */
    private boolean stands(int x, int y){
        Placement p = ground.at(x, y);
        return p != null && p.block == panel;
    }

    /** Whether there is a generator beside a consumer that burns something and is enough for it. */
    private boolean burns(Placement c){
        for(int[] t : around(c)){
            Placement p = ground.at(t[0], t[1]);
            if(p != null && p.block instanceof Catalog.Generator o && o.burn > 0 && o.power >= power(c.block) - 1e-6) return true;
        }
        return false;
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
     * square, directly or by standing panels of others, so a consumer that needs less can use the first ones only. Nothing is reserved
     * yet.
     */
    List<Placement> patch(int x, int y, int size, int count, Extra extra){
        List<Placement> out = new ArrayList<>();
        if(panel == null || count == 0) return out;
        Spread s = new Spread(x, y, size, extra);
        for(Map.Entry<Integer, Placement> e : users.entrySet()) if(s.covers(e.getValue())) s.reach(e.getKey() % g.w, e.getKey() / g.w, 0);
        for(int k = 0; k < size; k++){
            s.reach(x - 1, y + k, 0);
            s.reach(x + size, y + k, 0);
            s.reach(x + k, y - 1, 0);
            s.reach(x + k, y + size, 0);
        }
        while(!s.open.isEmpty() && out.size() < count){
            int[] o = s.open.poll();
            int t = o[1], tx = t % g.w, ty = t / g.w;
            if(o[0] > s.cost[t]) continue;
            if(!s.foreign(tx, ty)) out.add(new Placement(panel, tx, ty, 0));
            for(int d = 0; d < 4; d++) s.reach(tx + Dir.DX[d], ty + Dir.DY[d], o[0]);
        }
        return out;
    }

    /** Search for the cheapest tiles that are connected with a consumer. */
    private final class Spread{
        final int[] cost = new int[g.w * g.h];
        final PriorityQueue<int[]> open = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        final int left, bottom, size;
        final Extra extra;

        Spread(int left, int bottom, int size, Extra extra){
            this.left = left;
            this.bottom = bottom;
            this.size = size;
            this.extra = extra;
            Arrays.fill(cost, Integer.MAX_VALUE);
        }

        void reach(int x, int y, int from){
            if(!g.in(x, y)) return;
            int t = g.idx(x, y), c = from;
            if(!stands(x, y)){
                if(taken[t] || !l.isBuildable(x, y) && (extra == null || !extra.allows(x, y))) return;
                c += TILE;
                if(g.ore[t] >= 0 && !l.sites.cat.items[g.ore[t]].lowPriority) c += ORE;
                if(g.coreDistance(x, y) <= 2) c += CROWDED;
            }
            if(c >= cost[t]) return;
            cost[t] = c;
            open.add(new int[]{c, t});
        }

        /** Whether a panel supplies something else. */
        boolean foreign(int x, int y){
            Placement user = users.get(g.idx(x, y));
            return stands(x, y) && (taken[g.idx(x, y)] || user != null && !covers(user));
        }

        /** Whether a building is the one that is to be supplied, or is going to be replaced by it. */
        boolean covers(Placement p){
            return p.x < left + size && left < p.x + p.block.size && p.y < bottom + size && bottom < p.y + p.block.size;
        }
    }

    /** Keeps everything else away from the places. */
    void take(List<Placement> patch){
        for(Placement p : patch){
            taken[g.idx(p.x, p.y)] = true;
            l.reserve(p.x, p.y, 1);
        }
    }
}
