package qm.layout;

import qm.model.*;

import java.util.*;

/**
 * State of the ground plan while it is being optimized: which tile is used by what, how items flow, and what the result is worth.
 *
 * <p>A tile can carry two lines at once when they cross at a right angle (a junction), so belts are stored as nodes: node
 * {@code tile} is the first line on the tile, node {@code tile + n} the crossing one.
 */
public final class Layout{
    public static final int FREE = 0, BLOCKED = -1, RESERVED = -2, DRILL = -3, OUTSIDE = -4;
    /** Sink markers for {@link #next}. */
    static final int NONE = -1, TO_CORE = -2, TO_DEMAND = -3;

    public final Grid g;
    public final Sites sites;
    /** Number of tiles. */
    public final int n;
    /** FREE, BLOCKED, RESERVED, DRILL, OUTSIDE or the (positive) id of the first line on the tile. */
    public final int[] occ;
    /** Drill (site id) on each tile, or -1. */
    final int[] drillAt;
    /** Per node. */
    final int[] lineOf, next;
    final byte[] dir, role;
    final double[] flow;
    public final List<Line> lines = new ArrayList<>();
    /** Per placed drill: site and node that it feeds; direct drills touching the core have node TO_CORE. */
    public final List<int[]> drills = new ArrayList<>();
    /** Items per second that reach a sink, per item, at the reference drill level. */
    public final double[] out;
    /** Per line: index of the line at the end of its chain, and for those lines what they deliver per item. */
    final IntList root = new IntList();
    final List<double[]> delivered = new ArrayList<>();
    int belts;
    /** Tiles that must not touch emitters of other items: -1 everything allowed, otherwise the item. */
    final int[] pure;
    /** Tiles where only belts may be placed, because a larger core is going to cover them. */
    private final boolean[] beltsOnly;
    /** Tiles where nothing may stand that hands items to its neighbours, because one of them belongs to the player. */
    private final boolean[] quiet;
    /** Tiles of buildings that stand, at least partly, outside of the zone: they stay in use, but nothing changes there. */
    private final boolean[] outside;
    /** Tiles with a junction that cannot be replaced because it is outside of the zone: it lets a belt through, but takes nothing for it. */
    private final boolean[] fixed;
    /** Tiles beside the end of a bridge or something else that hands items to every belt around it. */
    private final boolean[] beside;
    private final List<int[]> given;

    public Layout(Grid g, Sites sites){
        this.g = g;
        this.sites = sites;
        n = g.w * g.h;
        occ = new int[n];
        drillAt = new int[n];
        Arrays.fill(drillAt, -1);
        lineOf = new int[2 * n];
        next = new int[2 * n];
        dir = new byte[2 * n];
        role = new byte[2 * n];
        flow = new double[2 * n];
        out = new double[sites.cat.itemCount()];
        pure = new int[n];
        Arrays.fill(pure, -1);
        beltsOnly = new boolean[n];
        quiet = new boolean[n];
        outside = new boolean[n];
        fixed = new boolean[n];
        beside = new boolean[n];
        given = new ArrayList<>();
        for(int y = 0; y < g.h; y++){
            for(int x = 0; x < g.w; x++){
                if(!g.usable(x, y) || g.isCore(x, y)) occ[g.idx(x, y)] = BLOCKED;
                quiet[g.idx(x, y)] = g.besideAcceptor(x, y);
            }
        }
    }

    /** Empty copy that keeps only the static occupancy of {@code base}. */
    public Layout(Layout base){
        g = base.g;
        sites = base.sites;
        n = base.n;
        occ = base.occ.clone();
        outside = base.outside;
        for(int i = 0; i < n; i++) if(occ[i] > 0 || occ[i] == DRILL) occ[i] = outside[i] ? OUTSIDE : FREE;
        drillAt = new int[n];
        Arrays.fill(drillAt, -1);
        lineOf = new int[2 * n];
        next = new int[2 * n];
        dir = new byte[2 * n];
        role = new byte[2 * n];
        flow = new double[2 * n];
        out = new double[base.out.length];
        pure = new int[n];
        Arrays.fill(pure, -1);
        beltsOnly = base.beltsOnly;
        quiet = base.quiet;
        fixed = base.fixed;
        beside = new boolean[n];
        given = base.given;
        for(int[] q : given) hands(q[0], q[1], q[2]);
    }

    /** Keeps drills and factories away from an area. */
    public void beltsOnly(int x, int y, int size){
        for(int dy = 0; dy < size; dy++) for(int dx = 0; dx < size; dx++) if(g.in(x + dx, y + dy)) beltsOnly[g.idx(x + dx, y + dy)] = true;
    }

