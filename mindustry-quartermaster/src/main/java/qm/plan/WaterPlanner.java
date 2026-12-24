package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;

/**
 * Plans how water gets to drills, which work a lot faster with it: pumps on the water, conduits, and liquid routers beside the
 * drills, all in the space that belts, drills and factories leave. A net of pipes grows from the shore like a tree: again and
 * again that place is connected which, together with what can be reached from there, promises most for the price of getting to it.
 * This only yields options; the schedule decides which of them are worth it, and when.
 *
 * <p>Conduits pass everything on to the tile in front of them at a rate that no net of this size gets close to, and the first water
 * arrives within seconds. So all that matters is that there are enough pumps.
 */
final class WaterPlanner{
    /** Longest row of conduits with pumps on both sides, and the number of pumps that a good place for one should offer. */
    private static final int ROW = 12, PUMPS = 4;
    /** How many drills beyond the next ones count when it is decided where a net should grow. */
    private static final int AHEAD = 6;
    /** Extensions that take longer than this many seconds to pay for themselves are not worth considering. */
    private static final double PAYBACK = 600;
    /** What faster drills are worth on a belt that is full already, relative to others: they make up for some that need not be built. */
    private static final double SUBSTITUTE = 0.3;
    private static final int MOST_STAGES = 80;
    /** Price of a part that stands already, relative to a new one. */
    private static final double LEFT = 0.1;

    private static final byte NONE = 0, CONDUIT = 1, ROUTER = 2, BRIDGE = 3, LANDING = 4, PUMP = 5;

    private final Blueprint bp;
    private final Grid g;
    private final Catalog cat;
    private final Standing ground;
    private final double[] price;

    /** What the plan has on each tile, the direction of a conduit or the tile where a bridge ends, and the net that it belongs to. */
    private byte[] kind;
    private int[] to, netOf;
    /** Tiles that nobody else needs, and those of them where a pump can stand. */
    private final boolean[] open, shore;
    /** Conduits that stand but lead nowhere. */
    private final boolean[] pruned;
    /** Drill of the blueprint on each tile, or -1. */
    private final int[] drillOn;
    private final List<Net> nets = new ArrayList<>();
    private final boolean[] wet;
    /** Net that each drill gets its water from, or -1. */
    private final int[] source;
    private final double[] need, faster;
    /** For each drill the other ones and their distances, nearest first. */
    private final int[][] near, gap;
    /** Free tiles beside drills. */
    private final int[] beside;
    /** Possible ends of rows with pumps, as tile * 4 + direction of the flow. */
    private int[] heads;
    /** Per tree: items per second that would still fit on its last belt if all drills worked without water. */
    private final double[] room;
    private final double conduit, router, bridge, pump;

    /** Everything that is connected with each other. The pumps stand beside a row of conduits, from which the water flows on in one direction. */
    private static final class Net{
        int id, head = -1, dir;
        /** What the pumps yield and what the drills use, per tick. */
        double flow, need;
        /** Drills of other nets that take water from this one as well. */
        final Set<Integer> shared = new HashSet<>();
        /** Whether it cannot grow any more. */
        boolean full;
    }

