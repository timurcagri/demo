package qm.bench;

import qm.layout.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;

/**
 * Follows every item through a set of buildings by the rules of the game and reports where something ends up that does not belong
 * there. It shares no code with the planner and does not know what the planner had in mind, except which item each dedicated belt
 * and each consumer is meant to get.
 */
final class Audit{
    private final Problem p;
    private final Grid g;
    private final Catalog cat;
    private final Placement[] cover;
    /** Number of the demand whose building covers a tile, plus one; -1 for other buildings of the player that take items. */
    private final int[] player;
    /** Demand on an empty tile, plus one. */
    private final int[] wanted;
    private final Set<Long> visited = new HashSet<>();
    private final Map<Integer, Set<Integer>> seen = new HashMap<>(), got = new HashMap<>();
    private final Map<Integer, List<Integer>> incoming = new HashMap<>();
    private final Set<Integer> stuck = new HashSet<>(), handsOn = new HashSet<>();
    /** Lower left corners of drills and factories that cannot get rid of what they make. */
    private final Set<Integer> idle = new HashSet<>();
    /** Items by lane of a junction: tile * 4 + direction. */
    private final Map<Integer, Set<Integer>> lanes = new HashMap<>();
    private final ArrayDeque<int[]> queue = new ArrayDeque<>();
    final List<String> errors = new ArrayList<>();
    /** Tile of the first error. */
    int where = -1;

    /** Buildings that may hand items to buildings of the player because those have been put next to them. */
    private final Set<Placement> excused;

    Audit(Problem p, Collection<Placement> built, Set<Placement> excused){
        this.p = p;
        this.excused = excused;
        g = p.grid;
        cat = p.cat;
        cover = new Placement[g.w * g.h];
        player = new int[g.w * g.h];
        wanted = new int[g.w * g.h];
        for(int t = 0; t < player.length; t++) if(g.accepts[t]) player[t] = -1;
        for(int i = 0; i < p.demands.size(); i++){
            Demand d = p.demands.get(i);
            if(d.size == 0 && g.in(d.x, d.y)) wanted[g.idx(d.x, d.y)] = i + 1;
            for(int y = d.by; y < d.by + d.size; y++) for(int x = d.bx; x < d.bx + d.size; x++) if(g.in(x, y)) player[g.idx(x, y)] = i + 1;
        }
        for(Placement q : built){
            for(int y = q.y; y < q.y + q.block.size; y++){
                for(int x = q.x; x < q.x + q.block.size; x++){
                    int t = g.idx(x, y);
                    if(cover[t] != null) error(t, cover[t] + " and " + q + " overlap");
                    if(player[t] != 0) error(t, q + " covers a building of the player");
                    if(g.isCore(x, y)) error(t, q + " covers the core");
                    cover[t] = q;
                }
            }
            if(q.block == cat.bridge && q.configKind == Placement.LINK) incoming.computeIfAbsent(g.idx(q.x + q.configA, q.y + q.configB), k -> new ArrayList<>()).add(Dir.opposite(direction(q.configA, q.configB)));
        }
        for(Placement q : built) source(q);
        while(!queue.isEmpty()){
            int[] s = queue.poll();
            expand(s[0], s[1], s[2], s[3]);
        }
    }

    /** Checks that a new ground plan knows the value of what stands. */
    void remembers(Plan old, Economy.Start state, Plan again){
        double before = old.economy(state).gain(state), after = again.economy(again.start).gain(again.start);
        //more drills on a full belt may yield less, but that is not a matter of what the plan knows
        double had = assets(old, state), has = assets(again, again.start);
        if(after > before - 0.03 * Math.abs(before) - 0.05 || has > had - 0.03 * had - 0.01) return;
        errors.add(String.format("a new ground plan forgets something that stands: income %s instead of %s, value %.2f instead of %.2f", Inspect.vec(cat, again.economy(again.start).income(again.start)),
            Inspect.vec(cat, old.economy(state).income(state)), after, before));
    }

    /** Value per second of what the drills and factories that work could yield at best. */
    private double assets(Plan p, Economy.Start state){
        double sum = 0;
        boolean[] wet = new boolean[p.bp.drills.size()];
        int[] stage = new int[p.bp.waterNets];
        for(Blueprint.Water w : p.bp.waters) if(stage[w.net]++ < state.waterDone[w.net]) for(int d : w.drills) wet[d] = true;
        for(int d = 0; d < wet.length; d++){
            Blueprint.Drill o = p.bp.drills.get(d);
            int l = state.drillLevel[d];
            if(l >= 0) sum += p.price[o.item] * o.rates[l] * (wet[d] ? o.levels[l].waterBoost : 1);
        }
        for(int r : state.lineSlot) if(r != -1) sum += added(p, cat.crafters.get(r));
        for(int r : state.coreSlot) if(r != -1) sum += added(p, cat.crafters.get(r));
        return sum;
    }

