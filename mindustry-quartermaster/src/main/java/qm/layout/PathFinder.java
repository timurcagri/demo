package qm.layout;

import qm.model.*;

import java.util.*;

/**
 * Cheapest belt routes from every tile to the closest sink, computed backwards from all sinks at once (Dial's variant of
 * Dijkstra's algorithm). A state is a tile together with the output direction of the belt on it, because belts do not accept
 * items from their front. Besides ordinary belts, routes may cross existing lines with junctions and jump over obstacles with
 * bridges.
 */
public final class PathFinder{
    public static final int INF = Integer.MAX_VALUE / 2;
    /** Costs in tenths of a belt tile. */
    static final int TURN = 3, JUNCTION = 25, BRIDGE = 90, NEAR_CORE_TURN = 25, AVOIDED = 60;
    private static final int BUCKETS = 1 << 12;
    /** Successor markers. */
    static final int END_CORE = -2, END_JOIN = -3, END_DEMAND = -4;
    private static final int STEP = 0;
    /** Kinds 1..15: number of junctions crossed; 16 + k: bridge over a distance of k. */
    private static final int BRIDGED = 16;

    private final Grid g;
    private final int bridgeRange;
    private final boolean junctions;
    /** Per state (tile * 4 + direction). */
    public final int[] cost;
    private final int[] succ;
    private final byte[] kind;
    /** Spare capacity at the sink that the cheapest route leads to. */
    public final float[] spare;
    /** Tile that receives the items when the route ends in another line. */
    private final int[] joinTile;
    private final int[][] bucket = new int[BUCKETS][16];
    private final int[] fill = new int[BUCKETS];
    private int pending;
    /** What a search looks up often: where new belts can go, whether lines can be crossed (1: yes, 2: no), spare capacity of nodes. */
    private final boolean[] open;
    private final byte[] crossing;
    private final double[] left;
    private final int[] chain;

    public PathFinder(Grid g, Catalog cat){
        this.g = g;
        bridgeRange = cat.bridge == null ? 0 : cat.bridgeRange;
        junctions = cat.junction != null;
        int s = g.w * g.h * 4;
        cost = new int[s];
        succ = new int[s];
        kind = new byte[s];
        spare = new float[s];
        joinTile = new int[s];
        open = new boolean[s / 4];
        crossing = new byte[s / 2];
        left = new double[s / 2];
        chain = new int[s / 2];
    }

    /** Which sinks a search may use. */
    public static final class Sinks{
        public boolean core = true;
        /** Lines may end in existing lines that have at least this much spare capacity; infinite to disable. */
        public double minSpare = 0;
        public double capacity = 1;
        /** Extra cost for taking up another tile of the core perimeter, and for joining a line. */
        public int entryCost = 30, joinCost = 5;
        /** Whether the route must not hand items to belts that it passes; for lines that carry a single item. */
        public boolean clean;
        /** Tiles of lines that may be joined whatever their capacity, or null. */
        public int[] join;
        /** Demand tile to deliver to, or -1. */
        public int demandTile = -1;
        /** Whether the demand tile holds a building (then belts end next to it) or is empty (then they end on it). */
        public boolean demandBuilding;
        /** Footprint of the demand building, and the directions in which a belt may enter it, one bit each. */
        public int demandX, demandY, demandSize = 1, demandEntry = 15;
        /** Cost per tile for the last belt before a demand building, which may touch it. */
        public int[] endCost;
    }