    WaterPlanner(Blueprint bp, Standing ground, double[] price){
        this.bp = bp;
        this.ground = ground;
        this.price = price;
        g = bp.g;
        cat = bp.cat;
        Layout l = bp.layout;
        int n = g.w * g.h, count = bp.drills.size();
        kind = new byte[n];
        to = new int[n];
        netOf = new int[n];
        Arrays.fill(netOf, -1);
        conduit = worth(cat.conduit);
        router = worth(cat.liquidRouter);
        bridge = cat.liquidBridge == null ? 0 : worth(cat.liquidBridge);
        pump = worth(cat.pump);

        drillOn = new int[n];
        Arrays.fill(drillOn, -1);
        wet = new boolean[count];
        source = new int[count];
        Arrays.fill(source, -1);
        need = new double[count];
        faster = new double[count];
        room = new double[bp.treeCount];
        Arrays.fill(room, bp.fast == null ? bp.basic.capacity : bp.fast.capacity);
        for(int i = 0; i < count; i++){
            Blueprint.Drill d = bp.drills.get(i);
            for(int y = d.y; y < d.y + d.size; y++) for(int x = d.x; x < d.x + d.size; x++) if(!d.ghost || drillOn[g.idx(x, y)] == -1) drillOn[g.idx(x, y)] = i;
            for(int v = 0; v < d.levels.length; v++){
                need[i] = Math.max(need[i], d.levels[v].water);
                faster[i] = Math.max(faster[i], d.rates[v] * (d.levels[v].waterBoost - 1));
            }
            if(d.line != -1 && !d.ghost) room[bp.treeOf[d.line]] -= d.rates[d.rates.length - 1];
        }
        near = new int[count][];
        gap = new int[count][];
        for(int i = 0; i < count; i++){
            List<int[]> list = new ArrayList<>();
            for(int o = 0; o < count; o++) if(o != i && need[o] > 0 && !bp.drills.get(o).ghost) list.add(new int[]{gap(bp.drills.get(i), bp.drills.get(o)), o});
            list.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
            near[i] = list.stream().mapToInt(a -> a[1]).toArray();
            gap[i] = list.stream().mapToInt(a -> a[0]).toArray();
        }

        open = new boolean[n];
        shore = new boolean[n];
        pruned = new boolean[n];
        for(int t = 0; t < n; t++){
            int x = t % g.w, y = t / g.w;
            Placement q = ground.at(x, y);
            open[t] = g.zone[t] && drillOn[t] == -1 && (l.isBuildable(x, y) || g.water[t] > 0 && !g.free[t] || q != null && isPipe(q.block));
            shore[t] = open[t] && g.water[t] > 0;
        }
        List<Integer> tiles = new ArrayList<>(), ends = new ArrayList<>();
        for(int t = 0; t < n; t++){
            if(!open[t]) continue;
            boolean drill = false;
            for(int s = 0; s < 4; s++){
                int u = step(t, s, 1), v = step(t, Dir.opposite(s), 1);
                drill |= u != -1 && drillOn[u] != -1;
                if(s < 2 && (u != -1 && shore[u] || v != -1 && shore[v])){
                    ends.add(t * 4 + s + 1);
                    ends.add(t * 4 + (s + 3 & 3));
                }
            }
            if(drill) tiles.add(t);
        }
        beside = tiles.stream().mapToInt(t -> t).toArray();
        heads = ends.stream().mapToInt(t -> t).toArray();
    }

    /** Price of a block, with a little added for the work. */
    private double worth(Catalog.Block b){
        return Prices.worth(b.cost, price) + 0.5;
    }

    static boolean possible(Catalog cat, Tech tech, double[] stock){
        return cat.pump != null && cat.pump.size == 1 && tech.affordable(cat.pump, stock) && tech.affordable(cat.conduit, stock) && tech.affordable(cat.liquidRouter, stock);
    }

    private boolean isPipe(Catalog.Block b){
        return b == cat.conduit || b == cat.liquidRouter || b == cat.liquidBridge || b == cat.pump;
    }

    /** Adds the options to the blueprint. */
    void plan(){
        inherit();
        for(int k = 0; k < MOST_STAGES && grow(); k++);
        bp.waterNets = nets.size();
        for(int t = 0; t < kind.length; t++) bp.branches[t] = kind[t] == ROUTER;
        bp.waters.sort(Comparator.comparingInt(w -> w.net));
        //what nobody needs any more could leak, so it is taken down
        List<Placement> clears = new ArrayList<>(bp.clears);
        for(Placement q : ground.all()) if(isPipe(q.block) && (kind[g.idx(q.x, q.y)] == NONE || astray(q))) clears.add(q);
        bp.clears = clears;
    }