    /** Allows belts that stand there already, and nothing else, in an area that is not entirely within the zone. */
    public void keepOnly(int x, int y, int size){
        for(int dy = 0; dy < size; dy++){
            for(int dx = 0; dx < size; dx++){
                if(!g.in(x + dx, y + dy) || g.isCore(x + dx, y + dy)) continue;
                int t = g.idx(x + dx, y + dy);
                outside[t] = true;
                if(occ[t] == FREE || occ[t] == BLOCKED) occ[t] = OUTSIDE;
            }
        }
    }

    /** Tells that a junction stands on a tile and that it is going to stay, whether two belts cross there or not. */
    public void fix(int x, int y){
        fixed[g.idx(x, y)] = true;
    }

    public boolean isFixed(int tile){
        return fixed[tile];
    }

    /** Whether something other than a belt can be placed on the tile. */
    public boolean isBuildable(int x, int y){
        return isFree(x, y) && !beltsOnly[g.idx(x, y)] && !quiet[g.idx(x, y)];
    }

    /**
     * Whether an existing belt on the tile must not be replaced by something that hands items to its sides: because they would go to a
     * building of the player, or because the tile is not in the zone.
     */
    public boolean mustBeQuiet(int x, int y){
        return g.in(x, y) && (quiet[g.idx(x, y)] || outside[g.idx(x, y)]);
    }

    /** Full copy, including lines and drills. */
    public Layout duplicate(){
        return duplicate(s -> true);
    }

    /** Copy with all lines and with those drills whose sites pass a test. */
    public Layout duplicate(java.util.function.IntPredicate sites){
        Layout r = new Layout(this);
        for(Line line : lines) r.addLine(line);
        for(int[] d : drills) if(sites.test(d[0])) r.addStanding(d[0], d[1] < 0 ? -1 : d[1] % n);
        return r;
    }

    /**
     * Tells that something stands on a tile that hands items to every belt beside it, so that no new ones are led past it.
     *
     * @param only item that it is made for, or -1; nobody else may give it anything then
     */
    private void hands(int x, int y, int only){
        for(int s = 0; s < 4; s++) if(g.in(x + Dir.DX[s], y + Dir.DY[s])) beside[g.idx(x + Dir.DX[s], y + Dir.DY[s])] = true;
        if(only != -1) pure[g.idx(x, y)] = only;
    }

    /** Remembers for all copies that something {@link #hands} out items. */
    public void addHands(int x, int y, int only){
        given.add(new int[]{x, y, only});
        hands(x, y, only);
    }

    public void reserve(int x, int y, int size){
        for(int dy = 0; dy < size; dy++){
            for(int dx = 0; dx < size; dx++) if(g.in(x + dx, y + dy) && occ[g.idx(x + dx, y + dy)] == FREE) occ[g.idx(x + dx, y + dy)] = RESERVED;
        }
    }

    /** Gives a tile free that has been reserved. */
    public void release(int x, int y){
        if(g.in(x, y) && occ[g.idx(x, y)] == RESERVED) occ[g.idx(x, y)] = FREE;
    }

    public boolean isFree(int x, int y){
        return g.in(x, y) && occ[g.idx(x, y)] == FREE;
    }

    /** Whether a new belt can go on the tile without taking items from the end of somebody else's bridge. */
    public boolean isOpen(int x, int y){
        return isFree(x, y) && !beside[g.idx(x, y)];
    }

    /** Whether a belt of the plan on the tile would take items from a neighbour in the opposite direction of {@code from}. */
    boolean takes(int x, int y, int from){
        if(!isBelt(x, y)) return false;
        int node = node(g.idx(x, y));
        return node == -1 || dir[node] != Dir.opposite(from) && role[node] != Line.BRIDGE_OUT;
    }

    /** The only node on a tile, or -1 when there is none or two of them. */
    int node(int tile){
        boolean a = lineOf[tile] > 0, b = lineOf[tile + n] > 0;
        return a == b ? -1 : a ? tile : tile + n;
    }

    boolean isJunction(int tile){
        return lineOf[tile] > 0 && lineOf[tile + n] > 0;
    }

    int nodeOf(int tile, int line){
        return lineOf[tile] == line ? tile : lineOf[tile + n] == line ? tile + n : -1;
    }

