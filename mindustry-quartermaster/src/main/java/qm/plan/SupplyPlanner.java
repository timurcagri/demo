package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;

/**
 * Plans how the player's demands are supplied. Every demand gets a belt of its own that carries nothing but the wanted item. Such
 * a belt can be fed in several ways, and which of them is used when is left to the {@link Scheduler}:
 * <ul>
 * <li>by an unloader at the core, which can deliver everything that is in stock but needs advanced materials;</li>
 * <li>by a tap on a belt that brings the item to the core: a gate that offers everything to a sorter at its side, which lets
 * only the wanted item pass. When the demand is satisfied, the item simply continues to the core;</li>
 * <li>by drills that happen to find the item beside it;</li>
 * <li>by a router in the belt of another demand for the same item.</li>
 * </ul>
 */
public final class SupplyPlanner{
    /** Belt that ends at a demand. */
    public static final class Outlet{
        /** Index into the list of demands. */
        public int demand;
        public int item;
        public int line;
        /** Outlets that are fed together have the same net. */
        public int net;
        /** Items per second that are asked for. */
        double rate;
        /** Outlet from whose belt this one branches off, and the tile there, or -1. */
        public int parent = -1, branch = -1;
        /** Tile between core and belt that is kept for an unloader, or -1, and what protects the belts beside it. */
        int door = -1;
        List<Placement> shields = List.of();
        /** Drills in the way of the belt. */
        List<Placement> removes = new ArrayList<>();
    }

    /** One way to feed a net, or the connection of a branch. */
    public static final class Link{
        public int net;
        /** Outlet that gets connected, for branches; otherwise -1. */
        public int outlet = -1;
        /** Belt tile where the items enter. */
        public int line, pos;
        /** What has to be built besides belts; anything that interrupts a running belt comes last. */
        public List<Placement> parts = new ArrayList<>();
        /** Whether the items are taken from the core. */
        public boolean core;
        /** Tapped belt tile, or -1. */
        public int trunk = -1, trunkPos;
        /** Drills that have to go because they would put something else on the belt, and their numbers in the blueprint. */
        public List<Placement> removes = new ArrayList<>();
        public int[] retires = {};
    }

    /** Cost of sources in tenths of a belt tile. */
    private static final int ROUTER = 20, UNLOADER = 60, IN_THE_WAY = 60, DRILL = 40, STANDING_DRILL = 150, SHIELD = 30;
    /** How many places for a tap are looked at that need a detour. */
    private static final int DETOURS = 12;
    /** Loss per belt tile when places for a tap are compared, in percent of the demand. */
    private static final double TILE = 0.5;

    public final List<Outlet> outlets = new ArrayList<>();
    public final List<Link> links = new ArrayList<>();
    /** Why no belt can lead to a demand, or null; per demand. */
    public final String[] problems;
    public int nets;

    private final Problem p;
    private final Grid g;
    private final Catalog cat;
    private final Tech tech;
    private final int[] tileCost;
    private final PathFinder pf, around;
    private final BlueprintBuilder builder;
    private final boolean unloaders;
    /** Building of the agent on each tile, or null; and what has been planned here that hands out items. */
    private final Placement[] cover, planned;

    public SupplyPlanner(Problem p, Tech tech, int[] tileCost){
        this.p = p;
        this.tech = tech;
        this.tileCost = tileCost.clone();
        g = p.grid;
        cat = p.cat;
        problems = new String[p.demands.size()];
        pf = p.demands.isEmpty() ? null : new PathFinder(g, cat);
        around = p.demands.isEmpty() ? null : new PathFinder(g, cat);
        cover = new Placement[g.w * g.h];
        planned = new Placement[g.w * g.h];
        for(Placement q : p.standing.all()){
            for(int y = q.y; y < q.y + q.block.size; y++) for(int x = q.x; x < q.x + q.block.size; x++) if(g.in(x, y)) cover[g.idx(x, y)] = q;
        }
        unloaders = cat.unloader != null && tech.affordable(cat.unloader, p.stock);
        builder = new BlueprintBuilder(g, cat, tech, p.stock);
    }

    public List<Demand> demands(){
        return p.demands;
    }

    /** Whether a belt that stands or was planned still leads to the demand that it was made for. */
    static boolean valid(Problem p, Line l){
        for(Demand d : p.demands){
            if(d.id != l.demand || d.item != l.only) continue;
            if(l.join != Line.DEMAND) return true;
            int t = l.tiles[l.length() - 1], way = l.dirs[l.length() - 1], x = t % p.grid.w + Dir.DX[way], y = t / p.grid.w + Dir.DY[way];
            //the player may have put something behind the tile that would swallow the items
            if(d.size == 0) return x - Dir.DX[way] == d.x && y - Dir.DY[way] == d.y && !(p.grid.in(x, y) && p.grid.accepts[p.grid.idx(x, y)]);
            return (d.entry >> way & 1) != 0 && x >= d.bx && y >= d.by && x < d.bx + d.size && y < d.by + d.size;
        }
        return false;
    }

    /** Whether there is or will be anything of an item that could be delivered. */
    static boolean available(Problem p, Tech tech, int item){
        return tech.usable[item] || p.stock[item] >= 1;
    }

    //region belts to the demands

    /** Factories hand their products to every belt beside them, so dedicated belts keep a distance from places for factories. */
    public void avoid(int x, int y, int size){
        for(int cy = y - 1; cy <= y + size; cy++){
            for(int cx = x - 1; cx <= x + size; cx++) if(g.in(cx, cy)) tileCost[g.idx(cx, cy)] = PathFinder.INF;
        }
    }