    /**
     * Whether a bridge of an earlier plan, on a tile where something else is going to be built some time, ends at a pipe of this plan.
     * The end of a bridge never gives anything to the side from which another bridge arrives.
     */
    private boolean astray(Placement q){
        int x = q.x + q.configA, y = q.y + q.configB;
        if(q.block != cat.liquidBridge || q.configKind != Placement.LINK || !g.in(x, y)) return false;
        int t = g.idx(q.x, q.y), end = g.idx(x, y);
        return kind[end] != NONE && (kind[t] != BRIDGE || to[t] != end);
    }

    private int step(int t, int dir, int k){
        for(; k > 0 && t != -1; k--) t = g.next[t * 4 + dir];
        return t;
    }

    /** Direction from one tile to another one in the same row or column. */
    private int direction(int a, int b){
        return Dir.of(b % g.w - a % g.w, b / g.w - a / g.w);
    }

    private Placement standing(int t){
        return ground.at(t % g.w, t / g.w);
    }

    //region what stands

    /** Takes over the nets that stand and work, each as one stage. */
    private void inherit(){
        List<Integer> pumps = new ArrayList<>();
        for(Placement q : ground.all()) if(q.block == cat.pump) pumps.add(g.idx(q.x, q.y));
        Collections.sort(pumps);
        boolean[] flows = flows(pumps);
        for(int p : pumps){
            if(netOf[p] != -1) continue;
            Net net = new Net();
            net.id = nets.size();
            nets.add(net);
            //everything that is reached from this pump, whatever else feeds the same pipes, and so on
            List<Integer> reached = new ArrayList<>();
            Set<Integer> drills = new LinkedHashSet<>();
            join(p, net, reached);
            for(int k = 0; k < reached.size(); k++){
                int t = reached.get(k);
                Placement q = standing(t);
                int end = q.block == cat.liquidBridge && q.configKind == Placement.LINK ? g.idx(q.x + q.configA, q.y + q.configB) : -1;
                for(int s = 0; s < 4; s++){
                    int u = step(t, s, 1);
                    if(u == -1) continue;
                    if(end == -1 && hands(t, s)){
                        if(drillOn[u] != -1) drills.add(drillOn[u]);
                        if(netOf[u] == -1 && takes(u, s)) join(u, net, reached);
                    }
                    if(netOf[u] == -1 && flows[u] && takes(t, Dir.opposite(s)) && hands(u, Dir.opposite(s))) join(u, net, reached);
                }
                if(end != -1 && netOf[end] == -1 && standing(end) != null && standing(end).block == q.block) join(end, net, reached);
                if(q.block == cat.liquidBridge) for(int s = 0; s < 4; s++) for(int o : arriving(t, s)) if(netOf[o] == -1 && flows[o]) join(o, net, reached);
            }
            if(!drills.isEmpty()) prune(reached);
            Blueprint.Water w = new Blueprint.Water();
            w.net = net.id;
            for(int t : reached){
                Placement q = standing(t);
                kind[t] = q.block == cat.pump ? PUMP : q.block == cat.conduit ? CONDUIT : q.block == cat.liquidRouter ? ROUTER : q.configKind == Placement.LINK ? BRIDGE : LANDING;
                to[t] = kind[t] == BRIDGE ? g.idx(q.x + q.configA, q.y + q.configB) : q.rotation;
                if(kind[t] == PUMP) net.flow += g.water[t] * cat.pump.perTile;
            }
            for(int t : reached){
                if(kind[t] == CONDUIT && g.zone[t] && leaks(t)){
                    //something has been lost here; a router keeps the water in, and pipes can go on from there
                    kind[t] = ROUTER;
                    for(int s = 0; s < 4; s++) if(step(t, s, 1) != -1 && drillOn[step(t, s, 1)] != -1) drills.add(drillOn[step(t, s, 1)]);
                }
                w.parts.add(kind[t] == ROUTER ? placement(t) : standing(t));
            }
            //if there is not enough water for all of them, the drills that do not stand yet have to wait for further pumps, and so do those
            //that make less of it
            List<Integer> order = new ArrayList<>(drills);
            order.removeIf(d -> need[d] <= 0);
            order.sort(Comparator.<Integer, Boolean>comparing(d -> !stands(bp.drills.get(d))).thenComparing(d -> -price[bp.drills.get(d).item] * faster[d] / need[d]));
            for(int d : order){
                if(wet[d]){
                    share(net, d);
                }else if(net.need + need[d] <= net.flow * 1.1){
                    attach(w, net, d);
                }else{
                    w.thirsty = append(w.thirsty, d);
                }
            }
            findRow(net, reached);
            bp.waters.add(w);
        }
    }

