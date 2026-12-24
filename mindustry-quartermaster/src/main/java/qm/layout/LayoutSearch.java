package qm.layout;

import qm.model.*;

import java.util.*;

/**
 * Finds a ground plan of belts and drills that extracts as much value as possible.
 *
 * <p>Placing drills and belts optimally contains packing and Steiner tree problems, so it is solved by large neighbourhood
 * search: part of the plan is torn out and rebuilt with a randomized constructive heuristic, and the result is kept if the plan as
 * a whole improved (or, early in the search, did not get much worse). The heuristic is built from exact pieces:
 * <ul>
 * <li>straight lanes through ore with drills on both sides, where dynamic programming finds the best packing of each side;</li>
 * <li>cheapest routes from the lanes to the core or to a line with spare capacity, for all lanes at once;</li>
 * <li>exchange moves that fit drills along everything that was routed.</li>
 * </ul>
 */
public final class LayoutSearch{
    public static final class Params{
        /** Items per second that one line may carry. */
        public double capacity = 4.4;
        /** Value per item. */
        public double[] price;
        /** Extraction rate per item up to which it has its full value; beyond it counts {@link #surplus} of it. */
        public double[] target;
        public double surplus = 0.15;
        /** Items per second that the player's demands take, and what one item is worth there in addition to its price. */
        public double[] need, needWorth;
        /** Whether only drills along a demand's own belt can supply it, as nothing can be taken from the core or from other belts. */
        public boolean direct;
        /** Value per second that a belt tile has to earn, and the same per unit of construction cost for drills. */
        public double beltCost = 0.006, costRate = 0.003;
        /** Construction cost of what supplies a drill with one unit of power. */
        public double powerCost;
        /** Number of lines that may end in the core. */
        public int maxEntries = 99;
        /** What can be made of items that share a belt, and of items that meet in the core; may be null. */
        public Refinery beside, atCore;
        /** Weight of the two: 0 when factories can only stand beside belts, towards 1 when the core can feed them. */
        public double coreShare = 0;
        /** Items per second that factories at the core can get without any of the plan's drills. */
        public double[] supply;
        public int iterations = 400;
        public long millis = 2500;
        public Clock clock = new Clock(true);
        public long seed = 1;
    }

    private final Grid g;
    private final Catalog cat;
    private final Sites sites;
    private final Params prm;
    private final PathFinder pf;
    private final Rng rng;
    private final int[] tileCost;
    /** Construction cost of each site's drill in value per second. */
    private final double[] siteCost;
    private final int[] stamp;
    private int stampId;
    private final PathFinder.Route route = new PathFinder.Route();
    /** Sites with drills that have already been built. */
    private boolean[] standing = {};

    public Layout best;
    public double bestScore;
    public int iterationsDone;

    public LayoutSearch(Grid g, Catalog cat, Sites sites, Params prm){
        this.g = g;
        this.cat = cat;
        this.sites = sites;
        this.prm = prm;
        pf = new PathFinder(g, cat);
        rng = new Rng(prm.seed);
        stamp = new int[g.w * g.h];
        siteCost = new double[sites.n];
        for(int s = 0; s < sites.n; s++) siteCost[s] = (Prices.worth(sites.drill[s].cost, prm.price) + sites.drill[s].power * prm.powerCost) * prm.costRate;
        zero = new double[prm.price.length];
        core = new double[prm.price.length];
        tileCost = new int[g.w * g.h];
        double[] tileValue = new double[g.w * g.h];
        for(int s = 0; s < sites.n; s++){
            //value per second that is lost when a belt covers one of the tiles below the drill
            double v = sites.rate[s] * prm.price[sites.item[s]] / (sites.size[s] * sites.size[s]) * Math.min(1, prm.target[sites.item[s]] / 2);
            for(int k = 0; k < sites.size[s] * sites.size[s]; k++){
                int t = g.idx(sites.x[s] + k % sites.size[s], sites.y[s] + k / sites.size[s]);
                tileValue[t] = Math.max(tileValue[t], v);
            }
        }
        for(int t = 0; t < tileCost.length; t++) tileCost[t] = 10 + (int)Math.min(100, 10 * 0.6 * tileValue[t] / prm.beltCost);
    }