    /** Adds a belt for every demand to a layout that otherwise contains only what stands. */
    public void corridors(Layout l){
        if(p.demands.isEmpty()) return;
        for(Placement q : p.standing.all()) if(q.block instanceof Catalog.Crafter) avoid(q.x, q.y, q.block.size);
        for(Line line : l.lines) if(line.only != -1) guard(l, line);
        for(Placement q : p.standing.all()){
            if(q.block != cat.unloader || q.configKind != Placement.ITEM) continue;
            for(int s = 0; s < 4; s++){
                Placement j = p.standing.at(q.x + Dir.DX[s], q.y + Dir.DY[s]);
                if(j != null && j.block == cat.junction) l.reserve(j.x + Dir.DX[s], j.y + Dir.DY[s], 1);
            }
        }
        List<Integer> open = new ArrayList<>();
        for(int i = 0; i < p.demands.size(); i++){
            Demand d = p.demands.get(i);
            int line = -1;
            for(int k = 0; k < l.lines.size(); k++) if(l.lines.get(k).demand == d.id && l.lines.get(k).join == Line.DEMAND) line = k;
            if(line != -1) outlet(l, i, line);
            else open.add(i);
        }
        //belts that stand and hang on a router
        for(Outlet o : outlets){
            Line line = l.lines.get(o.line);
            for(int s = 0; s < 4 && o.parent == -1; s++){
                int x = line.tiles[0] % g.w + Dir.DX[s], y = line.tiles[0] / g.w + Dir.DY[s];
                Placement r = p.standing.at(x, y);
                if(r == null || r.block != cat.router) continue;
                for(int k = 0; k < outlets.size(); k++){
                    int pos = l.posOf(outlets.get(k).line, g.idx(x, y));
                    if(outlets.get(k) != o && pos != -1) branch(l, o, k, pos);
                }
            }
        }
        //close ones first, others can branch off from them
        open.sort(Comparator.comparingInt(i -> g.coreDistance(p.demands.get(i).x, p.demands.get(i).y)));
        for(int i : open) connect(l, i);
        number(l);
        //where the player wants an item nothing else is built, even if there is no way to get it there
        held = new boolean[problems.length];
        for(int i = 0; i < held.length; i++){
            Demand d = p.demands.get(i);
            held[i] = problems[i] != null && d.size == 0 && l.isFree(d.x, d.y);
            if(held[i]) l.reserve(d.x, d.y, 1);
        }
    }

    /** Which empty demand tiles are only kept free. */
    private boolean[] held;

    /** Keeps others away from the places where a dedicated belt hands out items: behind bridges, and in front of an empty demand tile. */
    private void guard(Layout l, Line line){
        for(int i = 0; i < line.length(); i++) if(line.roles[i] == Line.BRIDGE_OUT) clear(l, line.tiles[i]);
        if(line.join != Line.DEMAND) return;
        int end = line.length() - 1, x = line.tiles[end] % g.w + Dir.DX[line.dirs[end]], y = line.tiles[end] / g.w + Dir.DY[line.dirs[end]];
        for(Demand d : p.demands) if(d.id == line.demand && d.size == 0) l.reserve(x, y, 1);
    }

    private Outlet outlet(Layout l, int demand, int line){
        Demand d = p.demands.get(demand);
        Outlet o = new Outlet();
        o.demand = demand;
        o.item = d.item;
        o.line = line;
        o.rate = d.rate;
        outlets.add(o);
        return o;
    }

    private void branch(Layout l, Outlet o, int parent, int pos){
        o.parent = parent;
        o.branch = pos;
        Line line = l.lines.get(outlets.get(parent).line).copy();
        line.open = Math.min(line.open, pos);
        l.lines.set(outlets.get(parent).line, line);
    }

    /** Assigns nets and tells the belts how much they are going to carry. */
    private void number(Layout l){
        nets = 0;
        for(Outlet o : outlets) o.net = o.parent == -1 ? nets++ : -1;
        for(int guard = 0; guard < outlets.size(); guard++) for(Outlet o : outlets) if(o.net == -1) o.net = outlets.get(o.parent).net;
        double[] need = new double[nets];
        for(Outlet o : outlets) need[o.net] += o.rate;
        for(Outlet o : outlets){
            Line line = l.lines.get(o.line).copy();
            line.limit = need[o.net];
            if(o.parent != -1) line.open = 0;
            l.lines.set(o.line, line);
        }
    }

    private void connect(Layout l, int demand){
        Demand d = p.demands.get(demand);
        if(!available(p, tech, d.item)){
            problems[demand] = "nothing in the zone yields " + cat.items[d.item].name;
            return;
        }
        if(cat.belts.isEmpty()){
            problems[demand] = "there are no belts yet";
            return;
        }
        if(d.size == 0 && !l.isFree(d.x, d.y)){
            problems[demand] = g.usable(d.x, d.y) ? "the tile is not free" : "the tile is outside of the zone";
            return;
        }
        if(d.size == 0 && spoiled(l, d.x, d.y, d.item, null)){
            problems[demand] = "something beside the tile would add other items";
            return;
        }
        if(d.size > 0 && !accessible(d)){
            problems[demand] = "the zone does not reach the building";
            return;
        }
        int[] cost = costs(l, d.item);
        pf.run(l, sinks(l, d, cost), cost);

        int best = PathFinder.INF, tile = -1, dir = -1, door = -1, parent = -1, branch = -1;
        //from the belt of another demand
        for(int k = 0; k < outlets.size() && cat.router != null; k++){
            if(outlets.get(k).item != d.item) continue;
            Line line = l.lines.get(outlets.get(k).line);
            //a router on an empty demand tile would send away what is wanted there
            int last = p.demands.get(outlets.get(k).demand).size == 0 ? line.length() - 1 : line.length();
            for(int i = Math.max(1, fed(l, outlets.get(k)) + 1); i < last; i++){
                if(line.roles[i] != Line.BELT || line.roles[i - 1] == Line.BRIDGE_IN || l.isCrossing(line.tiles[i]) || taken(k, i)) continue;
                if(l.mustBeQuiet(line.tiles[i] % g.w, line.tiles[i] / g.w)) continue;
                int[] s = start(l, line.tiles[i], PathFinder.INF);
                if(s == null || s[0] + ROUTER >= best || !quiet(l, line.tiles[i], s[1], line, i)) continue;
                best = s[0] + ROUTER;
                tile = s[1];
                dir = s[2];
                door = -1;
                parent = k;
                branch = i;
            }
        }
        //from the core
        int cs = g.coreSize, doors = 0;
        for(int k = 0; k < 4 * cs; k++){
            int[] u = BlueprintBuilder.sideTile(g, k / cs, k % cs, 1);
            if(!l.isFree(u[0], u[1]) || l.mustBeQuiet(u[0], u[1])) continue;
            int at = g.idx(u[0], u[1]);
            List<Placement> shields = shields(l, at, -1);
            if(shields == null) continue;
            doors++;
            int[] s = start(l, at, PathFinder.INF);
            if(s == null) continue;
            //a larger core would swallow the unloader
            int c = s[0] + UNLOADER + shields.size() * SHIELD + (l.isBuildable(u[0], u[1]) ? 0 : IN_THE_WAY);
            if(c >= best) continue;
            best = c;
            tile = s[1];
            dir = s[2];
            door = at;
            parent = branch = -1;
        }
        PathFinder.Route route = new PathFinder.Route();
        if(parent == -1 && onlyDrills()){
            //nothing can be taken from the core or from other belts, so drills have to feed this one
            door = -1;
            route = fromOre(l, d, cost);
            if(route == null){
                problems[demand] = NO_SOURCE;
                return;
            }
        }else if(tile == -1){
            problems[demand] = doors == 0 ? NO_ROOM : NO_WAY;
            return;
        }else{
            pf.trace(tile, dir, route);
        }
        Line line = route.line();
        line.only = d.item;
        line.demand = d.id;
        if(!l.fits(line) || !line.isSimple(g.w)){
            problems[demand] = NO_WAY;
            return;
        }
        List<Placement> removes = new ArrayList<>();
        isolate(l, line, removes);
        Outlet o = outlet(l, demand, l.addLine(line) - 1);
        o.removes = removes;
        guard(l, line);
        o.door = door;
        if(parent != -1){
            branch(l, o, parent, branch);
            int t = l.lines.get(outlets.get(parent).line).tiles[branch];
            clear(l, t);
            planned[t] = new Placement(cat.router, t % g.w, t / g.w, 0);
        }else if(door != -1){
            o.shields = shields(l, door, o.line);
            if(o.shields == null){
                //the new belt is in its own way
                o.door = -1;
                return;
            }
            planned[door] = Placement.item(cat.unloader, door % g.w, door / g.w, d.item);
            l.reserve(door % g.w, door / g.w, 1);
            clear(l, door);
            keep(l, o.shields, door);
        }
    }

