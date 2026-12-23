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
        /** Tile between core and belt that is kept for an unloader, or -1. */
        int door = -1;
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
    private static final int ROUTER = 20, UNLOADER = 60, IN_THE_WAY = 60, DRILL = 40, STANDING_DRILL = 150;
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
    private final boolean unloaders;
    /** Building of the agent on each tile, or null. */
    private final Placement[] cover;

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
        for(Placement q : p.standing.all()){
            for(int y = q.y; y < q.y + q.block.size; y++) for(int x = q.x; x < q.x + q.block.size; x++) if(g.in(x, y)) cover[g.idx(x, y)] = q;
        }
        unloaders = cat.unloader != null && tech.affordable(cat.unloader, p.stock);
    }

    public List<Demand> demands(){
        return p.demands;
    }

    /** Whether a belt that stands or was planned still leads to the demand that it was made for. */
    static boolean valid(Problem p, Line l){
        for(Demand d : p.demands){
            if(d.id != l.demand || d.item != l.only) continue;
            if(l.join != Line.DEMAND) return true;
            int t = l.tiles[l.length() - 1], x = t % p.grid.w, y = t / p.grid.w;
            if(d.size == 0) return x == d.x && y == d.y;
            int way = l.dirs[l.length() - 1];
            x += Dir.DX[way];
            y += Dir.DY[way];
            return (d.entry >> way & 1) != 0 && x >= d.bx && y >= d.by && x < d.bx + d.size && y < d.by + d.size;
        }
        return false;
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
        if(!tech.usable[d.item] && p.stock[d.item] < 1){
            problems[demand] = "nothing in the zone yields " + cat.items[d.item].name;
            return;
        }
        PathFinder.Sinks sinks = new PathFinder.Sinks();
        sinks.core = false;
        sinks.clean = true;
        sinks.minSpare = Double.POSITIVE_INFINITY;
        sinks.capacity = cat.belts.get(0).capacity;
        sinks.demandTile = g.in(d.x, d.y) ? g.idx(d.x, d.y) : 0;
        sinks.demandBuilding = d.size > 0;
        sinks.demandX = d.bx;
        sinks.demandY = d.by;
        sinks.demandSize = d.size;
        sinks.demandEntry = d.entry;
        if(d.size == 0 && !l.isFree(d.x, d.y)){
            problems[demand] = g.usable(d.x, d.y) ? "the tile is not free" : "the tile is outside of the zone";
            return;
        }
        pf.run(l, sinks, costs(l, d.item));

        int best = PathFinder.INF, tile = -1, dir = -1, door = -1, parent = -1, branch = -1;
        //from the belt of another demand
        for(int k = 0; k < outlets.size() && cat.router != null; k++){
            if(outlets.get(k).item != d.item) continue;
            Line line = l.lines.get(outlets.get(k).line);
            for(int i = 1; i < line.length(); i++){
                if(line.roles[i] != Line.BELT || line.roles[i - 1] == Line.BRIDGE_IN || l.isCrossing(line.tiles[i]) || taken(k, i)) continue;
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
        int cs = g.coreSize;
        for(int k = 0; k < 4 * cs; k++){
            int[] u = BlueprintBuilder.sideTile(g, k / cs, k % cs, 1);
            if(!l.isFree(u[0], u[1])) continue;
            int at = g.idx(u[0], u[1]);
            int[] s = start(l, at, PathFinder.INF);
            if(s == null) continue;
            //a larger core would swallow the unloader
            int c = s[0] + UNLOADER + (l.isBuildable(u[0], u[1]) ? 0 : IN_THE_WAY);
            if(c >= best) continue;
            best = c;
            tile = s[1];
            dir = s[2];
            door = at;
            parent = branch = -1;
        }
        if(tile == -1){
            problems[demand] = "no way for a belt";
            return;
        }
        PathFinder.Route route = new PathFinder.Route();
        pf.trace(tile, dir, route);
        Line line = route.line();
        line.only = d.item;
        line.demand = d.id;
        if(!l.fits(line)){
            problems[demand] = "no way for a belt";
            return;
        }
        List<Placement> removes = new ArrayList<>();
        isolate(l, line, removes);
        Outlet o = outlet(l, demand, l.addLine(line) - 1);
        o.removes = removes;
        for(int i = 0; i < line.length(); i++) if(line.roles[i] == Line.BRIDGE_OUT) clear(l, line.tiles[i]);
        if(d.size == 0) l.reserve(d.x + Dir.DX[line.dirs[line.length() - 1]], d.y + Dir.DY[line.dirs[line.length() - 1]], 1);
        o.door = door;
        if(parent != -1){
            branch(l, o, parent, branch);
            clear(l, l.lines.get(outlets.get(parent).line).tiles[branch]);
        }else{
            l.reserve(door % g.w, door / g.w, 1);
            clear(l, door);
        }
    }

    /** Cost of a dedicated belt per tile, given everything nearby that might put other items on it. */
    private int[] costs(Layout l, int item){
        int[] c = tileCost.clone();
        for(int t = 0; t < c.length; t++){
            if(c[t] >= PathFinder.INF) continue;
            int x = t % g.w, y = t / g.w;
            if(l.drillOn(x, y) != -1) c[t] += DRILL;
            for(int s = 0; s < 4 && c[t] < PathFinder.INF; s++){
                int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
                if(!g.in(nx, ny)) continue;
                Placement q = cover[g.idx(nx, ny)];
                if(g.emits[g.idx(nx, ny)] || q != null && spills(q, item)) c[t] = PathFinder.INF;
                else if(l.isBridgeEnd(nx, ny) && !l.isPure(nx, ny)) c[t] = PathFinder.INF;
                else if(foreign(l, nx, ny, item)) c[t] += q != null && q.block instanceof Catalog.Drill ? STANDING_DRILL : DRILL;
            }
        }
        return c;
    }

    /** Whether a building of the agent hands other items to its neighbours. Drills are left out, because they can be removed. */
    private boolean spills(Placement q, int item){
        if(q.block instanceof Catalog.Crafter) return true;
        if(q.block == cat.unloader || q.block == cat.sorter) return q.configKind != Placement.ITEM || q.configA != item;
        return q.block == cat.router || q.block == cat.underflow || q.block == cat.overflow || q.block == cat.invertedSorter || q.block == cat.bridge;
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
        if(door == -1){
            if(!unloaders) return;
            door = o.door;
            //belts from earlier plans: any free tile between them and the core
            for(int i = 0; i < line.length() && i < line.open && door == -1; i++){
                for(int s = 0; s < 4 && door == -1; s++){
                    int x = line.tiles[i] % g.w + Dir.DX[s], y = line.tiles[i] / g.w + Dir.DY[s];
                    if(s == line.dirs[i] || !l.isFree(x, y) || g.coreDistance(x, y) != 1 || !touchesCore(x, y)) continue;
                    boolean lonely = true;
                    for(int q = 0; q < 4; q++){
                        int nx = x + Dir.DX[q], ny = y + Dir.DY[q];
                        if(l.isBelt(nx, ny) && g.idx(nx, ny) != line.tiles[i]) lonely = false;
                    }
                    if(!lonely) continue;
                    door = g.idx(x, y);
                    pos = i;
                    l.reserve(x, y, 1);
                }
            }
            if(door == -1) return;
        }
        Link link = new Link();
        link.net = o.net;
        link.core = true;
        link.line = o.line;
        link.pos = pos;
        link.parts.add(Placement.item(cat.unloader, door % g.w, door / g.w, o.item));
        link.removes.addAll(o.removes);
        links.add(link);
    }

    private boolean touchesCore(int x, int y){
        for(int s = 0; s < 4; s++) if(g.isCore(x + Dir.DX[s], y + Dir.DY[s])) return true;
        return false;
    }

    /** Looks for the best place to divert the item from a belt that leads to the core. */
    private void tap(Layout l, Outlet o){
        if(cat.underflow == null || cat.sorter == null || !tech.affordable(cat.underflow, p.stock) || !tech.affordable(cat.sorter, p.stock)) return;
        if(standingTap(l, o)) return;
        Line main = l.lines.get(o.line);
        double need = main.limit;
        double[][] flow = flows(l, o.item);
        double most = 0;
        for(double[] f : flow) for(double v : f) most = Math.max(most, v);
        if(most <= 1e-9) return;

        //everything upstream of the first branch can take a connection
        List<Integer> join = new ArrayList<>();
        for(int i = 0; i < main.length() && i < main.open; i++) if(main.roles[i] == Line.BELT && !l.isCrossing(main.tiles[i])) join.add(main.tiles[i]);
        //drills that are only planned may give way, for a price
        Layout bare = l.duplicate(s -> stands(l, s));
        int[] cost = costs(l, o.item);
        PathFinder.Sinks sinks = new PathFinder.Sinks();
        sinks.core = false;
        sinks.clean = true;
        sinks.minSpare = Double.POSITIVE_INFINITY;
        sinks.capacity = cat.belts.get(0).capacity;
        sinks.join = join.stream().mapToInt(i -> i).toArray();
        pf.run(bare, sinks, cost);

        List<Spot> spots = new ArrayList<>();
        for(int i = 0; i < l.lines.size(); i++){
            Line ln = l.lines.get(i);
            if(ln.only != -1) continue;
            for(int k = 1; k < ln.length() - 1; k++){
                if(flow[i][k] <= 1e-9 || !straight(l, i, k)) continue;
                int d = ln.dirs[k], tx = ln.tiles[k] % g.w, ty = ln.tiles[k] / g.w;
                for(int side = 1; side <= 3; side += 2){
                    int sd = (d + side) & 3, sx = tx + Dir.DX[sd], sy = ty + Dir.DY[sd], vx = sx + Dir.DX[sd], vy = sy + Dir.DY[sd];
                    if(!bare.isFree(sx, sy) || !g.in(vx, vy)) continue;
                    int beside = cost[g.idx(sx, sy)];
                    if(beside >= PathFinder.INF) continue;
                    if(l.isBelt(tx - Dir.DX[sd], ty - Dir.DY[sd]) || l.isBelt(sx + Dir.DX[d], sy + Dir.DY[d]) || l.isBelt(sx - Dir.DX[d], sy - Dir.DY[d])) continue;
                    int v = g.idx(vx, vy), c = 0, dir = -1;
                    if(join.contains(v)){
                        if(main.dirs[l.posOf(o.line, v)] == Dir.opposite(sd)) continue;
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
        double best = 0;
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
            }
            spot = s;
            connector = c;
            best = value;
        }
        if(spot == null) return;

        Line trunk = l.lines.get(spot.line());
        int sd = spot.side(), tx = trunk.tiles[spot.pos()] % g.w, ty = trunk.tiles[spot.pos()] / g.w, sx = tx + Dir.DX[sd], sy = ty + Dir.DY[sd];
        Link link = new Link();
        link.net = o.net;
        link.removes.addAll(o.removes);
        isolate(l, sx, sy, o.item, link.removes);
        link.trunk = spot.line();
        link.trunkPos = spot.pos();
        l.reserve(sx, sy, 1);
        if(connector == null){
            link.line = o.line;
            link.pos = l.posOf(o.line, g.idx(sx + Dir.DX[sd], sy + Dir.DY[sd]));
        }else{
            connector.only = o.item;
            connector.demand = p.demands.get(o.demand).id;
            connector.limit = need;
            connector.open = 0;
            isolate(l, connector, link.removes);
            if(!l.fits(connector)) return;
            link.line = l.addLine(connector) - 1;
            for(int i = 0; i < connector.length(); i++) if(connector.roles[i] == Line.BRIDGE_OUT) clear(l, connector.tiles[i]);
        }
        parts(link, sx, sy, o.item, tx, ty);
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
        link.parts.add(Placement.item(cat.sorter, sx, sy, item));
        link.parts.add(new Placement(cat.underflow, tx, ty, 0));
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
            if(s != null && s.block == cat.underflow) return false;
            for(Link o : links) if(o.trunk == line && Math.abs(o.trunkPos - q) <= 1) return false;
        }
        for(int i = 0; i < l.lines.size(); i++) if(l.lines.get(i).join == ln.tiles[k]) return false;
        return true;
    }

    /** Items per second of one kind over every tile of the lines that lead to the core, including what factories beside them can make. */
    private double[][] flows(Layout l, int item){
        double[][] f = new double[l.lines.size()][];
        for(int i = 0; i < f.length; i++) f[i] = new double[l.lines.get(i).length()];
        add(l, item, 1, f);
        for(Catalog.Crafter c : cat.crafters){
            if(c.out[item] <= 0 || !tech.affordable(c, p.stock) || !BlueprintBuilder.fitsBeside(cat, c)) continue;
            double[][] least = null;
            for(int j = 0; j < c.in.length; j++){
                if(c.in[j] <= 0) continue;
                double[][] h = new double[f.length][];
                for(int i = 0; i < f.length; i++) h[i] = new double[f[i].length];
                add(l, j, c.out[item] / c.in[j], h);
                if(least == null) least = h;
                else for(int i = 0; i < f.length; i++) for(int k = 0; k < f[i].length; k++) least[i][k] = Math.min(least[i][k], h[i][k]);
            }
            if(least == null) continue;
            //factories stand near the core, so their products are only on the last part of the way
            for(int i = 0; i < f.length; i++){
                if(l.parentOf(i) != -1) continue;
                for(int k = f[i].length * 2 / 3; k < f[i].length; k++) f[i][k] += least[i][k] * 0.7;
            }
        }
        return f;
    }

    private void add(Layout l, int item, double factor, double[][] f){
        for(int i = 0; i < l.drills.size(); i++){
            int s = l.drills.get(i)[0];
            int[] at = l.feeds(i);
            if(l.sites.item[s] != item || at == null) continue;
            for(int line = at[0], pos = at[1]; line != -1; pos = l.parentPosOf(line), line = l.parentOf(line)){
                for(int k = pos; k < f[line].length; k++) f[line][k] += l.sites.rate[s] * factor;
            }
        }
    }

    //endregion
}