    /**
     * @param base static occupancy and lines that have to be kept
     * @param lines lines to start with, may be empty
     * @param drills sites to start with, each with the belt tile that the drill serves or -1
     */
    public Layout run(Layout base, List<Line> lines, List<int[]> drills){
        Clock clock = prm.clock;
        long begin = clock.now(), total = prm.millis * 1000000L;
        Layout cur = assemble(base, lines, drills);
        //without any place for a drill there is nothing to look for
        boolean idle = sites.n == 0;
        if(!idle) construct(cur, 0);
        clock.spend(4 * ITERATION);
        double curScore = score(cur);
        best = cur;
        bestScore = curScore;
        int fixed = base.lines.size();
        for(int it = 0; it < prm.iterations && !idle; it++){
            long passed = clock.now() - begin;
            if(passed >= total) break;
            iterationsDone++;
            clock.spend(ITERATION);
            double progress = Math.max(it / (double)prm.iterations, passed / (double)total);
            Layout l = copy(cur, destroy(cur, fixed));
            construct(l, NOISE);
            double sc = score(l);
            if(sc > curScore - 0.02 * Math.abs(curScore) * (1 - progress) * (1 - progress) * rng.next()){
                cur = l;
                curScore = sc;
            }
            if(sc > bestScore + 1e-9){
                best = l;
                bestScore = sc;
            }else if(it % 60 == 59 && curScore < bestScore){
                cur = best;
                curScore = bestScore;
            }
        }
        return best;
    }

    /**
     * Puts lines and drills on what stands already, as far as they fit.
     *
     * @param drills sites, each with the belt tile that the drill serves or -1
     */
    public Layout assemble(Layout base, List<Line> lines, List<int[]> drills){
        standing = new boolean[sites.n];
        for(int[] d : base.drills) standing[d[0]] = true;
        Layout l = copy(base, null);
        for(Line line : lines) if(l.fits(line) && l.separate(line)) l.addLine(line);
        for(int[] d : drills) place(l, d[0], d[1]);
        return l;
    }

    /**
     * Makes a small change to a layout: adds something, or tears out a line, sometimes together with its closest neighbours, and
     * fills the space in another way.
     *
     * @param fixed number of lines that have to stay
     * @param weight how likely each line is to be chosen, relative to the others
     */
    public Layout vary(Layout l, int fixed, double[] weight){
        prm.clock.spend(ITERATION);
        int m = l.lines.size();
        boolean[] drop = new boolean[m];
        if(m > fixed && rng.next() > ADD){
            double sum = 0;
            for(int i = fixed; i < m; i++) sum += weight[i];
            double at = rng.next() * sum;
            int c = fixed;
            while(c < m - 1 && (at -= weight[c]) > 0) c++;
            drop[c] = true;
            for(int k = 0; k < 3 && rng.next() < 0.35; k++) dropNeighbour(l, fixed, c, drop);
        }
        Layout r = copy(l, drop);
        construct(r, NOISE);
        return r;
    }

    /** How much chance there is in rebuilding a part of a layout, and how often a small change only adds something. */
    private static final double NOISE = 0.35, ADD = 0.1;
    /** Typical nanoseconds per iteration. */
    private static final long ITERATION = 5_000_000;

    /** Cost of a belt per tile, higher where it would cover ore; for routes that are planned outside the search. */
    public int[] tileCosts(){
        return tileCost;
    }

    public double score(Layout l){
        double v = -prm.beltCost * l.beltCount();
        if(prm.need != null && !prm.direct) for(int i = 0; i < l.out.length; i++) v += prm.needWorth[i] * Math.min(l.out[i], prm.need[i]);
        if(prm.need != null && prm.direct) for(int i = 0; i < l.lines.size(); i++) if(serves(l, i)) v += prm.needWorth[l.lines.get(i).only] * Math.min(l.delivered.get(i)[l.lines.get(i).only], l.lines.get(i).limit);
        for(int i = 0; i < l.out.length; i++) v += prm.price[i] * (Math.min(l.out[i], prm.target[i]) + prm.surplus * Math.max(0, l.out[i] - prm.target[i]));
        for(int[] d : l.drills) if(!standing[d[0]]) v -= siteCost[d[0]];
        if(prm.beside != null){
            double b = 0;
            for(double[] f : l.delivered) if(f != null) b += prm.beside.value(f);
            v += b * (1 - prm.coreShare);
        }
        if(prm.atCore != null) v += prm.atCore.value(atCore(l)) * prm.coreShare;
        return v;
    }