    /** Longest part of a belt that is led along ore. */
    private static final int LONGEST_LANE = 12;

    /**
     * A belt to a demand that begins with a straight part along ore of the right kind. Weighs what drills on both sides of it could
     * yield against the length of the belt. Returns null if there is no such ore within reach.
     *
     * @param cost per tile, as for the current routes
     */
    private PathFinder.Route fromOre(Layout l, Demand d, int[] cost){
        double each = 0;
        for(Catalog.Drill c : cat.drills) if(c.size == 2 && c.power == 0 && c.canMine(d.item) && tech.affordable(c, p.stock)) each = Math.max(each, c.rate(d.item, 4) / 4);
        if(each <= 0) return null;
        double best = 0;
        int end = -1, lane = 0, dir = -1, way = -1;
        for(int t = 0; t < cost.length; t++){
            for(int s = 0; s < 4; s++){
                int w = pf.bestDir(t, Dir.opposite(s)), x = t % g.w, y = t / g.w;
                if(w == -1) continue;
                double yield = 0;
                for(int k = 0; k < LONGEST_LANE && l.isFree(x, y) && cost[g.idx(x, y)] < PathFinder.INF; k++, x -= Dir.DX[s], y -= Dir.DY[s]){
                    for(int o = 1; o <= 2; o++) for(int side = 1; side <= 3; side += 2){
                        int ox = x + Dir.DX[s + side & 3] * o, oy = y + Dir.DY[s + side & 3] * o;
                        if(l.isBuildable(ox, oy) && g.ore[g.idx(ox, oy)] == d.item) yield += each;
                    }
                    double value = Math.min(d.rate, yield) / d.rate * 100 - (pf.cost[t * 4 + w] / 10.0 + k) * TILE;
                    if(value <= best) continue;
                    best = value;
                    end = t;
                    lane = k;
                    dir = s;
                    way = w;
                }
            }
        }
        if(end == -1) return null;
        PathFinder.Route r = new PathFinder.Route();
        for(int k = lane; k > 0; k--) r.add(g.idx(end % g.w - Dir.DX[dir] * k, end / g.w - Dir.DY[dir] * k), dir, Line.BELT);
        pf.trace(end, way, r);
        return r;
    }

    /** Last position on the belt of an outlet where something that stands already puts items on it, or -1. */
    private int fed(Layout l, Outlet o){
        Line line = l.lines.get(o.line);
        int r = -1;
        for(Line c : l.lines) if(c.join >= 0 && l.lineAt(c.join) == o.line) r = Math.max(r, l.posOf(o.line, c.join));
        for(int d = 0; d < l.drills.size(); d++){
            int[] f = l.feeds(d);
            if(f != null && f[0] == o.line) r = Math.max(r, f[1]);
        }
        for(int i = r + 1; i < line.length(); i++){
            for(int s = 0; s < 4; s++){
                Placement q = p.standing.at(line.tiles[i] % g.w + Dir.DX[s], line.tiles[i] / g.w + Dir.DY[s]);
                if(q != null && (q.block == cat.unloader || q.block == cat.sorter) && q.configKind == Placement.ITEM && q.configA == o.item) r = i;
            }
        }
        return r;
    }

    /** Whether a belt in the zone could touch the consumer. */
    private boolean accessible(Demand d){
        for(int k = 0; k < d.size; k++){
            if((d.entry & 1) != 0 && g.usable(d.bx - 1, d.by + k) || (d.entry & 4) != 0 && g.usable(d.bx + d.size, d.by + k)) return true;
            if((d.entry & 2) != 0 && g.usable(d.bx + k, d.by - 1) || (d.entry & 8) != 0 && g.usable(d.bx + k, d.by + d.size)) return true;
        }
        return false;
    }

    private static final String NO_WAY = "no way for a belt", NO_ROOM = "no room at the core for an unloader", NO_SOURCE = "no unloaders yet, and no ore that a belt could start from";