    /** Tiles with something that stands and gets water from one of the pumps. */
    private boolean[] flows(List<Integer> pumps){
        boolean[] f = new boolean[g.w * g.h];
        ArrayDeque<Integer> open = new ArrayDeque<>(pumps);
        for(int p : pumps) f[p] = true;
        while(!open.isEmpty()){
            int t = open.poll();
            Placement q = standing(t);
            if(q.block == cat.liquidBridge && q.configKind == Placement.LINK){
                int end = g.in(q.x + q.configA, q.y + q.configB) ? g.idx(q.x + q.configA, q.y + q.configB) : -1;
                if(end == -1 || f[end] || standing(end) == null || standing(end).block != q.block) continue;
                f[end] = true;
                open.add(end);
                continue;
            }
            for(int s = 0; s < 4; s++){
                int u = step(t, s, 1);
                if(u == -1 || f[u] || !hands(t, s) || !takes(u, s)) continue;
                f[u] = true;
                open.add(u);
            }
        }
        return f;
    }

    /** Gives up conduits that lead nowhere, because they are left over from something, as long as the drills can do without them. */
    private void prune(List<Integer> reached){
        for(boolean more = true; more; ){
            more = false;
            for(int k = reached.size() - 1; k >= 0; k--){
                int t = reached.get(k);
                if(standing(t).block != cat.conduit || !g.zone[t] || !leaks(t)) continue;
                reached.remove(k);
                netOf[t] = -1;
                pruned[t] = more = true;
            }
        }
    }

    /** Whether nothing takes the water from the front of a conduit that stands. */
    private boolean leaks(int t){
        int dir = standing(t).rotation, u = step(t, dir, 1);
        return u == -1 || pruned[u] || !takes(u, dir) && (drillOn[u] == -1 || !stands(bp.drills.get(drillOn[u])));
    }

    private void join(int t, Net net, List<Integer> reached){
        netOf[t] = net.id;
        reached.add(t);
    }

    private boolean stands(Blueprint.Drill d){
        Placement q = ground.at(d.x, d.y);
        return q != null && q.block instanceof Catalog.Drill && q.block.size == d.size;
    }

    /** Whether the piece that stands on a tile takes water that moves in a direction. */
    private boolean takes(int t, int dir){
        Placement q = standing(t);
        if(q == null) return false;
        if(q.block == cat.conduit) return q.rotation != Dir.opposite(dir);
        if(q.block == cat.liquidRouter) return true;
        return q.block == cat.liquidBridge && q.configKind == Placement.LINK && Dir.opposite(dir) != Dir.of(q.configA, q.configB);
    }

    /** Whether the piece that stands on a tile gives water to its neighbour in a direction. */
    private boolean hands(int t, int dir){
        Placement q = standing(t);
        if(q == null) return false;
        if(q.block == cat.conduit) return q.rotation == dir;
        if(q.block == cat.liquidRouter || q.block == cat.pump) return true;
        if(q.block != cat.liquidBridge || q.configKind == Placement.LINK) return false;
        //the end of a bridge does not hand anything back
        return arriving(t, dir).isEmpty();
    }

    /** Tiles in a direction from which bridges that stand lead to a tile. */
    private List<Integer> arriving(int t, int dir){
        List<Integer> out = new ArrayList<>();
        for(int k = 1; k <= cat.liquidBridgeRange; k++){
            int o = step(t, dir, k);
            Placement q = o == -1 ? null : standing(o);
            if(q != null && q.block == cat.liquidBridge && q.configKind == Placement.LINK && q.x + q.configA == t % g.w && q.y + q.configB == t / g.w) out.add(o);
        }
        return out;
    }