    /** Whether a line leads to a demand by itself. */
    private static boolean serves(Layout l, int line){
        Line ln = l.lines.get(line);
        return ln.only != -1 && ln.join == Line.DEMAND && l.delivered.get(line) != null;
    }

    /** Value that a drill adds to the current plan, before considering what else is on its belt. */
    private double gain(Layout l, int s){
        int it = sites.item[s];
        double r = sites.rate[s], room = Math.max(0, Math.min(r, prm.target[it] - l.out[it]));
        double more = prm.need == null || prm.direct ? 0 : prm.needWorth[it] * Math.max(0, Math.min(r, prm.need[it] - l.out[it]));
        return more + prm.price[it] * (room + prm.surplus * (r - room)) - (standing[s] ? 0 : siteCost[s]);
    }

    //region mixtures

    /** Added value of one more item per second, per tree (indexed by root line; last entry: a new tree) and item. */
    private double[][] extra = new double[0][];
    private double[] extraMax, extraCore;

    /** Recomputes the marginal values of all items on all trees. */
    private void valueMixtures(Layout l){
        int n = l.out.length, m = l.lines.size();
        if(extraMax == null){
            extraMax = new double[n];
            extraCore = new double[n];
        }
        if(extra.length < m + 1) extra = new double[m * 2 + 4][n];
        Arrays.fill(extraMax, 0);
        Arrays.fill(extraCore, 0);
        if(prm.atCore != null) prm.atCore.marginal(atCore(l), 0.8, extraCore);
        for(int i = 0; i <= m; i++){
            double[] f = i < m ? l.delivered.get(i) : zero;
            if(f == null) continue;
            if(prm.beside == null) Arrays.fill(extra[i], 0);
            else prm.beside.marginal(f, 0.8, extra[i]);
            for(int k = 0; k < n; k++){
                extra[i][k] = extra[i][k] * (1 - prm.coreShare) + extraCore[k] * prm.coreShare;
                if(prm.direct && i < m && k == l.lines.get(i).only && serves(l, i) && f[k] < l.lines.get(i).limit) extra[i][k] += prm.needWorth[k];
                extraMax[k] = Math.max(extraMax[k], extra[i][k]);
            }
        }
    }

    private final double[] zero, core;

    /** Everything that factories at the core can use, in items per second. */
    private double[] atCore(Layout l){
        for(int i = 0; i < core.length; i++) core[i] = l.out[i] + (prm.supply == null ? 0 : prm.supply[i]);
        return core;
    }

    /** Added value per item per second on the tree that a node or join tile belongs to. */
    private double extraAt(Layout l, int root, int item){
        return extra[root == -1 ? l.lines.size() : root][item];
    }

    //endregion

    //region neighbourhoods

    /** Chooses lines to tear out. Lines that end in a removed line go with it. */
    private boolean[] destroy(Layout l, int fixed){
        int m = l.lines.size();
        boolean[] drop = new boolean[m];
        if(m > fixed){
            if(rng.next() < 0.65){
                //one line and some of its neighbours
                int c = fixed + rng.nextInt(m - fixed), k = 1 + rng.nextInt(3);
                drop[c] = true;
                for(; k > 0; k--) dropNeighbour(l, fixed, c, drop);
            }else{
                //everything that touches a window
                int s = 5 + rng.nextInt(14), wx = rng.nextInt(Math.max(1, g.w - s)), wy = rng.nextInt(Math.max(1, g.h - s));
                for(int tries = 0; tries < 20; tries++){
                    boolean any = false;
                    for(int i = fixed; i < m; i++){
                        for(int t : l.lines.get(i).tiles){
                            int x = t % g.w, y = t / g.w;
                            if(x >= wx && y >= wy && x < wx + s && y < wy + s){
                                drop[i] = any = true;
                                break;
                            }
                        }
                    }
                    if(any) break;
                    wx = rng.nextInt(Math.max(1, g.w - s));
                    wy = rng.nextInt(Math.max(1, g.h - s));
                }
            }
        }
        return drop;
    }