    /** Where a belt to a demand may end. */
    private PathFinder.Sinks sinks(Layout l, Demand d, int[] cost){
        PathFinder.Sinks s = dedicated();
        s.endCost = cost.clone();
        //a consumer that hands out products cannot put them on a belt that ends in front of it
        for(int y = d.by - 1; y <= d.by + d.size; y++){
            for(int x = d.bx - 1; x <= d.bx + d.size; x++) if(g.in(x, y)) s.endCost[g.idx(x, y)] = cost(l, x, y, d.item, d);
        }
        s.demandTile = g.in(d.x, d.y) ? g.idx(d.x, d.y) : 0;
        s.demandBuilding = d.size > 0;
        s.demandX = d.bx;
        s.demandY = d.by;
        s.demandSize = d.size;
        s.demandEntry = d.entry;
        return s;
    }

    private PathFinder.Sinks dedicated(){
        PathFinder.Sinks s = new PathFinder.Sinks();
        s.core = false;
        s.clean = true;
        s.minSpare = Double.POSITIVE_INFINITY;
        s.capacity = cat.belt().capacity;
        return s;
    }

    /** Cost of a dedicated belt per tile, given everything nearby that might put other items on it. */
    private int[] costs(Layout l, int item){
        int[] c = new int[tileCost.length];
        for(int t = 0; t < c.length; t++) c[t] = cost(l, t % g.w, t / g.w, item, null);
        return c;
    }

    /** @param end consumer that may be beside the tile, or null */
    private int cost(Layout l, int x, int y, int item, Demand end){
        int c = tileCost[g.idx(x, y)];
        if(c >= PathFinder.INF || spoiled(l, x, y, item, end)) return PathFinder.INF;
        if(l.drillOn(x, y) != -1) c += DRILL;
        for(int s = 0; s < 4; s++){
            int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
            if(!g.in(nx, ny)) continue;
            Placement q = cover[g.idx(nx, ny)];
            if(foreign(l, nx, ny, item)) c += q != null && q.block instanceof Catalog.Drill ? STANDING_DRILL : DRILL;
        }
        return c;
    }

    /**
     * Whether something beside a tile, or a belt of the player that leads there, would put other items on a belt.
     *
     * @param end consumer that may be beside the tile, or null
     */
    private boolean spoiled(Layout l, int x, int y, int item, Demand end){
        if(g.fed[g.idx(x, y)]) return true;
        for(int s = 0; s < 4; s++){
            int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
            if(!g.in(nx, ny)) continue;
            Placement q = cover[g.idx(nx, ny)], r = planned[g.idx(nx, ny)];
            boolean consumer = end != null && nx >= end.bx && ny >= end.by && nx < end.bx + end.size && ny < end.by + end.size;
            if(g.emits[g.idx(nx, ny)] && !consumer || q != null && spills(cat, q, item) || r != null && spills(cat, r, item)) return true;
            if(l.isBridgeEnd(nx, ny) && !l.isPure(nx, ny)) return true;
            //the belt in between is or becomes a junction, which passes on what comes from its other side
            int fx = nx + Dir.DX[s], fy = ny + Dir.DY[s];
            if(!l.isBelt(nx, ny) || l.isPure(nx, ny) || !g.in(fx, fy)) continue;
            q = cover[g.idx(fx, fy)];
            r = planned[g.idx(fx, fy)];
            if(q != null && q.block == cat.unloader && spills(cat, q, item) || r != null && r.block == cat.unloader && spills(cat, r, item)) return true;
        }
        return false;
    }

    /** Whether a building of the agent hands other items to its neighbours. Drills are left out, because they can be removed. */
    static boolean spills(Catalog cat, Placement q, int item){
        if(q.block instanceof Catalog.Crafter c){
            for(int i = 0; i < c.out.length; i++) if(i != item && c.out[i] > 0) return true;
            return false;
        }
        if(q.block == cat.unloader) return q.configKind != Placement.ITEM || q.configA != item;
        //a sorter hands everything but its own item to its sides
        return q.block == cat.sorter || q.block == cat.router || q.block == cat.underflow || q.block == cat.overflow || q.block == cat.invertedSorter || q.block == cat.bridge;
    }

    /** Whether a drill that stands or is planned on the tile yields something else. */
    private boolean foreign(Layout l, int x, int y, int item){
        int s = l.siteOn(x, y);
        if(s != -1) return l.sites.item[s] != item;
        Placement q = g.in(x, y) ? cover[g.idx(x, y)] : null;
        return q != null && q.block instanceof Catalog.Drill d && Sites.dominant(g, cat, d, q.x, q.y, ground) && ground[0] != item;
    }

    private final int[] ground = new int[2];

    /** Removes the drills on and beside the tiles of a dedicated belt that would interfere with it. */
    private void isolate(Layout l, Line line, List<Placement> removes){
        for(int t : line.tiles) isolate(l, t % g.w, t / g.w, line.only, removes);
    }

    private void isolate(Layout l, int x, int y, int item, List<Placement> removes){
        makeRoom(l, x, y, removes);
        for(int s = 0; s < 4; s++) if(foreign(l, x + Dir.DX[s], y + Dir.DY[s], item)) makeRoom(l, x + Dir.DX[s], y + Dir.DY[s], removes);
    }

    /** Whether a router stands or is planned on or next to a tile of an outlet's belt. */
    private boolean taken(int outlet, int pos){
        for(Outlet o : outlets) if(o.parent == outlet && Math.abs(o.branch - pos) <= 1) return true;
        return false;
    }

    /** Cheapest beginning of a route next to a source: cost, tile and direction. */
    private int[] start(Layout l, int source, int limit){
        int[] r = null;
        for(int s = 0; s < 4; s++){
            int x = source % g.w + Dir.DX[s], y = source / g.w + Dir.DY[s];
            if(!l.isFree(x, y)) continue;
            int t = g.idx(x, y), d = pf.bestDir(t, Dir.opposite(s));
            if(d == -1 || pf.cost[t * 4 + d] >= limit) continue;
            limit = pf.cost[t * 4 + d];
            r = new int[]{limit, t, d};
        }
        return r;
    }

    /** Whether a router on a belt tile would only feed the belt itself and the new branch. */
    private boolean quiet(Layout l, int tile, int branch, Line line, int pos){
        for(int s = 0; s < 4; s++){
            int x = tile % g.w + Dir.DX[s], y = tile / g.w + Dir.DY[s];
            if(!g.in(x, y)) continue;
            int t = g.idx(x, y);
            if(t == branch || t == line.tiles[pos - 1] || pos + 1 < line.length() && t == line.tiles[pos + 1]) continue;
            if(l.isBelt(x, y)) return false;
        }
        return true;
    }