    /** Finds the row of conduits with the most pumps beside it, so that more can be added there. */
    private void findRow(Net net, List<Integer> tiles){
        double most = 0;
        for(int t : tiles){
            if(kind[t] != CONDUIT) continue;
            double n = 0;
            for(int k = 0; k < ROW; k++){
                int s = step(t, Dir.opposite(to[t]), k);
                if(s == -1 || kind[s] != CONDUIT || netOf[s] != net.id || to[s] != to[t]) break;
                for(int side = 1; side <= 3; side += 2){
                    int q = step(s, to[t] + side & 3, 1);
                    if(q != -1 && (kind[q] == PUMP || shore[q] && kind[q] == NONE)) n += g.water[q];
                }
            }
            if(n > most){
                most = n;
                net.head = t;
                net.dir = to[t];
            }
        }
    }

    //endregion
    //region growth

    private boolean free(int t){
        return t != -1 && open[t] && kind[t] == NONE;
    }

    /** Whether a tile can be part of the row that ends on a certain tile, or is already. */
    private boolean fitsRow(Net net, int t){
        return free(t) || t != -1 && kind[t] == CONDUIT && netOf[t] == net.id && to[t] == net.dir;
    }

    /** What further pumps beside the row of a net would yield. */
    private double reserve(Net net){
        double sum = 0;
        for(int k = 0; net.head != -1 && k < ROW; k++){
            int s = step(net.head, Dir.opposite(net.dir), k);
            if(!fitsRow(net, s)) break;
            for(int side = 1; side <= 3; side += 2){
                int q = step(s, net.dir + side & 3, 1);
                if(free(q) && shore[q]) sum += g.water[q] * cat.pump.perTile;
            }
        }
        return sum;
    }

    /** What it costs to begin a net with a row that ends on a tile, without the pumps; infinite if that is not possible. */
    private double station(int head, int dir){
        double pumps = 0;
        int row = 0;
        for(int k = 0; k < ROW && pumps < PUMPS; k++){
            int s = step(head, Dir.opposite(dir), k);
            if(!free(s)) break;
            for(int side = 1; side <= 3; side += 2){
                int q = step(s, dir + side & 3, 1);
                if(!free(q) || !shore[q]) continue;
                pumps += g.water[q];
                row = k + 1;
            }
            //a row that begins without pumps would only be a detour
            if(pumps == 0) break;
        }
        return pumps == 0 ? Double.POSITIVE_INFINITY : conduit * row + Math.max(0, PUMPS - pumps) * pump * 0.5;
    }

    private double[] dist;
    /** Tile from which each tile is reached, -1 for tiles of a net, and -2 - direction for the first tile after a new row. */
    private int[] from;
    /** Where the bridge begins that ends on a tile, or -1 if there is none. */
    private int[] over;
    private final Heap queue = new Heap();

    /** Tiles that are still to be visited, the one with the lowest cost first and then the one with the lowest index. */
    private static final class Heap{
        private long[] a = new long[256];
        private int n;

        void add(double cost, int tile){
            if(n == a.length) a = Arrays.copyOf(a, n * 2);
            //numbers that are not negative have the same order as their bits
            long k = (long)Float.floatToIntBits((float)cost) << 32 | tile;
            int i = n++;
            for(int p; i > 0 && a[p = i - 1 >> 1] > k; i = p) a[i] = a[p];
            a[i] = k;
        }

        long poll(){
            long r = a[0], k = a[--n];
            int i = 0;
            for(int c = 1; c < n; c = 2 * i + 1){
                if(c + 1 < n && a[c + 1] < a[c]) c++;
                if(a[c] >= k) break;
                a[i] = a[c];
                i = c;
            }
            a[i] = k;
            return r;
        }
    }

    private void reach(int t, double d, int via, int bridge){
        if(d >= dist[t]) return;
        dist[t] = d;
        from[t] = via;
        over[t] = bridge;
        queue.add(d, t);
    }