    private double added(Plan p, Catalog.Crafter c){
        double v = 0;
        for(int i = 0; i < c.in.length; i++) v += p.price[i] * (c.out[i] - c.in[i]);
        return Math.max(0, v);
    }

    /** Compares what happens with what a blueprint promises, as far as it has been built. */
    void compare(Blueprint bp, Economy.Start state){
        for(int l = 0; l < bp.lineCount; l++){
            Line line = bp.layout.lines.get(l);
            for(int k = state.lineBuilt[l]; k < line.length(); k++){
                int t = line.tiles[k];
                //what passes a junction in another direction does not matter
                boolean junction = cover[t] != null && cover[t].block == cat.junction;
                for(int i : junction ? lanes.getOrDefault(t * 4 + line.dirs[k], Set.of()) : seen.getOrDefault(t, Set.of())) if(line.only != -1 && i != line.only) error(t, "belt for " + cat.items[line.only].name + " gets " + cat.items[i].name);
                if(stuck.contains(junction ? -1 - (t * 4 + line.dirs[k]) : t)) error(t, "items cannot leave " + cover[t] + " on line " + l + " " + k + "/" + line.length() + (line.only == -1 ? "" : " for " + cat.items[line.only].name));
            }
        }
        for(int l = 0; l < bp.lineCount; l++) for(int k = state.lineBuilt[l]; k < bp.layout.lines.get(l).length(); k++){
            int t = bp.layout.lines.get(l).tiles[k];
            if(cover[t] == null || cover[t].block != cat.bridge || cover[t].configKind == Placement.LINK || !incoming.containsKey(t)) continue;
            int x = t % g.w, y = t / g.w, belts = 0;
            for(int s = 0; s < 4; s++){
                int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
                if(!incoming.get(t).contains(s) && g.in(nx, ny) && cover[g.idx(nx, ny)] != null && cover[g.idx(nx, ny)].block instanceof Catalog.Belt b && accepts(nx, ny, s, 0, false)) belts++;
            }
            if(belts > 1) error(t, "a bridge ends beside " + belts + " belts");
        }
        for(int i = 0; i < bp.drills.size(); i++){
            Blueprint.Drill d = bp.drills.get(i);
            if(state.drillLevel[i] >= 0 && idle.contains(g.idx(d.x, d.y))) error(g.idx(d.x, d.y), "nothing takes " + cat.items[d.item].name + " from a drill on line " + d.line + " " + d.pos);
        }
        //factories of earlier plans may have lost their belt
        for(int i = 0; i < bp.lineSlots.size(); i++) if(state.lineSlot[i] != -1) checkFactory(bp.lineSlots.get(i).parts[state.lineSlot[i]]);
        for(int i = 0; i < bp.coreSlots.size(); i++) if(state.coreSlot[i] != -1) checkFactory(bp.coreSlots.get(i).parts[state.coreSlot[i]]);
        //the last belt to an empty demand tile is where the items are wanted
        for(SupplyPlanner.Outlet o : bp.outlets){
            Line line = bp.layout.lines.get(o.line);
            int t = line.tiles[line.length() - 1];
            if(p.demands.get(o.demand).size > 0 || state.lineBuilt[o.line] == line.length()) continue;
            got.put(o.demand + 1, seen.getOrDefault(t, Set.of()));
            if(handsOn.contains(t)) error(t, "the belt on a demand tile hands items on");
        }
        for(var e : got.entrySet()){
            int who = e.getKey();
            for(int i : e.getValue()){
                if(who < 0) error(-1, "a building of the player gets " + cat.items[i].name);
                else if(p.demands.get(who - 1).item != i) error(tile(who - 1), "demand for " + cat.items[p.demands.get(who - 1).item].name + " gets " + cat.items[i].name);
            }
        }
        boolean[] linked = new boolean[bp.outlets.size()], works = new boolean[bp.nets];
        for(int i = 0; i < bp.links.size(); i++){
            SupplyPlanner.Link k = bp.links.get(i);
            if(!state.linkDone[i]) continue;
            if(k.outlet != -1) linked[k.outlet] = true;
            else if(k.core || seen.getOrDefault(k.trunk == -1 ? -1 : bp.layout.lines.get(k.trunk).tiles[k.trunkPos], Set.of()).contains(item(bp, k.net))) works[k.net] = true;
        }
        for(int o = 0; o < linked.length; o++){
            SupplyPlanner.Outlet u = bp.outlets.get(o);
            boolean on = works[u.net];
            for(int q = o, guard = 0; on && bp.outlets.get(q).parent != -1 && guard < 99; q = bp.outlets.get(q).parent, guard++) on = linked[q];
            if(on && !got.getOrDefault(u.demand + 1, Set.of()).contains(u.item)) error(tile(u.demand), "demand for " + cat.items[u.item].name + " does not get anything");
        }
    }