    /** Keeps belts of others away from the sides of a tile that hands out items. */
    private void clear(Layout l, int tile){
        for(int s = 0; s < 4; s++) l.reserve(tile % g.w + Dir.DX[s], tile / g.w + Dir.DY[s], 1);
    }

    //endregion
    //region sources

    /** Finds the possible sources for every net once the layout is known. May add short belts to the layout. */
    public void sources(Layout l){
        for(int k = 0; k < outlets.size(); k++){
            Outlet o = outlets.get(k);
            if(o.parent != -1){
                Link link = new Link();
                link.net = o.net;
                link.outlet = k;
                link.line = o.line;
                int t = l.lines.get(outlets.get(o.parent).line).tiles[o.branch];
                link.parts.add(new Placement(cat.router, t % g.w, t / g.w, 0));
                link.removes.addAll(o.removes);
                links.add(link);
            }else{
                unloader(l, o);
                tap(l, o);
            }
        }
        for(int i = 0; i < problems.length; i++){
            if(!NO_WAY.equals(problems[i]) && !NO_ROOM.equals(problems[i])) continue;
            Demand d = p.demands.get(i);
            if(held[i]) l.release(d.x, d.y);
            direct(l, i);
            if(held[i] && problems[i] != null) l.reserve(d.x, d.y, 1);
        }
    }

    private void unloader(Layout l, Outlet o){
        if(cat.unloader == null) return;
        Line line = l.lines.get(o.line);
        int door = -1, pos = 0;
        //one that stands
        for(int i = 0; i < line.length() && door == -1; i++){
            for(int s = 0; s < 4 && i < line.open; s++){
                int x = line.tiles[i] % g.w + Dir.DX[s], y = line.tiles[i] / g.w + Dir.DY[s];
                Placement u = p.standing.at(x, y);
                if(u == null || u.block != cat.unloader || u.configKind != Placement.ITEM || u.configA != o.item) continue;
                door = g.idx(x, y);
                pos = i;
            }
        }
        List<Placement> shields = null;
        if(door != -1) shields = shields(l, door, o.line);
        else{
            if(!unloaders) return;
            door = o.door;
            shields = o.shields;
            //belts from earlier plans: any free tile between them and the core
            for(int i = 0; i < line.length() && i < line.open && door == -1; i++){
                for(int s = 0; s < 4 && door == -1; s++){
                    int x = line.tiles[i] % g.w + Dir.DX[s], y = line.tiles[i] / g.w + Dir.DY[s];
                    if(s == line.dirs[i] || !l.isFree(x, y) || l.mustBeQuiet(x, y) || g.coreDistance(x, y) != 1 || !touchesCore(x, y)) continue;
                    shields = shields(l, g.idx(x, y), o.line);
                    if(shields == null) continue;
                    door = g.idx(x, y);
                    pos = i;
                    l.reserve(x, y, 1);
                    keep(l, shields, door);
                }
            }
            if(door == -1) return;
        }
        Link link = new Link();
        link.net = o.net;
        link.core = true;
        link.line = o.line;
        link.pos = pos;
        if(shields != null) link.parts.addAll(shields);
        planned[door] = Placement.item(cat.unloader, door % g.w, door / g.w, o.item);
        link.parts.add(planned[door]);
        link.removes.addAll(o.removes);
        links.add(link);
    }

    /**
     * An unloader puts its items on every belt that it touches. Junctions in place of these belts keep them out, because they only
     * let items pass straight on, and there must be nothing on the other side that could take them. Returns the junctions, or null
     * if one of the belts cannot be protected like this or if there is something else that would take the items.
     *
     * @param own belt that is meant to be fed, or -1
     */
    private List<Placement> shields(Layout l, int door, int own){
        List<Placement> out = new ArrayList<>();
        for(int s = 0; s < 4; s++){
            int x = door % g.w + Dir.DX[s], y = door / g.w + Dir.DY[s], ox = x + Dir.DX[s], oy = y + Dir.DY[s];
            if(!l.isBelt(x, y)){
                if(g.in(x, y) && (passes(cover[g.idx(x, y)]) || passes(planned[g.idx(x, y)]))) return null;
                continue;
            }
            int t = g.idx(x, y), line = l.lineAt(t);
            if(line != -1 && line == own) continue;
            if(passes(planned[t])) return null;
            if(line == -1 || l.mustBeQuiet(x, y) || cat.junction == null || !tech.affordable(cat.junction, p.stock)) return null;
            Line ln = l.lines.get(line);
            int k = l.posOf(line, t);
            if(k == 0 || ln.roles[k] != Line.BELT || ln.dirs[k] != ln.dirs[k - 1] || (ln.dirs[k] & 1) == (s & 1)) return null;
            Placement here = cover[t];
            if(here != null && !(here.block instanceof Catalog.Belt) && here.block != cat.junction) return null;
            for(Line o : l.lines) if(o.join == t) return null;
            //the belt that is meant to be fed may well get something from there, too
            boolean same = own != -1 && l.isBelt(ox, oy) && l.lineAt(g.idx(ox, oy)) == own;
            if(g.in(ox, oy) && !same){
                Placement q = cover[g.idx(ox, oy)];
                if(l.isBelt(ox, oy) || g.accepts[g.idx(ox, oy)] || q != null && !(q.block instanceof Catalog.Crafter)) return null;
            }
            out.add(new Placement(cat.junction, x, y, 0));
        }
        return out;
    }

    /** Whether a building takes any item and passes it on. */
    private boolean passes(Placement q){
        return q != null && (q.block == cat.sorter || q.block == cat.invertedSorter || q.block == cat.underflow || q.block == cat.overflow || q.block == cat.router || q.block == cat.bridge || q.block == cat.junction);
    }

    private boolean besideUnloader(int x, int y){
        for(int s = 0; s < 4; s++){
            int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
            if(!g.in(nx, ny)) continue;
            Placement a = cover[g.idx(nx, ny)], b = planned[g.idx(nx, ny)];
            if(a != null && a.block == cat.unloader || b != null && b.block == cat.unloader) return true;
        }
        return false;
    }