    /** @param tileCost cost of a belt on each tile, INF where it must not go */
    public void run(Layout l, Sinks sinks, int[] tileCost){
        Arrays.fill(cost, INF);
        for(int i = 0; i < BUCKETS; i++) fill[i] = 0;
        pending = 0;
        clean = sinks.clean;
        onTile = !sinks.demandBuilding;
        for(int t = 0; t < open.length; t++) open[t] = l.isOpen(t % g.w, t / g.w);
        Arrays.fill(crossing, (byte)0);
        Arrays.fill(left, Double.NaN);

        if(sinks.core){
            int x0 = g.coreX, y0 = g.coreY, s = g.coreSize;
            for(int k = 0; k < s; k++){
                sink(l, x0 - 1, y0 + k, 0, sinks, tileCost);
                sink(l, x0 + s, y0 + k, 2, sinks, tileCost);
                sink(l, x0 + k, y0 - 1, 1, sinks, tileCost);
                sink(l, x0 + k, y0 + s, 3, sinks, tileCost);
            }
        }
        if(sinks.minSpare < 1e9){
            for(int t = 0; t < l.n; t++){
                int node = l.occ[t] > 0 ? l.node(t) : -1;
                if(node == -1 || l.role[node] != Line.BELT || l.pure[t] != -1 || l.isFixed(t)) continue;
                double sp = spare(l, node, sinks.capacity);
                if(sp < sinks.minSpare) continue;
                int x = t % g.w, y = t / g.w;
                for(int d = 0; d < 4; d++){
                    if(d == Dir.opposite(l.dir[node])) continue;
                    int ux = x - Dir.DX[d], uy = y - Dir.DY[d];
                    if(!l.isOpen(ux, uy)) continue;
                    int u = g.idx(ux, uy);
                    push(u * 4 + d, sinks.joinCost + tileCost[u], END_JOIN, STEP, (float)sp, t);
                }
            }
        }
        if(sinks.join != null){
            for(int t : sinks.join){
                int node = l.node(t);
                if(node == -1 || l.role[node] != Line.BELT || l.isFixed(t)) continue;
                for(int d = 0; d < 4; d++){
                    if(d == Dir.opposite(l.dir[node])) continue;
                    int ux = t % g.w - Dir.DX[d], uy = t / g.w - Dir.DY[d];
                    if(l.isOpen(ux, uy)) push(g.idx(ux, uy) * 4 + d, sinks.joinCost + tileCost[g.idx(ux, uy)], END_JOIN, STEP, (float)sinks.capacity, t);
                }
            }
        }
        if(sinks.demandTile >= 0){
            if(sinks.demandBuilding){
                int s = sinks.demandSize;
                for(int k = 0; k < s; k++){
                    demand(l, sinks.demandX - 1, sinks.demandY + k, 0, sinks, tileCost);
                    demand(l, sinks.demandX + s, sinks.demandY + k, 2, sinks, tileCost);
                    demand(l, sinks.demandX + k, sinks.demandY - 1, 1, sinks, tileCost);
                    demand(l, sinks.demandX + k, sinks.demandY + s, 3, sinks, tileCost);
                }
            }else{
                int t = sinks.demandTile;
                if(l.occ[t] == Layout.FREE){
                    for(int d = 0; d < 4; d++){
                        //the belt must not hand the items on to something else
                        int fx = t % g.w + Dir.DX[d], fy = t / g.w + Dir.DY[d];
                        if(l.isBelt(fx, fy) || g.in(fx, fy) && (g.isCore(fx, fy) || g.accepts[g.idx(fx, fy)])) continue;
                        push(t * 4 + d, g.in(fx, fy) && l.occ[g.idx(fx, fy)] == Layout.RESERVED ? AVOIDED : 0, END_DEMAND, STEP, (float)sinks.capacity, -1);
                    }
                }
            }
        }

        for(int c = 0; pending > 0; c++){
            int b = c & (BUCKETS - 1);
            for(int i = 0; i < fill[b]; i++){
                int state = bucket[b][i];
                pending--;
                if(cost[state] != c) continue;
                expand(l, state, c, tileCost);
            }
            fill[b] = 0;
        }
    }

    private void sink(Layout l, int x, int y, int d, Sinks sinks, int[] tileCost){
        if(!l.isOpen(x, y)) return;
        int t = g.idx(x, y);
        push(t * 4 + d, sinks.entryCost + tileCost[t], END_CORE, STEP, (float)sinks.capacity, -1);
    }

    private void demand(Layout l, int x, int y, int d, Sinks sinks, int[] tileCost){
        if(!l.isOpen(x, y) || (sinks.demandEntry >> d & 1) == 0) return;
        int t = g.idx(x, y);
        push(t * 4 + d, sinks.endCost == null ? tileCost[t] : sinks.endCost[t], END_DEMAND, STEP, (float)sinks.capacity, -1);
    }

    private void expand(Layout l, int state, int c, int[] tileCost){
        int v = state >> 2, dv = state & 3, join = joinTile[state];
        float sp = spare[state];
        boolean nearCore = succ[state] == END_CORE, tile = succ[state] == END_DEMAND && onTile;
        for(int d = 0; d < 4; d++){
            if(d == Dir.opposite(dv)) continue;
            int back = Dir.opposite(d), u = g.next[v * 4 + back], sum = c + (d == dv ? 0 : nearCore ? NEAR_CORE_TURN : TURN);
            if(u == -1) continue;
            if(open[u]){
                push(u * 4 + d, sum + tileCost[u], state, STEP, sp, join);
                continue;
            }
            if(junctions && l.occ[u] > 0){
                int j = u, crossed = 0;
                while(j != -1 && crossed < 4 && l.occ[j] > 0 && crossable(l, j, d)){
                    crossed++;
                    j = g.next[j * 4 + back];
                }
                if(crossed > 0 && j != -1 && open[j]) push(j * 4 + d, sum + tileCost[j] + crossed * JUNCTION, state, crossed, sp, join);
            }
            if(tile) continue;
            int b = g.next[u * 4 + back];
            for(int k = 2; k <= bridgeRange && b != -1; k++, b = g.next[b * 4 + back]){
                if(!open[b]) continue;
                //the end of a bridge hands items to everything around it
                if(sum + tileCost[b] + BRIDGE < cost[b * 4 + d] && quiet(l, v % g.w, v / g.w, dv, back)) push(b * 4 + d, sum + tileCost[b] + BRIDGE, state, BRIDGED + k, sp, join);
                break;
            }
        }
    }