    /** Costs of a pipe per tile. */
    private double[] pipe;
    /** Tiles where a bridge may begin that is part of a way to another tile. */
    private boolean[] begins;

    private double pipe(int t){
        return pipe[t];
    }

    /** Whether water can leave a tile in a direction: everywhere, except from the end of a bridge back to where it comes from. */
    private boolean leaves(int t, int dir){
        if(kind[t] == NONE) return over[t] == -1 || direction(t, over[t]) != dir;
        if(kind[t] != LANDING) return true;
        for(int k = 1; k <= cat.liquidBridgeRange; k++){
            int s = step(t, dir, k);
            if(s != -1 && kind[s] == BRIDGE && to[s] == t) return false;
        }
        return true;
    }

    /** Whether the way to a tile leads over another one. */
    private boolean passes(int t, int other){
        for(int s = t; s >= 0; s = from[s]) if(s == other || over[s] == other) return true;
        return false;
    }

    /** Cheapest ways to bring water to every free tile. */
    private void search(){
        int n = g.w * g.h;
        if(dist == null){
            dist = new double[n];
            from = new int[n];
            over = new int[n];
            begins = new boolean[n];
            pipe = new double[n];
            for(int t = 0; t < n; t++){
                Placement q = standing(t);
                pipe[t] = q != null && q.block == cat.conduit ? conduit * LEFT : conduit;
            }
        }
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        Arrays.fill(over, -1);
        Arrays.fill(begins, false);
        double least = Double.POSITIVE_INFINITY;
        for(int d = 0; d < need.length; d++) if(!wet[d] && need[d] > 0) least = Math.min(least, need[d]);
        for(Net net : nets) net.full |= net.flow + reserve(net) < net.need + least;
        for(int t = 0; t < n; t++){
            if(kind[t] == NONE || kind[t] == PUMP || kind[t] == BRIDGE || nets.get(netOf[t]).full) continue;
            //something new can only branch off at a router
            if(kind[t] != CONDUIT) reach(t, 0, -1, -1);
            else if(g.zone[t] && !inRow(t)) reach(t, router, -1, -1);
        }
        int left = 0;
        for(int h : heads){
            int head = h / 4, dir = h % 4, first = step(head, dir, 1);
            if(!free(head) || !free(first)) continue;
            double c = station(head, dir);
            if(c == Double.POSITIVE_INFINITY) continue;
            reach(first, c + pipe(first), -2 - dir, -1);
            heads[left++] = h;
        }
        //what is impossible now stays impossible, because there is less and less space
        heads = Arrays.copyOf(heads, left);
        while(queue.n > 0){
            long first = queue.poll();
            int t = (int)first;
            double cost = dist[t];
            if(Float.intBitsToFloat((int)(first >> 32)) > (float)cost) continue;
            for(int dir = 0; dir < 4; dir++){
                int u = step(t, dir, 1);
                if(!free(u) || !leaves(t, dir) || from[t] <= -2 && dir == Dir.opposite(-2 - from[t])) continue;
                reach(u, cost + pipe(u), t, -1);
                if(cat.liquidBridge == null) continue;
                //bridges, where something is in the way; a way only gets longer, so it cannot have passed what is farther away, except below a bridge
                int loop = dist[u] >= cost && !begins[u] ? 0 : -1;
                for(int link = 0; link < 4 && loop < 1; link++){
                    if(link == Dir.opposite(dir) || free(step(u, link, 1))) continue;
                    int v = step(u, link, 1);
                    for(int k = 2; k <= cat.liquidBridgeRange && loop < 1 && v != -1; k++){
                        v = step(v, link, 1);
                        if(!free(v) || cost + 2 * bridge >= dist[v]) continue;
                        if(loop == -1) loop = passes(t, u) ? 1 : 0;
                        if(loop == 1) continue;
                        reach(v, cost + 2 * bridge, t, u);
                        begins[u] = true;
                    }
                }
            }
        }
    }