    /** Keeps the tiles behind the junctions beside an unloader free. */
    private void keep(Layout l, List<Placement> shields, int door){
        if(shields != null) for(Placement q : shields) l.reserve(2 * q.x - door % g.w, 2 * q.y - door / g.w, 1);
    }

    private boolean touchesCore(int x, int y){
        for(int s = 0; s < 4; s++) if(g.isCore(x + Dir.DX[s], y + Dir.DY[s])) return true;
        return false;
    }

    /** Whether nothing but drills along its belt can supply a demand. */
    public boolean onlyDrills(){
        return !unloaders && !gates();
    }

    private boolean gates(){
        return cat.underflow != null && cat.sorter != null && tech.affordable(cat.underflow, p.stock) && tech.affordable(cat.sorter, p.stock);
    }

    /** Adds a tap for an outlet whose belt is part of the layout already. */
    private void tap(Layout l, Outlet o){
        if(!gates()) return;
        if(standingTap(l, o)) return;
        Line main = l.lines.get(o.line);
        //everything upstream of the first branch can take a connection
        List<Integer> join = new ArrayList<>();
        for(int i = 0; i < main.length() && i < main.open; i++) if(main.roles[i] == Line.BELT && !l.isCrossing(main.tiles[i])) join.add(main.tiles[i]);
        PathFinder.Sinks sinks = dedicated();
        sinks.join = join.stream().mapToInt(i -> i).toArray();
        Tap t = find(l, o.item, main.limit, sinks, o.line, join, 0);
        if(t == null) return;
        Link link = new Link();
        link.net = o.net;
        link.removes.addAll(o.removes);
        connect(l, link, t, p.demands.get(o.demand), main.limit, o.line);
        spare(l, link, o.item);
    }

    /** Keeps later belts away from places for factories that can supply a tap. */
    private void spare(Layout l, Link link, int item){
        if(link.trunk == -1) return;
        for(Catalog.Crafter c : cat.crafters){
            if(c.out[item] <= 0) continue;
            double[][][] in = ingredients(l, c);
            List<int[]> near = new ArrayList<>();
            for(int i = link.trunk; i < l.lines.size(); i++){
                //how far it is from the beginning of the line to the tap, if it leads there
                int way = i, before = l.lines.get(i).length();
                while(way != -1 && way != link.trunk){
                    int at = l.parentPosOf(way);
                    way = l.parentOf(way);
                    if(way == link.trunk) before += link.trunkPos - at;
                    else if(way != -1) before += l.lines.get(way).length() - at;
                }
                if(way == -1) continue;
                if(i == link.trunk) before = link.trunkPos;
                for(int[] q : places(l, i, c, in)) if(before - q[0] >= c.size) near.add(new int[]{before - q[0], q[1], q[2]});
            }
            near.sort(Comparator.comparingInt(q -> q[0]));
            for(int[] q : near.subList(0, Math.min(3, near.size()))) avoid(q[1], q[2], c.size);
        }
    }

    /** Items per second that pass each tile of each line, per ingredient of a factory. */
    private double[][][] ingredients(Layout l, Catalog.Crafter c){
        double[][][] in = new double[c.in.length][][];
        for(int j = 0; j < c.in.length; j++) if(c.in[j] > 0) in[j] = left(l, j);
        return in;
    }

    /** Places beside a belt where a factory stands or fits. */
    private List<int[]> places(Layout l, int line, Catalog.Crafter c, double[][][] in){
        if(!tech.affordable(c, p.stock) || !BlueprintBuilder.fitsBeside(cat, c) || l.lines.get(line).only != -1) return List.of();
        int root = line;
        while(l.parentOf(root) != -1) root = l.parentOf(root);
        if(l.lines.get(root).join != Line.CORE) return List.of();
        boolean[] items = new boolean[cat.itemCount()];
        for(int i = 0; i < items.length; i++){
            if(in[i] == null) continue;
            items[i] = in[i][line][in[i][line].length - 1] > 0;
            if(!items[i]) return List.of();
        }
        return builder.places(l, line, c, items, links, p.standing);
    }

    /** Demands that no belt from the core can reach may still be supplied directly from a belt that passes by. */
    private void direct(Layout l, int demand){
        if(!gates()) return;
        Demand d = p.demands.get(demand);
        Tap t = find(l, d.item, d.rate, sinks(l, d, costs(l, d.item)), -1, List.of(), Double.NEGATIVE_INFINITY);
        if(t == null || t.connector == null) return;
        Link link = new Link();
        link.net = nets;
        int before = l.lines.size();
        connect(l, link, t, d, d.rate, -1);
        if(l.lines.size() == before) return;
        spare(l, link, d.item);
        nets++;
        outlet(l, demand, before).net = link.net;
        problems[demand] = null;
    }