    //region water

    /** Follows the water from the pumps and checks that every drill gets what it has been promised, and that nothing is lost on the way. */
    void water(Blueprint bp, Economy.Start state){
        //pipes that stand for something that is not finished may be open
        Set<Integer> unfinished = new HashSet<>();
        Set<Placement> known = new HashSet<>();
        int[] left = state.waterDone.clone();
        for(Blueprint.Water w : bp.waters){
            if(left[w.net]-- <= 0){
                for(Placement q : w.parts) unfinished.add(g.idx(q.x, q.y));
                //if pipes of the extension stand already, its drills share the water until there are enough pumps
                for(int i : w.drills) known.add(cover[g.idx(bp.drills.get(i).x, bp.drills.get(i).y)]);
            }
            for(int i : w.thirsty) known.add(cover[g.idx(bp.drills.get(i).x, bp.drills.get(i).y)]);
        }
        //which pumps feed the same things, as a forest of tiles
        int[] group = new int[g.w * g.h];
        for(int t = 0; t < group.length; t++) group[t] = t;
        Map<Integer, Set<Placement>> drinks = new HashMap<>();
        List<Placement> pumps = new ArrayList<>();
        Set<Placement> all = new LinkedHashSet<>();
        for(Placement q : cover) if(q != null) all.add(q);
        for(Placement q : all){
            if(q.block != cat.pump) continue;
            pumps.add(q);
            int from = g.idx(q.x, q.y);
            if(g.water[from] <= 0) error(from, "a pump stands on dry land");
            Set<Integer> been = new HashSet<>(Set.of(from));
            ArrayDeque<Integer> open = new ArrayDeque<>(been);
            while(!open.isEmpty()){
                int t = open.poll();
                join(group, from, t);
                Placement p = cover[t];
                if(p.block == cat.liquidBridge && p.configKind == Placement.LINK && linked(p)){
                    int e = g.idx(p.x + p.configA, p.y + p.configB);
                    if(been.add(e)) open.add(e);
                    continue;
                }
                for(int s = 0; s < 4; s++){
                    int x = t % g.w + Dir.DX[s], y = t / g.w + Dir.DY[s];
                    if(p.block == cat.conduit && s != p.rotation || p.block == cat.liquidBridge && arrives(p, s) || !g.in(x, y)) continue;
                    int n = g.idx(x, y);
                    Placement o = cover[n];
                    if(o == null){
                        if(p.block == cat.conduit && player[n] == 0 && g.free[n] && !g.isCore(x, y) && g.zone[t] && !unfinished.contains(t)) error(t, "a conduit leaks");
                        continue;
                    }
                    if(o.block instanceof Catalog.Drill d && d.water > 0) drinks.computeIfAbsent(from, k -> new HashSet<>()).add(o);
                    boolean takes = o.block == cat.liquidRouter || o.block == cat.conduit && o.rotation != Dir.opposite(s)
                        || o.block == cat.liquidBridge && !(o.configKind == Placement.LINK && linked(o) && direction(o.configA, o.configB) == Dir.opposite(s));
                    //what ends a bridge takes nothing but what comes over it
                    if(o.block == cat.liquidBridge && !(o.configKind == Placement.LINK && linked(o))) takes = false;
                    if(takes && been.add(n)) open.add(n);
                }
            }
        }
        Map<Integer, Double> flow = new HashMap<>(), need = new HashMap<>();
        Map<Placement, Integer> served = new HashMap<>();
        for(Placement q : pumps){
            int from = g.idx(q.x, q.y);
            for(Placement d : drinks.getOrDefault(from, Set.of())){
                Integer other = served.putIfAbsent(d, from);
                if(other != null) join(group, from, other);
            }
        }
        for(Placement q : pumps) flow.merge(find(group, g.idx(q.x, q.y)), g.water[g.idx(q.x, q.y)] * cat.pump.perTile, Double::sum);
        //a drill that is not part of the plan has nowhere to put its items, and one that is full does not use any water
        Set<Placement> working = new HashSet<>();
        for(int i = 0; i < bp.drills.size(); i++) if(state.drillLevel[i] >= 0) working.add(cover[g.idx(bp.drills.get(i).x, bp.drills.get(i).y)]);
        for(var e : served.entrySet()) if(working.contains(e.getKey()) && !known.contains(e.getKey())) need.merge(find(group, e.getValue()), ((Catalog.Drill)e.getKey().block).water, Double::sum);
        int[] done = state.waterDone.clone();
        for(Blueprint.Water w : bp.waters){
            if(done[w.net]-- <= 0) continue;
            for(int i : w.drills){
                if(state.drillLevel[i] < 0) continue;
                Blueprint.Drill d = bp.drills.get(i);
                int t = g.idx(d.x, d.y);
                Integer from = served.get(cover[t]);
                if(from == null) error(t, "no water for a drill");
                else if(flow.get(find(group, from)) < need.getOrDefault(find(group, from), 0.0) * 0.89) error(t, String.format("only %.2f of %.2f water for a drill of net %d", flow.get(find(group, from)) * 60, need.get(find(group, from)) * 60, w.net));
            }
        }
    }