    /** Chooses one of the lines that are close to a certain one. */
    private void dropNeighbour(Layout l, int fixed, int line, boolean[] drop){
        int cx = center(l.lines.get(line), true), cy = center(l.lines.get(line), false), best = -1;
        double least = 1e9;
        for(int i = fixed; i < drop.length; i++){
            if(drop[i]) continue;
            double d = Math.abs(center(l.lines.get(i), true) - cx) + Math.abs(center(l.lines.get(i), false) - cy) + rng.next() * 12;
            if(d >= least) continue;
            least = d;
            best = i;
        }
        if(best != -1) drop[best] = true;
    }

    private int center(Line l, boolean x){
        int t = l.tiles[l.tiles.length / 3];
        return x ? t % g.w : t / g.w;
    }

    /** Rebuilds a layout without some of its lines. */
    private Layout copy(Layout l, boolean[] drop){
        Layout r = new Layout(l);
        int[] mapped = new int[l.lines.size() + 1];
        for(int i = 0; i < l.lines.size(); i++){
            Line line = l.lines.get(i);
            if(drop != null && drop[i]) continue;
            if(line.join >= 0){
                int node = l.node(line.join), owner = 0;
                //the receiving line is whichever line the last tile flows into
                int last = l.nodeOf(line.tiles[line.tiles.length - 1], i + 1);
                if(last != -1 && l.next[last] >= 0) owner = l.lineOf[l.next[last]];
                else if(node != -1) owner = l.lineOf[node];
                if(owner == 0 || mapped[owner] == 0) continue;
            }
            if(!r.fits(line)) continue;
            mapped[i + 1] = r.addLine(line);
        }
        for(int[] d : l.drills){
            if(d[1] >= 0 && mapped[l.lineOf[d[1]]] == 0) continue;
            place(r, d[0], d[1] < 0 ? -1 : d[1] % (g.w * g.h));
        }
        return r;
    }

    /** @param tile the belt that the drill has been serving so far, or -1 */
    private boolean place(Layout l, int s, int tile){
        if(!l.siteFree(s)) return false;
        int node = l.attach(s, prm.capacity, tile, false);
        if(node == Layout.NONE || node >= 0 && node % (g.w * g.h) != tile && l.spare(node, prm.capacity) < sites.rate[s] * 0.6) return false;
        l.addDrill(s, node);
        return true;
    }

    //endregion
    //region construction

    private void construct(Layout l, double noise){
        PathFinder.Sinks sinks = new PathFinder.Sinks();
        sinks.capacity = prm.capacity;
        for(int guard = 0; guard < 60; guard++){
            int entries = 0;
            for(Line line : l.lines) if(line.join == Line.CORE) entries++;
            sinks.core = entries < prm.maxEntries;
            sinks.minSpare = prm.capacity * 0.12;
            pf.run(l, sinks, tileCost);
            valueMixtures(l);
            Lane lane = bestLane(l, noise);
            if(lane == null) break;
            commit(l, lane);
        }
        valueMixtures(l);
        fill(l);
    }

    private static final class Lane{
        double net;
        Line line;
        List<Integer> sites = new ArrayList<>();
    }

    //scratch space for one straight run of free tiles
    private final int[] pickPos = new int[1024], pickSite = new int[1024];
    private final double[] pickGain = new double[1024];
    private double[] dp = new double[1024];
    private int[] dpPick = new int[1024];

    /** Raw candidates before routing: orientation, row, first and last column, direction, range of picks. */
    private static final class Raw{
        boolean horizontal;
        int row, from, to, dir;
        double net;
        int[] sites;
    }