    /** Whether a new line may cross the tile in direction d by turning it into a junction. */
    boolean crossable(int tile, int d){
        int a = node(tile);
        if(a == -1 || sites.cat.junction == null || role[a] != Line.BELT || (dir[a] & 1) == (d & 1) || next[a] == TO_DEMAND || outside[tile]) return false;
        //the existing line must run straight through
        int x = tile % g.w, y = tile / g.w, bx = x - Dir.DX[dir[a]], by = y - Dir.DY[dir[a]];
        if(!g.in(bx, by)) return false;
        int back = nodeOf(g.idx(bx, by), lineOf[a]);
        if(back == -1 || next[back] != a) return false;
        //nothing may enter from the sides
        for(int s = 1; s <= 3; s += 2){
            int sd = (dir[a] + s) & 3, sx = x + Dir.DX[sd], sy = y + Dir.DY[sd];
            if(!g.in(sx, sy)) return false;
            int st = g.idx(sx, sy);
            for(int k = 0; k < 2; k++) if(lineOf[st + k * n] > 0 && next[st + k * n] == a) return false;
        }
        return true;
    }

    /** Adds a line without its drills. The tiles must be free or crossable. */
    public int addLine(Line l){
        lines.add(l);
        int id = lines.size();
        int prev = -1;
        for(int k = 0; k < l.tiles.length; k++){
            int t = l.tiles[k];
            int node = lineOf[t] > 0 ? t + n : t;
            if(occ[t] <= FREE) occ[t] = id;
            lineOf[node] = id;
            dir[node] = l.dirs[k];
            role[node] = l.roles[k];
            flow[node] = 0;
            if(prev != -1) next[prev] = node;
            prev = node;
            if(l.only != -1) pure[t] = l.only;
            if(l.roles[k] == Line.BRIDGE_OUT){
                for(int s = 0; s < 4; s++){
                    int x = t % g.w + Dir.DX[s], y = t / g.w + Dir.DY[s];
                    if((k == 0 || s != Dir.opposite(l.dirs[k - 1])) && g.in(x, y)) beside[g.idx(x, y)] = true;
                }
            }
            belts++;
        }
        if(l.join == Line.CORE) next[prev] = TO_CORE;
        else if(l.join == Line.DEMAND) next[prev] = TO_DEMAND;
        else next[prev] = node(l.join);
        boolean end = next[prev] < 0;
        root.add(end ? id - 1 : root.get(lineOf[next[prev]] - 1));
        delivered.add(end ? new double[out.length] : null);
        return id;
    }

    /** Minimal growable list of ints. */
    static final class IntList{
        private int[] a = new int[16];
        private int size;

        void add(int v){
            if(size == a.length) a = Arrays.copyOf(a, size * 2);
            a[size++] = v;
        }

        int get(int i){
            return a[i];
        }
    }

    /** Index of the line through which the items of a node leave the belts, or -1 if the node is a sink. */
    int rootOf(int node){
        return node < 0 ? -1 : root.get(lineOf[node] - 1);
    }

    /** Whether a line can be placed as it is. One that leads to a belt that is made for a single item has to be made for it as well. */
    public boolean fits(Line l){
        for(int k = 0; k < l.tiles.length; k++){
            int t = l.tiles[k];
            if(occ[t] == FREE || occ[t] == OUTSIDE) continue;
            if(l.roles[k] != Line.BELT || !crossable(t, l.dirs[k])) return false;
        }
        return l.join < 0 || node(l.join) != -1 && role[node(l.join)] == Line.BELT && (pure[l.join] == -1 || pure[l.join] == l.only);
    }

    /** Whether a line that fits in keeps its items to itself: no end of a bridge hands any to belts that it does not lead to. */
    boolean separate(Line l){
        for(int k = 0; k < l.tiles.length; k++){
            int t = l.tiles[k], x = t % g.w, y = t / g.w;
            if(occ[t] <= FREE && beside[t]) return false;
            if(l.roles[k] != Line.BRIDGE_OUT) continue;
            if(mustBeQuiet(x, y)) return false;
            for(int s = 0; s < 4; s++){
                int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
                boolean way = s == l.dirs[k] || k > 0 && s == Dir.opposite(l.dirs[k - 1]);
                if(isPure(nx, ny) || !way && takes(nx, ny, s)) return false;
            }
        }
        return true;
    }

    /** Smallest spare capacity between a node and its sink. */
    double spare(int node, double capacity){
        double s = capacity;
        for(int guard = 0; node >= 0 && guard < 2 * n; node = next[node], guard++) s = Math.min(s, Math.min(capacity, lines.get(lineOf[node] - 1).limit) - flow[node]);
        return s;
    }