    /**
     * Finds the best place to divert an item from a belt that leads to the core, together with the belt from there to a sink.
     *
     * @param main dedicated belt that the sorter may touch directly, or -1
     * @param join its tiles where items may enter
     * @param best value that a place must exceed
     */
    private Tap find(Layout l, int item, double need, PathFinder.Sinks sinks, int main, List<Integer> join, double best){
        double[][] flow = flows(l, item);
        double most = 0;
        for(double[] f : flow) for(double v : f) most = Math.max(most, v);
        if(most <= 1e-9) return null;

        //drills that are only planned may give way, for a price
        Layout bare = l.duplicate(s -> stands(l, s));
        int[] cost = costs(l, item);
        pf.run(bare, sinks, cost);

        List<Spot> spots = new ArrayList<>();
        for(int i = 0; i < l.lines.size(); i++){
            Line ln = l.lines.get(i);
            if(ln.only != -1) continue;
            for(int k = 1; k < ln.length() - 1; k++){
                if(flow[i][k] <= 1e-9 || !straight(l, i, k)) continue;
                int d = ln.dirs[k], tx = ln.tiles[k] % g.w, ty = ln.tiles[k] / g.w;
                if(besideUnloader(tx, ty)) continue;
                for(int side = 1; side <= 3; side += 2){
                    int sd = (d + side) & 3, sx = tx + Dir.DX[sd], sy = ty + Dir.DY[sd], vx = sx + Dir.DX[sd], vy = sy + Dir.DY[sd];
                    if(!bare.isFree(sx, sy) || !g.in(vx, vy) || l.mustBeQuiet(tx, ty) || l.mustBeQuiet(sx, sy)) continue;
                    int beside = cost[g.idx(sx, sy)];
                    if(beside >= PathFinder.INF) continue;
                    if(g.isCore(tx - Dir.DX[sd], ty - Dir.DY[sd]) || l.isBelt(tx - Dir.DX[sd], ty - Dir.DY[sd]) || l.isBelt(sx + Dir.DX[d], sy + Dir.DY[d]) || l.isBelt(sx - Dir.DX[d], sy - Dir.DY[d])) continue;
                    int v = g.idx(vx, vy), c = 0, dir = -1;
                    if(join.contains(v)){
                        if(l.lines.get(main).dirs[l.posOf(main, v)] == Dir.opposite(sd)) continue;
                    }else{
                        if(!bare.isFree(vx, vy)) continue;
                        dir = pf.bestDir(v, Dir.opposite(sd));
                        if(dir == -1) continue;
                        c = pf.cost[v * 4 + dir];
                    }
                    spots.add(new Spot(i, k, sd, dir, Math.min(need, flow[i][k]) / need * 100 - (c + beside) / 10.0 * TILE));
                }
            }
        }

        //the values are upper bounds, because a route may turn out to need a detour; so look at the most promising places first
        spots.sort(Comparator.comparingDouble(s -> -s.value()));
        Spot spot = null;
        Line connector = null;
        int detours = 0;
        for(Spot s : spots){
            if(s.value() <= best) break;
            int d = l.lines.get(s.line()).dirs[s.pos()], sd = s.side(), t = l.lines.get(s.line()).tiles[s.pos()];
            int sx = t % g.w + Dir.DX[sd], sy = t / g.w + Dir.DY[sd], v = g.idx(sx + Dir.DX[sd], sy + Dir.DY[sd]);
            double value = s.value();
            Line c = null;
            if(s.dir() != -1){
                //sorter and gate hand everything else to their other sides, so the connector must not pass there
                int[] taboo = {tile(sx + Dir.DX[d], sy + Dir.DY[d]), tile(sx - Dir.DX[d], sy - Dir.DY[d]), tile(t % g.w - Dir.DX[sd], t / g.w - Dir.DY[sd])};
                c = route(pf, v, s.dir());
                if(touches(c, taboo)){
                    if(detours++ >= DETOURS) continue;
                    int[] closed = cost.clone();
                    for(int q : taboo) if(q != -1) closed[q] = PathFinder.INF;
                    around.run(bare, sinks, closed);
                    int dir = around.bestDir(v, Dir.opposite(sd));
                    if(dir == -1) continue;
                    value -= (around.cost[v * 4 + dir] - pf.cost[v * 4 + s.dir()]) / 10.0 * TILE;
                    if(value <= best) continue;
                    c = route(around, v, dir);
                    if(touches(c, taboo)) continue;
                }
                if(!c.isSimple(g.w)) continue;
            }
            spot = s;
            connector = c;
            best = value;
        }
        return spot == null ? null : new Tap(spot.line(), spot.pos(), spot.side(), connector);
    }

    /** Place on a belt, side where the sorter goes, and the belt behind it; null if the sorter touches the belt to the demand. */
    private record Tap(int line, int pos, int side, Line connector){}

    /** Adds a tap to the layout; does nothing if there is no room for it after all. */
    private void connect(Layout l, Link link, Tap tap, Demand d, double need, int main){
        Line trunk = l.lines.get(tap.line);
        int sd = tap.side, tx = trunk.tiles[tap.pos] % g.w, ty = trunk.tiles[tap.pos] / g.w, sx = tx + Dir.DX[sd], sy = ty + Dir.DY[sd];
        isolate(l, sx, sy, d.item, link.removes);
        link.trunk = tap.line;
        link.trunkPos = tap.pos;
        l.reserve(sx, sy, 1);
        Line connector = tap.connector;
        if(connector == null){
            link.line = main;
            link.pos = l.posOf(main, g.idx(sx + Dir.DX[sd], sy + Dir.DY[sd]));
        }else{
            connector.only = d.item;
            connector.demand = d.id;
            connector.limit = need;
            connector.open = 0;
            isolate(l, connector, link.removes);
            if(!l.fits(connector)) return;
            link.line = l.addLine(connector) - 1;
            guard(l, connector);
        }
        parts(link, sx, sy, d.item, tx, ty);
        links.add(link);
        clear(l, g.idx(sx, sy));
        l.reserve(tx - Dir.DX[sd], ty - Dir.DY[sd], 1);
    }

    /**
     * Place for a tap: position on a belt, the side where the sorter goes, and the direction of the connecting belt behind it, or
     * -1 if the sorter touches the belt to the demand.
     */
    private record Spot(int line, int pos, int side, int dir, double value){}

    private int tile(int x, int y){
        return g.in(x, y) ? g.idx(x, y) : -1;
    }

    private static Line route(PathFinder from, int tile, int dir){
        PathFinder.Route r = new PathFinder.Route();
        from.trace(tile, dir, r);
        return r.line();
    }

    private static boolean touches(Line line, int[] tiles){
        for(int t : line.tiles) for(int q : tiles) if(t == q) return true;
        return false;
    }

    private void parts(Link link, int sx, int sy, int item, int tx, int ty){
        planned[g.idx(sx, sy)] = Placement.item(cat.sorter, sx, sy, item);
        planned[g.idx(tx, ty)] = new Placement(cat.underflow, tx, ty, 0);
        link.parts.add(planned[g.idx(sx, sy)]);
        link.parts.add(planned[g.idx(tx, ty)]);
    }