    private Lane bestLane(Layout l, double noise){
        List<Raw> raws = new ArrayList<>();
        for(int o = 0; o < 2; o++){
            boolean hor = o == 0;
            int rows = hor ? g.h : g.w, cols = hor ? g.w : g.h;
            for(int r = 0; r < rows; r++){
                int c = 0;
                while(c < cols){
                    while(c < cols && !(hor ? l.isOpen(c, r) : l.isOpen(r, c))) c++;
                    int from = c;
                    while(c < cols && (hor ? l.isOpen(c, r) : l.isOpen(r, c))) c++;
                    if(c > from) scanRun(l, hor, r, from, c - 1, raws, noise);
                }
            }
        }
        if(raws.isEmpty()) return null;
        raws.sort((a, b) -> Double.compare(b.net, a.net));
        Lane best = null;
        int tested = 0;
        for(Raw raw : raws){
            if(best != null && raw.net <= best.net) break;
            Lane lane = realize(l, raw);
            if(lane != null && lane.net > 0.02 && (best == null || lane.net > best.net)) best = lane;
            if(++tested >= 40 && best != null) break;
        }
        return best;
    }

    /** Packs drills along both sides of a straight run of free tiles and extracts the best stretch for each flow direction. */
    private void scanRun(Layout l, boolean hor, int row, int from, int to, List<Raw> out, double noise){
        int picks = 0;
        for(int side = 0; side < 2; side++) picks = packSide(l, hor, row, from, to, side == 0, picks);
        if(picks == 0) return;
        //order picks along the run
        for(int i = 1; i < picks; i++){
            int p = pickPos[i], s = pickSite[i], j = i - 1;
            double gn = pickGain[i];
            while(j >= 0 && pickPos[j] > p){
                pickPos[j + 1] = pickPos[j];
                pickSite[j + 1] = pickSite[j];
                pickGain[j + 1] = pickGain[j];
                j--;
            }
            pickPos[j + 1] = p;
            pickSite[j + 1] = s;
            pickGain[j + 1] = gn;
        }
        double jitter = 1 - noise * rng.next();
        for(int flow = 0; flow < 2; flow++){
            Raw best = null;
            int laneDir = hor ? (flow == 0 ? 0 : 2) : (flow == 0 ? 1 : 3);
            for(int i = 0; i < picks; i++){
                double load = 0, value = 0;
                int first = Integer.MAX_VALUE, last = -1, prevEnd = -1;
                laneItems = 0;
                for(int j = i; j < picks; j++){
                    int s = pickSite[j], sz = sites.size[s];
                    if(j > i && pickPos[j] - prevEnd > 10) break;
                    load += sites.rate[s];
                    if(load > prm.capacity * 1.02) break;
                    value += pickGain[j];
                    addLaneItem(sites.item[s], sites.rate[s]);
                    first = Math.min(first, Math.max(from, pickPos[j] + sz - 1));
                    last = Math.max(last, Math.min(to, pickPos[j]));
                    prevEnd = Math.max(prevEnd, pickPos[j] + sz - 1);
                    int a = Math.min(first, last), b = Math.max(first, last);
                    if(a < from || b > to) continue;
                    int end = flow == 0 ? b : a;
                    int tile = hor ? g.idx(end, row) : g.idx(row, end);
                    int d = pf.bestDir(tile, Dir.opposite(laneDir));
                    if(d == -1 || pf.spare[tile * 4 + d] < load * 0.98) continue;
                    double net = value - prm.beltCost * ((b - a) + pf.cost[tile * 4 + d] / 10.0);
                    if(laneItems > 0){
                        int root = l.rootOf(pf.joinNode(l, tile, d));
                        for(int q = 0; q < laneItems; q++) net += laneRate[q] * extraAt(l, root, laneItem[q]);
                    }
                    if(net <= 0) continue;
                    if(best == null || net * jitter > best.net){
                        best = new Raw();
                        best.horizontal = hor;
                        best.row = row;
                        best.from = a;
                        best.to = b;
                        best.dir = laneDir;
                        best.net = net * jitter;
                        best.sites = Arrays.copyOfRange(pickSite, i, j + 1);
                    }
                }
            }
            if(best != null) out.add(best);
        }
    }