    private boolean linked(Placement p){
        int x = p.x + p.configA, y = p.y + p.configB;
        return g.in(x, y) && cover[g.idx(x, y)] != null && cover[g.idx(x, y)].block == p.block;
    }

    /** Whether something comes over a bridge that ends here from a direction. */
    private boolean arrives(Placement p, int s){
        for(int k = 1; k <= cat.liquidBridgeRange; k++){
            int x = p.x + Dir.DX[s] * k, y = p.y + Dir.DY[s] * k;
            if(!g.in(x, y)) return false;
            Placement o = cover[g.idx(x, y)];
            if(o != null && o.block == p.block && o.configKind == Placement.LINK && x + o.configA == p.x && y + o.configB == p.y) return true;
        }
        return false;
    }

    private static int find(int[] group, int t){
        while(group[t] != t) t = group[t] = group[group[t]];
        return t;
    }

    private static void join(int[] group, int a, int b){
        group[find(group, a)] = find(group, b);
    }

    //endregion

    private void checkFactory(List<Placement> parts){
        for(Placement q : parts) if(q.block instanceof Catalog.Crafter && idle.contains(g.idx(q.x, q.y))) error(g.idx(q.x, q.y), "nothing takes what " + q + " makes");
    }

    private static int item(Blueprint bp, int net){
        for(SupplyPlanner.Outlet o : bp.outlets) if(o.net == net) return o.item;
        return -1;
    }

    private int tile(int demand){
        Demand d = p.demands.get(demand);
        return g.in(d.x, d.y) ? g.idx(d.x, d.y) : -1;
    }

    private void error(int tile, String text){
        if(where == -1) where = tile;
        errors.add(text + (tile == -1 ? "" : " at " + (tile % g.w + g.offX) + "," + (tile / g.w + g.offY)));
    }

    private static int direction(int dx, int dy){
        return dx > 0 ? 0 : dy > 0 ? 1 : dx < 0 ? 2 : 3;
    }

    //region where items come from

    private void source(Placement q){
        List<Integer> items = new ArrayList<>();
        if(q.block instanceof Catalog.Drill d){
            int item = ore(d, q.x, q.y);
            if(item != -1) items.add(item);
        }else if(q.block instanceof Catalog.Crafter c){
            for(int i = 0; i < c.out.length; i++) if(c.out[i] > 0) items.add(i);
        }else if(q.block == cat.unloader){
            if(q.configKind == Placement.ITEM) items.add(q.configA);
            else for(Catalog.Item i : cat.items) items.add(i.id);
        }else return;
        for(int item : items){
            boolean any = false;
            for(int d = 0; d < 4; d++){
                for(int k = 0; k < q.block.size; k++){
                    int x = d == 0 ? q.x + q.block.size : d == 2 ? q.x - 1 : q.x + k, y = d == 1 ? q.y + q.block.size : d == 3 ? q.y - 1 : q.y + k;
                    //unloaders do not fill storage
                    if(q.block == cat.unloader && (g.isCore(x, y) || g.in(x, y) && player[g.idx(x, y)] != 0)) continue;
                    if(!accepts(x, y, d, item, false)) continue;
                    any = true;
                    if(player[g.idx(x, y)] < 0 && !g.isCore(x, y) && excused.contains(q)) continue;
                    enter(x, y, d, item, false);
                }
            }
            if(!any && (q.block instanceof Catalog.Drill || q.block instanceof Catalog.Crafter)) idle.add(g.idx(q.x, q.y));
        }
    }