    private boolean inRow(int t){
        Net net = nets.get(netOf[t]);
        for(int k = 0; k < ROW && net.head != -1; k++) if(step(net.head, Dir.opposite(net.dir), k) == t) return true;
        return false;
    }

    /** What faster work of a drill is worth per second. */
    private double gain(int d){
        Blueprint.Drill o = bp.drills.get(d);
        if(wet[d] || o.ghost || need[d] <= 0) return 0;
        double r = faster[d], fits = o.line == -1 ? r : Math.min(r, Math.max(0, room[bp.treeOf[o.line]]));
        return price[o.item] * (fits + SUBSTITUTE * (r - fits));
    }

    /** Number of tiles between two drills. */
    private static int gap(Blueprint.Drill a, Blueprint.Drill b){
        int x = Math.max(b.x - a.x - a.size, a.x - b.x - b.size), y = Math.max(b.y - a.y - a.size, a.y - b.y - b.size);
        return Math.max(0, x) + Math.max(0, y);
    }

    /** Drills beside a tile that would get water from there; optionally only those that do not have any yet. */
    private int beside(int t, boolean dry, int[] out){
        int n = 0;
        for(int s = 0; s < 4; s++){
            int q = step(t, s, 1), d = q == -1 ? -1 : drillOn[q];
            if(d == -1 || dry && wet[d] || need[d] <= 0 || !leaves(t, s)) continue;
            boolean known = false;
            for(int k = 0; k < n; k++) known |= out[k] == d;
            if(!known) out[n++] = d;
        }
        return n;
    }

    private final int[] found = new int[4];

    /** Adds the most promising extension; false if there is none. */
    private boolean grow(){
        search();
        double[] gain = new double[wet.length];
        for(int d = 0; d < gain.length; d++) gain[d] = gain(d);
        double best = 1 / PAYBACK, share = pump / cat.pump.perTile;
        int end = -1;
        for(int t : beside){
            if(dist[t] == Double.POSITIVE_INFINITY) continue;
            int n = beside(t, true, found);
            double value = 0, cost = dist[t];
            for(int k = 0; k < n; k++){
                value += gain[found[k]];
                cost += need[found[k]] * share;
            }
            if(value == 0) continue;
            if(kind[t] == NONE && over[t] == -1) cost += router(t) - pipe(t);
            double ratio = value / cost;
            int first = found[0];
            for(int k = 0, seen = 0; k < near[first].length && seen < AHEAD; k++){
                int o = near[first][k];
                if(gain[o] <= 0 || o == found[1] && n > 1 || o == found[2] && n > 2 || o == found[3] && n > 3) continue;
                value += gain[o];
                cost += (gap[first][k] + 1) * conduit + router + need[o] * share;
                ratio = Math.max(ratio, value / cost);
                seen++;
            }
            if(ratio <= best) continue;
            best = ratio;
            end = t;
        }
        if(end == -1) return false;
        extend(end);
        return true;
    }

    private double router(int t){
        Placement q = standing(t);
        return q != null && q.block == cat.liquidRouter ? router * LEFT : router;
    }