    private int laneItems;
    private final int[] laneItem = new int[32];
    private final double[] laneRate = new double[32];

    private void addLaneItem(int item, double rate){
        if(extraMax[item] <= 0) return;
        for(int q = 0; q < laneItems; q++){
            if(laneItem[q] == item){
                laneRate[q] += rate;
                return;
            }
        }
        laneItem[laneItems] = item;
        laneRate[laneItems++] = rate;
    }

    /** Weighted interval scheduling: the most valuable set of non overlapping drills along one side of a run. */
    private int packSide(Layout l, boolean hor, int row, int from, int to, boolean upper, int picks){
        int smax = sites.sizes[sites.sizes.length - 1];
        int lo = from - smax + 1, len = to - from + 1 + 2 * (smax - 1) + 1;
        if(dp.length < len + 1){
            dp = new double[len * 2];
            dpPick = new int[len * 2];
        }
        dp[0] = 0;
        boolean any = false;
        for(int c = 0; c < len - 1; c++){
            //dp[c + 1]: best value using positions lo .. lo + c
            dp[c + 1] = dp[c];
            dpPick[c + 1] = -1;
            for(int k = 0; k < sites.sizes.length; k++){
                int s = sites.sizes[k];
                if(c + 1 < s) continue;
                int start = lo + c - s + 1;
                if(start > to || start + s - 1 < from) continue;
                int side = upper ? row + 1 : row - s;
                int id = hor ? sites.at(k, start, side) : sites.at(k, side, start);
                if(id == -1 || !l.siteFree(id)) continue;
                double gn = gain(l, id) + sites.rate[id] * extraMax[sites.item[id]];
                if(gn <= 0) continue;
                if(dp[c + 1 - s] + gn > dp[c + 1] + 1e-12){
                    dp[c + 1] = dp[c + 1 - s] + gn;
                    dpPick[c + 1] = id;
                    any = true;
                }
            }
        }
        if(!any) return picks;
        for(int c = len - 1; c > 0; ){
            int id = dpPick[c];
            if(id == -1){
                c--;
                continue;
            }
            if(picks < pickPos.length){
                pickSite[picks] = id;
                pickPos[picks] = hor ? sites.x[id] : sites.y[id];
                pickGain[picks++] = gain(l, id);
            }
            c -= sites.size[id];
        }
        return picks;
    }

    /** Turns a candidate into a line with a concrete route; drills that the route would run over are left out. */
    private Lane realize(Layout l, Raw raw){
        route.size = 0;
        int step = raw.dir < 2 ? 1 : -1, end = step > 0 ? raw.to : raw.from;
        stampId++;
        for(int c = step > 0 ? raw.from : raw.to; c != end; c += step){
            int t = raw.horizontal ? g.idx(c, raw.row) : g.idx(raw.row, c);
            stamp[t] = stampId;
            route.add(t, raw.dir, Line.BELT);
        }
        int lane = route.size, tile = raw.horizontal ? g.idx(end, raw.row) : g.idx(raw.row, end);
        int d = pf.bestDir(tile, Dir.opposite(raw.dir));
        pf.trace(tile, d, route);
        for(int k = lane; k < route.size; k++){
            //a route that comes back through its own lane is not usable
            if(stamp[route.tiles[k]] == stampId) return null;
            stamp[route.tiles[k]] = stampId;
        }
        if(route.join >= 0 && stamp[route.join] == stampId) return null;
        Line line = route.line();
        if(!line.isSimple(g.w)) return null;
        Lane r = new Lane();
        for(int s : raw.sites){
            boolean hit = false;
            for(int k = 0; k < sites.size[s] * sites.size[s] && !hit; k++){
                hit = stamp[g.idx(sites.x[s] + k % sites.size[s], sites.y[s] + k / sites.size[s])] == stampId;
            }
            if(!hit){
                r.sites.add(s);
                r.net += gain(l, s);
            }
        }
        if(r.sites.isEmpty()) return null;
        int root = l.rootOf(pf.joinNode(l, tile, d));
        for(int s : r.sites) r.net += sites.rate[s] * extraAt(l, root, sites.item[s]);
        r.net -= prm.beltCost * (lane + pf.cost[tile * 4 + d] / 10.0);
        r.line = line;
        return r;
    }