    /** Copied from the rules of the game: ordinary items first, then the most tiles, then the later item. */
    private int ore(Catalog.Drill d, int x, int y){
        int[] n = new int[cat.itemCount()];
        for(int dy = 0; dy < d.size; dy++) for(int dx = 0; dx < d.size; dx++){
            int o = g.ore[g.idx(x + dx, y + dy)];
            if(o >= 0 && d.canMine(o)) n[o]++;
        }
        int best = -1;
        for(int i = 0; i < n.length; i++){
            if(n[i] == 0) continue;
            if(best == -1 || cat.items[best].lowPriority && !cat.items[i].lowPriority || cat.items[best].lowPriority == cat.items[i].lowPriority && n[i] >= n[best]) best = i;
        }
        return best;
    }

    //endregion
    //region how they move

    private boolean instant(int x, int y){
        if(!g.in(x, y) || cover[g.idx(x, y)] == null) return false;
        Catalog.Block b = cover[g.idx(x, y)].block;
        return b == cat.sorter || b == cat.invertedSorter || b == cat.underflow || b == cat.overflow;
    }

    private boolean building(int x, int y){
        return g.in(x, y) && (g.isCore(x, y) || player[g.idx(x, y)] != 0 || cover[g.idx(x, y)] != null);
    }

    /**
     * Whether a building takes an item sooner or later.
     *
     * @param dir direction in which the item moves
     * @param instant whether it comes from a block that has no storage of its own
     */
    private boolean accepts(int x, int y, int dir, int item, boolean instant){
        if(!g.in(x, y)) return false;
        int t = g.idx(x, y);
        if(g.isCore(x, y) || player[t] != 0) return true;
        Placement q = cover[t];
        if(q == null) return false;
        if(q.block instanceof Catalog.Belt) return dir != Dir.opposite(q.rotation);
        if(q.block == cat.junction) return building(x + Dir.DX[dir], y + Dir.DY[dir]);
        if(q.block == cat.bridge) return q.configKind == Placement.LINK && Dir.opposite(dir) != direction(q.configA, q.configB);
        if(q.block == cat.router) return true;
        if(instant(x, y)) return outs(q, dir, item, instant) != 0;
        if(q.block instanceof Catalog.Crafter c) return c.in[item] > 0;
        if(q.block instanceof Catalog.Generator c) return c.burn > 0 && c.fuel[item];
        return false;
    }

    /** Directions in which a sorter or gate can pass an item on, one bit each. */
    private int outs(Placement q, int dir, int item, boolean instant){
        boolean sorter = q.block == cat.sorter || q.block == cat.invertedSorter;
        boolean match = sorter && (q.configKind == Placement.ITEM && q.configA == item) == (q.block == cat.sorter);
        int out = 0;
        for(int s = 0; s < 4; s++){
            boolean front = s == dir;
            if(s == Dir.opposite(dir) || sorter && front != match) continue;
            int x = q.x + Dir.DX[s], y = q.y + Dir.DY[s];
            if(instant && instant(x, y)) continue;
            if(accepts(x, y, s, item, true)) out |= 1 << s;
        }
        return out;
    }

    private void enter(int x, int y, int dir, int item, boolean instant){
        int t = g.idx(x, y);
        if(visited.add((((long)t * 64 + item) * 4 + dir) * 2 + (instant ? 1 : 0))) queue.add(new int[]{t, dir, item, instant ? 1 : 0});
    }

    private boolean pass(int x, int y, int dir, int item, boolean instant){
        if(!accepts(x, y, dir, item, instant)) return false;
        if(player[g.idx(x, y)] < 0 && !g.isCore(x, y) && excused.contains(cover[g.idx(x - Dir.DX[dir], y - Dir.DY[dir])])) return true;
        enter(x, y, dir, item, instant);
        return true;
    }