    private boolean crossable(Layout l, int tile, int d){
        int k = tile * 2 + (d & 1);
        if(crossing[k] == 0) crossing[k] = (byte)(l.crossable(tile, d) ? 1 : 2);
        return crossing[k] == 1;
    }

    /** Smallest spare capacity between a node and its sink, like {@link Layout#spare}, but remembered for the time of a search. */
    private double spare(Layout l, int node, double capacity){
        int depth = 0, q = node;
        for(; q >= 0 && Double.isNaN(left[q]); q = l.next[q]) chain[depth++] = q;
        double s = q >= 0 ? left[q] : capacity;
        while(depth > 0){
            q = chain[--depth];
            s = Math.min(s, Math.min(capacity, l.lines.get(l.lineOf[q] - 1).limit) - l.flow[q]);
            left[q] = s;
        }
        return s;
    }

    private boolean clean, onTile;

    /**
     * Whether a bridge can end on the tile without handing items to other belts or to a building of the player.
     *
     * @param ahead direction in which the route goes on
     * @param back direction that the bridge comes from
     */
    private boolean quiet(Layout l, int x, int y, int ahead, int back){
        if(l.mustBeQuiet(x, y)) return false;
        for(int s = 0; s < 4; s++){
            int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
            if(g.in(nx, ny) && (clean ? l.isBelt(nx, ny) : l.isPure(nx, ny) || s != ahead && s != back && l.takes(nx, ny, s))) return false;
        }
        return true;
    }

    private void push(int state, int c, int next, int how, float sp, int join){
        if(c >= cost[state] || c >= INF) return;
        cost[state] = c;
        succ[state] = next;
        kind[state] = (byte)how;
        spare[state] = sp;
        joinTile[state] = join;
        int b = c & (BUCKETS - 1);
        if(fill[b] == bucket[b].length) bucket[b] = Arrays.copyOf(bucket[b], fill[b] * 2);
        bucket[b][fill[b]++] = state;
        pending++;
    }

    /** Node of the line that the cheapest route from a state ends in, or -1 when it ends in the core. */
    int joinNode(Layout l, int tile, int d){
        int t = joinTile[tile * 4 + d];
        return t < 0 ? -1 : l.node(t);
    }

    /** Output direction with the cheapest route from a tile, not leading back in direction {@code notTo}; -1 if there is none. */
    public int bestDir(int tile, int notTo){
        int best = -1;
        for(int d = 0; d < 4; d++){
            if(d == notTo || cost[tile * 4 + d] >= INF) continue;
            if(best == -1 || cost[tile * 4 + d] < cost[tile * 4 + best]) best = d;
        }
        return best;
    }

    /** Growable description of a route. */
    public static final class Route{
        public int[] tiles = new int[64];
        public byte[] dirs = new byte[64], roles = new byte[64];
        public int size, join;

        public void add(int tile, int dir, byte role){
            if(size == tiles.length){
                tiles = Arrays.copyOf(tiles, size * 2);
                dirs = Arrays.copyOf(dirs, size * 2);
                roles = Arrays.copyOf(roles, size * 2);
            }
            tiles[size] = tile;
            dirs[size] = (byte)dir;
            roles[size++] = role;
        }

        public Line line(){
            return new Line(Arrays.copyOf(tiles, size), Arrays.copyOf(dirs, size), Arrays.copyOf(roles, size), join);
        }
    }

    /** Appends the cheapest route from a state to its sink. */
    public void trace(int tile, int d, Route out){
        int state = tile * 4 + d;
        boolean landed = false;
        while(true){
            int k = kind[state], next = succ[state], t = state >> 2, dir = state & 3;
            boolean end = next < 0;
            boolean bridge = !end && k >= BRIDGED;
            out.add(t, dir, bridge ? Line.BRIDGE_IN : landed ? Line.BRIDGE_OUT : Line.BELT);
            landed = bridge;
            if(end){
                out.join = next == END_CORE ? Line.CORE : next == END_DEMAND ? Line.DEMAND : joinTile[state];
                return;
            }
            if(!bridge){
                int x = t % g.w, y = t / g.w;
                for(int j = 1; j <= k; j++) out.add(g.idx(x + j * Dir.DX[dir], y + j * Dir.DY[dir]), dir, Line.BELT);
            }
            state = next;
        }
    }
}