    private void commit(Layout l, Lane lane){
        l.addLine(lane.line);
        for(int s : lane.sites) place(l, s, -1);
    }

    /** Fits additional drills along all lines and exchanges drills for better ones until nothing improves. */
    private void fill(Layout l){
        int[] cand = new int[256];
        int count = 0;
        stampId++;
        boolean[] seen = new boolean[sites.n];
        for(int t = 0; t < l.n + 0; t++){
            boolean source = l.occ[t] > 0 || g.isCore(t % g.w, t / g.w);
            if(!source) continue;
            int x = t % g.w, y = t / g.w;
            for(int k = 0; k < sites.sizes.length; k++){
                int s = sites.sizes[k];
                for(int o = 0; o < s; o++){
                    for(int side = 0; side < 4; side++){
                        int cx = side == 0 ? x + 1 : side == 2 ? x - s : x - o, cy = side == 1 ? y + 1 : side == 3 ? y - s : y - o;
                        int id = sites.at(k, cx, cy);
                        if(id == -1 || seen[id]) continue;
                        seen[id] = true;
                        if(count == cand.length) cand = Arrays.copyOf(cand, count * 2);
                        cand[count++] = id;
                    }
                }
            }
        }
        for(int pass = 0; pass < 6; pass++){
            boolean changed = false;
            int shift = count == 0 ? 0 : rng.nextInt(count);
            for(int q = 0; q < count; q++){
                int s = cand[(q + shift) % count];
                if(exchange(l, s, pass)) changed = true;
                //marginal values shift as belts fill up
                if((q & 31) == 31 && prm.beside != null) valueMixtures(l);
            }
            if(!changed && pass > 1) break;
        }
    }

    private final int[] conflict = new int[16];

    /** Places the drill if it is worth more than the drills that have to make room for it. */
    private boolean exchange(Layout l, int s, int pass){
        int conflicts = 0, sz = sites.size[s];
        double lost = 0;
        for(int k = 0; k < sz * sz; k++){
            int t = g.idx(sites.x[s] + k % sz, sites.y[s] + k / sz);
            if(l.occ[t] == Layout.FREE) continue;
            if(l.occ[t] != Layout.DRILL) return false;
            int o = l.drillAt[t];
            if(o == s) return false;
            boolean known = false;
            for(int c = 0; c < conflicts; c++) known |= conflict[c] == o;
            if(!known){
                if(conflicts == conflict.length) return false;
                conflict[conflicts++] = o;
            }
        }
        double gn = gain(l, s) + sites.rate[s] * extraMax[sites.item[s]];
        if(gn <= 0) return false;
        int node = l.attach(s, prm.capacity, -1, false);
        if(node == Layout.NONE) return false;
        double here = extraAt(l, l.rootOf(node), sites.item[s]);
        if(gain(l, s) + sites.rate[s] * here <= 0) return false;
        if(conflicts == 0) return place(l, s, -1);
        if(pass == 0) return false;
        for(int c = 0; c < conflicts; c++){
            int o = conflict[c], on = l.attach(o, prm.capacity, -1, false);
            lost += sites.rate[o] * (prm.price[sites.item[o]] + (on == Layout.NONE ? 0 : extraAt(l, l.rootOf(on), sites.item[o]))) + (standing[o] ? siteCost[o] : -siteCost[o]);
        }
        if(sites.rate[s] * (prm.price[sites.item[s]] + here) - siteCost[s] <= lost + 1e-9) return false;
        int[] nodes = new int[conflicts];
        for(int c = 0; c < conflicts; c++){
            for(int i = 0; i < l.drills.size(); i++){
                if(l.drills.get(i)[0] == conflict[c]){
                    nodes[c] = l.drills.get(i)[1];
                    l.removeDrill(i);
                    break;
                }
            }
        }
        if(place(l, s, -1)) return true;
        for(int c = 0; c < conflicts; c++) l.addDrill(conflict[c], nodes[c]);
        return false;
    }

    //endregion
}