    private void expand(int t, int dir, int item, int instant){
        int x = t % g.w, y = t / g.w;
        if(g.isCore(x, y)) return;
        if(player[t] != 0){
            got.computeIfAbsent(player[t], k -> new HashSet<>()).add(item);
            return;
        }
        seen.computeIfAbsent(t, k -> new HashSet<>()).add(item);
        Placement q = cover[t];
        boolean ok = true;
        if(q.block instanceof Catalog.Belt){
            ok = pass(x + Dir.DX[q.rotation], y + Dir.DY[q.rotation], q.rotation, item, false);
            if(wanted[t] != 0){
                if(ok) handsOn.add(t);
                ok = true;
            }
        }else if(q.block == cat.junction){
            ok = pass(x + Dir.DX[dir], y + Dir.DY[dir], dir, item, false);
        }else if(q.block == cat.bridge){
            if(q.configKind == Placement.LINK){
                int bx = x + q.configA, by = y + q.configB;
                ok = g.in(bx, by) && cover[g.idx(bx, by)] != null && cover[g.idx(bx, by)].block == cat.bridge;
                if(ok) enter(bx, by, direction(q.configA, q.configB), item, false);
            }else{
                ok = false;
                for(int s = 0; s < 4; s++) if(!incoming.getOrDefault(t, List.of()).contains(s)) ok |= pass(x + Dir.DX[s], y + Dir.DY[s], s, item, false);
            }
        }else if(q.block == cat.router){
            ok = false;
            for(int s = 0; s < 4; s++) ok |= pass(x + Dir.DX[s], y + Dir.DY[s], s, item, false);
        }else if(instant(x, y)){
            int out = outs(q, dir, item, instant == 1);
            for(int s = 0; s < 4; s++) if((out >> s & 1) != 0) pass(x + Dir.DX[s], y + Dir.DY[s], s, item, true);
        }
        boolean junction = q.block == cat.junction;
        if(junction) lanes.computeIfAbsent(t * 4 + dir, k -> new HashSet<>()).add(item);
        if(!ok) stuck.add(junction ? -1 - (t * 4 + dir) : t);
    }

    //endregion

    /**
     * Surroundings of a tile: arrows are belts, with the first letter of what they carry, or a star for several items; arrows with a
     * wave are conduits, B and b bridges, D drills with the first letter of the ore, Pn is demand n, PP other buildings of the player.
     */
    String draw(int tile, int r){
        StringBuilder sb = new StringBuilder();
        int cx = tile % g.w, cy = tile / g.w;
        for(int y = Math.min(g.h - 1, cy + r); y >= Math.max(0, cy - r); y--){
            sb.append(String.format("%4d ", y + g.offY));
            for(int x = Math.max(0, cx - r); x <= Math.min(g.w - 1, cx + r); x++){
                int t = g.idx(x, y);
                Placement q = cover[t];
                String s;
                if(g.isCore(x, y)) s = "@@";
                else if(player[t] != 0) s = player[t] > 0 ? "P" + player[t] : "PP";
                else if(q == null) s = (wanted[t] != 0 ? "w" : !g.free[t] ? "#" : !g.zone[t] ? "o" : ".") + " ";
                else if(q.block instanceof Catalog.Belt){
                    var i = seen.getOrDefault(t, Set.of());
                    s = "" + ">^<v".charAt(q.rotation) + (i.isEmpty() ? ' ' : i.size() > 1 ? '*' : cat.items[i.iterator().next()].name.charAt(0));
                }else if(q.block instanceof Catalog.Drill d) s = "D" + (ore(d, q.x, q.y) == -1 ? "?" : cat.items[ore(d, q.x, q.y)].name.charAt(0));
                else if(q.block == cat.bridge) s = q.configKind == Placement.LINK ? "B" + ">^<v".charAt(direction(q.configA, q.configB)) : "Be";
                else if(q.block == cat.conduit) s = "~" + ">^<v".charAt(q.rotation);
                else if(q.block == cat.liquidBridge) s = q.configKind == Placement.LINK ? "b" + ">^<v".charAt(direction(q.configA, q.configB)) : "be";
                else{
                    String[] n = q.block.name.split("-");
                    s = Character.toUpperCase(n[0].charAt(0)) + (n.length > 1 ? n[1].substring(0, 1) : n[0].substring(1, 2));
                }
                sb.append(s).append(' ');
            }
            sb.append('\n');
        }
        return sb.append("     from x=").append(Math.max(0, cx - r) + g.offX).toString();
    }
}