    boolean siteFree(int s){
        int sx = sites.x[s], sy = sites.y[s], sz = sites.size[s];
        for(int dy = 0; dy < sz; dy++){
            for(int dx = 0; dx < sz; dx++){
                int t = g.idx(sx + dx, sy + dy);
                if(occ[t] != FREE || beltsOnly[t] || quiet[t]) return false;
            }
        }
        return true;
    }

    /**
     * Puts a drill that already stands on the plan; false if it is not connected to anything.
     *
     * @param tile the belt that it has been serving so far, or -1
     */
    public boolean addStanding(int s, int tile){
        for(int dy = 0; dy < sites.size[s]; dy++){
            for(int dx = 0; dx < sites.size[s]; dx++) if(occ[g.idx(sites.x[s] + dx, sites.y[s] + dy)] != FREE) return false;
        }
        int node = attach(s, 1e9, tile, false);
        if(node == NONE) return false;
        addDrill(s, node);
        return true;
    }

    /**
     * Line and position that a drill which stands on the site delivers to, as long as the belts for single items that are planned
     * beside it are not there; {-1, 0} for the core, null for nothing.
     */
    public int[] outlet(int s){
        int node = attach(s, 1e9, -1, true);
        if(node == NONE) return null;
        if(node < 0) return new int[]{-1, 0};
        int line = lineOf[node] - 1;
        return new int[]{line, posOf(line, node % n)};
    }

    /**
     * Best belt for a drill on the site: among the lines that it touches the one with the most spare capacity, and on that line
     * the tile closest to the sink. Returns TO_CORE when it touches the core, NONE if it touches nothing usable or would pollute a
     * dedicated line.
     *
     * @param tile belt that is preferred to all others, or -1
     * @param passing whether the drill is going to vanish before anything can get on a dedicated line
     */
    int attach(int s, double capacity, int tile, boolean passing){
        int sx = sites.x[s], sy = sites.y[s], sz = sites.size[s], best = NONE, wanted = NONE;
        double bestSpare = -1;
        boolean core = false;
        for(int side = 0; side < 4; side++){
            for(int k = 0; k < sz; k++){
                int x = side == 0 ? sx + sz : side == 2 ? sx - 1 : sx + k;
                int y = side == 1 ? sy + sz : side == 3 ? sy - 1 : sy + k;
                if(!g.in(x, y)) continue;
                if(g.isCore(x, y)){
                    core = true;
                    continue;
                }
                int t = g.idx(x, y);
                if(pure[t] != -1 && pure[t] != sites.item[s]){
                    if(passing) continue;
                    return NONE;
                }
                int node = node(t);
                if(node == -1 || role[node] == Line.BRIDGE_OUT || fixed[t]) continue;
                //belts and bridges do not take anything from the side that they lead to
                if(role[node] == Line.BELT && dir[node] == Dir.opposite(side)) continue;
                if(role[node] == Line.BRIDGE_IN && Dir.of(next[node] % n % g.w - x, next[node] % n / g.w - y) == Dir.opposite(side)) continue;
                if(pure[t] != -1 && posOf(lineOf[node] - 1, t) >= lines.get(lineOf[node] - 1).open) continue;
                if(t == tile) wanted = node;
                if(best != NONE && lineOf[best] == lineOf[node]){
                    if(downstream(best, node)) best = node;
                    continue;
                }
                double sp = spare(node, capacity);
                if(sp > bestSpare){
                    bestSpare = sp;
                    best = node;
                }
            }
        }
        return core ? TO_CORE : wanted != NONE ? wanted : best;
    }

    /** Every belt tile on which a drill on the site puts items, as pairs of line and position; it serves them in turns. */
    public int[] entries(int s){
        int sx = sites.x[s], sy = sites.y[s], sz = sites.size[s], count = 0;
        int[] r = new int[8 * sz];
        for(int side = 0; side < 4; side++){
            for(int k = 0; k < sz; k++){
                int x = side == 0 ? sx + sz : side == 2 ? sx - 1 : sx + k;
                int y = side == 1 ? sy + sz : side == 3 ? sy - 1 : sy + k;
                if(!g.in(x, y) || g.isCore(x, y)) continue;
                int t = g.idx(x, y), node = node(t);
                if(node == -1){
                    //a crossing passes on what goes in the direction of one of the two belts
                    if(!isJunction(t) || dir[t] != side && dir[t + n] != side) continue;
                    node = dir[t] == side ? t : t + n;
                }else if(role[node] == Line.BRIDGE_OUT || dir[node] == Dir.opposite(side) || fixed[t] && dir[node] != side){
                    continue;
                }
                r[count++] = lineOf[node] - 1;
                r[count++] = posOf(lineOf[node] - 1, t);
            }
        }
        return Arrays.copyOf(r, count);
    }