    /** Lays the pipes to a tile beside drills, with enough pumps for everything that gets water from them. */
    private void extend(int end){
        byte[] kinds = kind.clone();
        int[] ends = to.clone(), owners = netOf.clone();
        int root = end;
        while(from[root] >= 0) root = from[root];
        boolean fresh = from[root] <= -2;
        Net net = fresh ? new Net() : nets.get(netOf[root]);
        if(fresh){
            net.id = nets.size();
            net.dir = -2 - from[root];
            net.head = step(root, Dir.opposite(net.dir), 1);
            nets.add(net);
        }
        //against the flow; the last pipe has to be a router, because a conduit without anything in front of it leaks
        List<Integer> pipes = new ArrayList<>();
        boolean possible = !fresh || !passes(end, net.head);
        for(int t = end, out = 0; ; t = from[t]){
            if(kind[t] != NONE){
                if(kind[t] == CONDUIT) set(t, ROUTER, 0, net, pipes);
                break;
            }
            int before = t;
            if(over[t] != -1){
                set(t, LANDING, 0, net, pipes);
                set(over[t], BRIDGE, t, net, pipes);
                before = over[t];
            }else{
                set(t, t == end ? ROUTER : CONDUIT, out, net, pipes);
            }
            if(from[t] < 0) break;
            out = direction(from[t], before);
        }
        Set<Integer> served = new LinkedHashSet<>();
        double total = net.need, flow = net.flow;
        for(int k = -1; k < pipes.size(); k++){
            int t = k == -1 ? end : pipes.get(k);
            if(kind[t] == ROUTER || kind[t] == LANDING) total += serve(net, t, served);
        }
        List<Integer> pumps = new ArrayList<>();
        if(fresh) set(net.head, CONDUIT, net.dir, net, pipes);
        for(int k = 0; net.head != -1 && k < ROW && flow < total * 0.999; k++){
            int s = step(net.head, Dir.opposite(net.dir), k);
            if(!fitsRow(net, s)) break;
            for(int side = 1; side <= 3 && flow < total * 0.999; side += 2){
                int q = step(s, net.dir + side & 3, 1);
                if(!free(q) || !shore[q]) continue;
                for(int j = 1; j <= k; j++){
                    int r = step(net.head, Dir.opposite(net.dir), j);
                    if(kind[r] == NONE) set(r, CONDUIT, net.dir, net, pipes);
                }
                set(q, PUMP, 0, net, pumps);
                flow += g.water[q] * cat.pump.perTile;
                total += serve(net, q, served);
            }
        }
        if(!possible || flow < total * 0.9){
            //not enough water here
            kind = kinds;
            to = ends;
            netOf = owners;
            if(fresh){
                nets.remove(nets.size() - 1);
                open[net.head] = false;
            }else{
                net.full = true;
            }
            return;
        }
        net.flow = flow;
        Blueprint.Water w = new Blueprint.Water();
        w.net = net.id;
        for(int t : pipes) w.parts.add(placement(t));
        for(int t : pumps) w.parts.add(placement(t));
        for(int d : served){
            if(wet[d]) share(net, d);
            else attach(w, net, d);
        }
        bp.waters.add(w);
    }

    /** Notes which drills get water from a tile that did not get any from the net before. Returns what they need. */
    private double serve(Net net, int t, Set<Integer> served){
        double more = 0;
        for(int k = beside(t, false, found) - 1; k >= 0; k--){
            int d = found[k];
            if(source[d] != net.id && !net.shared.contains(d) && served.add(d)) more += need[d];
        }
        return more;
    }

    /** A drill that has water already takes some from another net as well, how much is hard to tell. */
    private void share(Net net, int d){
        if(source[d] != net.id && net.shared.add(d)) net.need += need[d];
    }

    private static int[] append(int[] a, int v){
        int[] b = Arrays.copyOf(a, a.length + 1);
        b[a.length] = v;
        return b;
    }

    private void set(int t, byte k, int target, Net net, List<Integer> list){
        kind[t] = k;
        to[t] = target;
        netOf[t] = net.id;
        list.add(t);
    }

    private void attach(Blueprint.Water w, Net net, int d){
        wet[d] = true;
        source[d] = net.id;
        net.need += need[d];
        w.drills = append(w.drills, d);
        Blueprint.Drill o = bp.drills.get(d);
        if(o.line != -1 && !o.ghost) room[bp.treeOf[o.line]] -= faster[d];
    }

    private Placement placement(int t){
        int x = t % g.w, y = t / g.w;
        return switch(kind[t]){
            case CONDUIT -> new Placement(cat.conduit, x, y, to[t]);
            case ROUTER -> new Placement(cat.liquidRouter, x, y, 0);
            case BRIDGE -> Placement.link(cat.liquidBridge, x, y, 0, to[t] % g.w - x, to[t] / g.w - y);
            case LANDING -> new Placement(cat.liquidBridge, x, y, 0);
            default -> new Placement(cat.pump, x, y, 0);
        };
    }

    //endregion
}