    /** Recognizes a tap from an earlier plan. */
    private boolean standingTap(Layout l, Outlet o){
        int id = p.demands.get(o.demand).id;
        for(int i = 0; i < l.lines.size(); i++){
            Line ln = l.lines.get(i);
            if(ln.demand != id) continue;
            for(int k = 0; k < (i == o.line ? Math.min(ln.length(), ln.open) : 1); k++){
                for(int s = 0; s < 4; s++){
                    int sx = ln.tiles[k] % g.w + Dir.DX[s], sy = ln.tiles[k] / g.w + Dir.DY[s], tx = sx + Dir.DX[s], ty = sy + Dir.DY[s];
                    Placement a = p.standing.at(sx, sy), b = p.standing.at(tx, ty);
                    if(a == null || b == null || a.block != cat.sorter || a.configKind != Placement.ITEM || a.configA != o.item || b.block != cat.underflow) continue;
                    int trunk = l.lineAt(g.idx(tx, ty));
                    if(trunk == -1) continue;
                    Link link = new Link();
                    link.net = o.net;
                    link.line = i;
                    link.pos = k;
                    link.trunk = trunk;
                    link.trunkPos = l.posOf(trunk, g.idx(tx, ty));
                    parts(link, sx, sy, o.item, tx, ty);
                    links.add(link);
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether a drill has been built on a site. */
    private boolean stands(Layout l, int s){
        Placement q = p.standing.at(l.sites.x[s], l.sites.y[s]);
        return q != null && q.block instanceof Catalog.Drill;
    }

    /** Gives up the drill on a tile. */
    private void makeRoom(Layout l, int x, int y, List<Placement> removes){
        Placement q = g.in(x, y) ? cover[g.idx(x, y)] : null;
        if(q != null && q.block instanceof Catalog.Drill && !removes.contains(q)) removes.add(q);
        int i = l.drillOn(x, y);
        if(i != -1) l.removeDrill(i);
    }

    /** Whether items pass straight over the tile, and nothing enters there or right behind it. */
    private boolean straight(Layout l, int line, int k){
        Line ln = l.lines.get(line);
        if(ln.dirs[k] != ln.dirs[k - 1] || ln.dirs[k + 1] != ln.dirs[k]) return false;
        for(int q = k - 1; q <= k + 1; q++){
            if(ln.roles[q] != Line.BELT || l.isCrossing(ln.tiles[q])) return false;
            Placement s = p.standing.at(ln.tiles[q] % g.w, ln.tiles[q] / g.w);
            if(s != null && s.block == cat.underflow && (q != k || besideFactory(ln.tiles[q]))) return false;
            for(Link o : links) if(o.trunk == line && Math.abs(o.trunkPos - q) <= 1) return false;
        }
        for(int i = 0; i < l.lines.size(); i++) if(l.lines.get(i).join == ln.tiles[k]) return false;
        return true;
    }

    private boolean besideFactory(int tile){
        for(int s = 0; s < 4; s++){
            int x = tile % g.w + Dir.DX[s], y = tile / g.w + Dir.DY[s];
            if(g.in(x, y) && cover[g.idx(x, y)] != null && cover[g.idx(x, y)].block instanceof Catalog.Crafter) return true;
        }
        return false;
    }

    /** Items per second of one kind over every tile of the lines that lead to the core, including what factories beside them can make. */
    private double[][] flows(Layout l, int item){
        double[][] f = left(l, item);
        for(Catalog.Crafter c : cat.crafters){
            if(c.out[item] <= 0) continue;
            double[][][] in = ingredients(l, c);
            double[][] made = new double[f.length][];
            for(int i = 0; i < f.length; i++) made[i] = new double[f[i].length];
            //lines come after those that they lead to
            for(int i = f.length - 1; i >= 0; i--){
                List<int[]> places = places(l, i, c, in);
                double[] own = new double[made[i].length];
                for(int q = 0, count = 0, next = 0; q < places.size(); q++){
                    int k = places.get(q)[0];
                    //one factory needs so much of the belt, so that is how many there can be up to here
                    if(k >= next && count < 3){
                        count++;
                        next = k + c.size;
                    }
                    //the products are on the belt when it has passed the factory
                    for(int to = k + c.size; to < own.length; to++) own[to] = Math.max(own[to], Math.min(count, runs(c, in, i, k)) * c.out[item]);
                }
                for(int k = 0; k < own.length; k++){
                    //whatever happens on the way, the ingredients can only be used once
                    made[i][k] = Math.min(made[i][k] + own[k], runs(c, in, i, k) * c.out[item]);
                    f[i][k] += made[i][k];
                }
                int to = l.parentOf(i);
                if(to != -1) for(int k = l.parentPosOf(i); k < made[to].length; k++) made[to][k] += made[i][own.length - 1];
            }
        }
        return f;
    }

    /** Factories of one kind that could work with what passes a tile. */
    private static double runs(Catalog.Crafter c, double[][][] in, int line, int pos){
        double x = Double.POSITIVE_INFINITY;
        for(int j = 0; j < c.in.length; j++) if(c.in[j] > 0) x = Math.min(x, in[j][line][pos] / c.in[j]);
        return x;
    }

    /** What the drills put on the belts, less what the taps that are planned already take away. */
    private double[][] left(Layout l, int item){
        double[][] f = new double[l.lines.size()][];
        for(int i = 0; i < f.length; i++) f[i] = new double[l.lines.get(i).length()];
        add(l, item, 1, f);
        for(Link o : links){
            if(o.trunk == -1 || o.trunk >= f.length || l.lines.get(o.line).only != item) continue;
            double take = Math.min(f[o.trunk][o.trunkPos], l.lines.get(o.line).limit);
            for(int k = o.trunkPos; k < f[o.trunk].length; k++) f[o.trunk][k] = Math.max(0, f[o.trunk][k] - take);
        }
        return f;
    }

    private void add(Layout l, int item, double factor, double[][] f){
        for(int i = 0; i < l.drills.size(); i++){
            int s = l.drills.get(i)[0];
            int[] at = l.feeds(i);
            if(l.sites.item[s] != item || at == null) continue;
            //gates only divert what comes along the belt, not what gets on it beside them
            int[] e = l.entries(s);
            int before = 0;
            for(int k = 0; k < e.length; k += 2) if(e[k] == at[0] && e[k + 1] < at[1]) before++;
            f[at[0]][at[1]] += l.sites.rate[s] * factor * before / Math.max(1, e.length / 2);
            for(int line = at[0], pos = at[1]; line != -1; pos = l.parentPosOf(line), line = l.parentOf(line)){
                for(int k = pos + 1; k < f[line].length; k++) f[line][k] += l.sites.rate[s] * factor;
            }
        }
    }

    //endregion
}