    /** Whether b lies between a and the end of their common line. */
    private boolean downstream(int a, int b){
        int line = lineOf[a];
        while(a >= 0 && lineOf[a] == line){
            if(a == b) return true;
            a = next[a];
        }
        return false;
    }

    public void addDrill(int s, int node){
        int sx = sites.x[s], sy = sites.y[s], sz = sites.size[s];
        for(int dy = 0; dy < sz; dy++){
            for(int dx = 0; dx < sz; dx++){
                int t = g.idx(sx + dx, sy + dy);
                occ[t] = DRILL;
                drillAt[t] = s;
            }
        }
        drills.add(new int[]{s, node});
        push(node, sites.rate[s]);
        out[sites.item[s]] += sites.rate[s];
        if(node >= 0) delivered.get(rootOf(node))[sites.item[s]] += sites.rate[s];
    }

    public void removeDrill(int index){
        int[] d = drills.get(index);
        int s = d[0], sx = sites.x[s], sy = sites.y[s], sz = sites.size[s];
        for(int dy = 0; dy < sz; dy++){
            for(int dx = 0; dx < sz; dx++){
                int t = g.idx(sx + dx, sy + dy);
                occ[t] = FREE;
                drillAt[t] = -1;
            }
        }
        push(d[1], -sites.rate[s]);
        out[sites.item[s]] -= sites.rate[s];
        if(d[1] >= 0) delivered.get(rootOf(d[1]))[sites.item[s]] -= sites.rate[s];
        int last = drills.size() - 1;
        drills.set(index, drills.get(last));
        drills.remove(last);
    }

    private void push(int node, double amount){
        for(int guard = 0; node >= 0 && guard < 2 * n; node = next[node], guard++) flow[node] += amount;
    }

    public int beltCount(){
        return belts;
    }

    //region queries for finished layouts

    /** Index of the only line on a tile, or -1 when there is none or a crossing. */
    public int lineAt(int tile){
        int node = node(tile);
        return node == -1 ? -1 : lineOf[node] - 1;
    }

    /** Site of the drill on a tile, or -1. */
    public int siteOn(int x, int y){
        return g.in(x, y) ? drillAt[g.idx(x, y)] : -1;
    }

    /** Index in {@link #drills} of the drill on a tile, or -1. */
    public int drillOn(int x, int y){
        if(!g.in(x, y) || drillAt[g.idx(x, y)] == -1) return -1;
        for(int i = 0; i < drills.size(); i++) if(drills.get(i)[0] == drillAt[g.idx(x, y)]) return i;
        return -1;
    }

    /** Whether a bridge ends on the tile; it hands items to everything around it. */
    public boolean isBridgeEnd(int x, int y){
        return g.in(x, y) && lineOf[g.idx(x, y)] > 0 && role[g.idx(x, y)] == Line.BRIDGE_OUT;
    }

    /** Whether any belt is planned on the tile. */
    public boolean isBelt(int x, int y){
        return g.in(x, y) && occ[g.idx(x, y)] > 0;
    }

    /** Whether a belt on the tile is dedicated to one item. */
    public boolean isPure(int x, int y){
        return g.in(x, y) && pure[g.idx(x, y)] != -1;
    }

    public boolean isCrossing(int tile){
        return isJunction(tile);
    }

    /** Index of the line that line {@code i} ends in, or -1. */
    public int parentOf(int i){
        Line l = lines.get(i);
        int last = nodeOf(l.tiles[l.tiles.length - 1], i + 1);
        return next[last] < 0 ? -1 : lineOf[next[last]] - 1;
    }

    /** Position within the parent line where line {@code i} ends. */
    public int parentPosOf(int i){
        int p = parentOf(i);
        if(p == -1) return -1;
        Line l = lines.get(i);
        int node = next[nodeOf(l.tiles[l.tiles.length - 1], i + 1)];
        return posOf(p, node % n);
    }

    public int posOf(int line, int tile){
        int[] t = lines.get(line).tiles;
        for(int k = 0; k < t.length; k++) if(t[k] == tile) return k;
        return -1;
    }

    /** Line and position fed by the drill with the given index in {@link #drills}, or null if it touches the core. */
    public int[] feeds(int drill){
        int node = drills.get(drill)[1];
        if(node < 0) return null;
        int line = lineOf[node] - 1;
        return new int[]{line, posOf(line, node % n)};
    }

    //endregion
}
