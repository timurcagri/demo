package econ.layout;

import econ.layout.Grid.Kind;
import econ.model.Catalog;
import econ.model.Res;
import econ.route.Router;
import econ.route.Router.Cell;
import econ.route.Router.Target;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Chooses drill fields. The classic efficient Mindustry pattern is a straight belt with 2x2 drills on both
 * sides, so that is the search space, but within it the choice is <em>exact</em>:
 *
 * <ol>
 *   <li>for each candidate lane (axis, line, run of free tiles) the best drills on each side are a
 *       maximum-weight set of non-overlapping length-2 intervals, solved exactly by a 1-D DP;</li>
 *   <li>the lane is trimmed to the span it uses and given an exit at either end;</li>
 *   <li>candidates are ranked by net value (output over a reference horizon minus belt cost) using a cheap
 *       distance estimate, the best few are routed for real, and the best routed one wins;</li>
 *   <li>the winner is stamped into the grid so later lanes avoid and cross it.</li>
 * </ol>
 */
public final class LanePlanner {

    public static final class Config {
        public double horizon = 600;          // seconds of output a lane is credited with
        public int maxSites = 10;
        public int maxPerItem = 3;            // at most this many lanes of one resource
        public int minOre = 2;                // ignore drills with fewer ore tiles
        public int topK = 5;                  // candidates routed exactly per cluster per round
        public int maxCoreDistance = 120;
        public int minClusterTiles = 6;
        /** coal goes to the core as coal (for smelter modules) instead of through a graphite press on the way. */
        public boolean rawCoal = false;
        public double[] weights;              // value per resource (items/second -> value)
        public Router.Params router = new Router.Params();
    }

    private final Grid g;
    private final Config cfg;
    private final List<SiteLayout> sites = new ArrayList<>();
    /** sites whose belt feeds a crafter: any foreign drill touching them would jam the crafter. */
    private final java.util.Set<Integer> pureSites = new java.util.HashSet<>();

    public LanePlanner(Grid grid, Config cfg) {
        this.g = grid;
        this.cfg = cfg;
    }

    public List<SiteLayout> sites() { return sites; }

    // ------------------------------------------------------------------ drill dominance (Drill.countOre)

    /** Mindustry content order, used for tie-breaks between equally common ores. */
    private static int engineId(Res r) {
        return switch (r) {
            case COPPER -> 0; case LEAD -> 1; case METAGLASS -> 2; case GRAPHITE -> 3; case SAND -> 4;
            case COAL -> 5; case TITANIUM -> 6; case SCRAP -> 8; case SILICON -> 9;
        };
    }

    /**
     * Ore count the drill at (bx,by) would deliver of {@code want}, or 0 if the footprint is blocked or a
     * different ore would dominate. Mirrors Drill.countOre: sand loses ties, then count, then item id.
     */
    int oreUnder(Grid g, int bx, int by, Res want, Catalog.DrillType type) {
        if (touchesPureLine(bx, by, type.size())) return 0;
        int[] counts = new int[Res.N];
        for (int dy = 0; dy < type.size(); dy++)
            for (int dx = 0; dx < type.size(); dx++) {
                if (!g.free(bx + dx, by + dy)) return 0;
                Res r = g.dropAt(bx + dx, by + dy);
                if (r != null && type.canMine(r)) counts[r.ordinal()]++;
            }
        Res best = null;
        for (Res r : Res.values()) {
            if (counts[r.ordinal()] == 0) continue;
            if (best == null) { best = r; continue; }
            int a = Boolean.compare(!r.lowPriority, !best.lowPriority);
            if (a == 0) a = Integer.compare(counts[r.ordinal()], counts[best.ordinal()]);
            if (a == 0) a = Integer.compare(engineId(r), engineId(best));
            if (a > 0) best = r;
        }
        return best == want ? counts[want.ordinal()] : 0;
    }

    /** true if a block at (bx,by) of the given size would dump into a belt that feeds a crafter. */
    private boolean touchesPureLine(int bx, int by, int size) {
        if (pureSites.isEmpty() || !wantsNonPure) return false;
        for (int dy = -1; dy <= size; dy++)
            for (int dx = -1; dx <= size; dx++) {
                boolean ring = (dx == -1 || dx == size) != (dy == -1 || dy == size);
                if (!ring) continue;
                int x = bx + dx, y = by + dy;
                if (!g.in(x, y)) continue;
                int i = g.idx(x, y);
                Kind k = g.kind[i];
                if ((k == Kind.CONVEYOR || k == Kind.BRIDGE || k == Kind.JUNCTION) && pureSites.contains(g.owner[i])) return true;
            }
        return false;
    }

    /** true if (x,y) is edge-adjacent to a planned drill. */
    private boolean adjacentToDrill(int x, int y) {
        for (int d = 0; d < 4; d++) {
            int nx = x + Grid.DX[d], ny = y + Grid.DY[d];
            if (g.in(nx, ny) && g.kind[g.idx(nx, ny)] == Kind.DRILL) return true;
        }
        return false;
    }

    /** set per search: when the item being planned is not itself pure, it must not touch pure lines. */
    private boolean wantsNonPure = true;

    private boolean pressed(Res item) { return item == Res.COAL && !cfg.rawCoal; }

    // ------------------------------------------------------------------ candidates

    private record Drill(int bx, int by, int ore, int side) {}

    private static final class Candidate {
        boolean horizontal;
        int line, lo, hi;                 // lane tiles occupy [lo, hi] along the axis at coordinate `line`
        boolean exitHigh;                 // flow towards +axis
        List<Drill> drills = new ArrayList<>();
        double rate;                      // items/second of the target item
        double estimate;                  // net value before routing
        // set after routing
        Router.Route route;
        int[] press;
        double score;

        int exitX() { return horizontal ? (exitHigh ? hi : lo) : line; }
        int exitY() { return horizontal ? line : (exitHigh ? hi : lo); }
        int flowDir() { return horizontal ? (exitHigh ? 0 : 2) : (exitHigh ? 1 : 3); }
    }

    /** Best drills for one lane run via DP, exact for the lane family. */
    private Candidate evaluateRun(Res item, boolean horizontal, int line, int runLo, int runHi) {
        Catalog.DrillType type = item.hardness <= Catalog.MECHANICAL.tier() ? Catalog.MECHANICAL : Catalog.PNEUMATIC;
        Candidate c = new Candidate();
        c.horizontal = horizontal;
        c.line = line;
        List<Drill> chosen = new ArrayList<>();
        for (int side = 0; side < 2; side++) {
            int n = runHi - runLo + 1;
            double[] best = new double[n + 2];
            int[] take = new int[n + 2];
            int[] oreAt = new int[n + 2];
            for (int i = 0; i + 1 < n; i++) {
                int a = runLo + i;
                int bx, by;
                if (horizontal) { bx = a; by = side == 0 ? line + 1 : line - 2; }
                else            { bx = side == 0 ? line + 1 : line - 2; by = a; }
                int ore = oreUnder(g, bx, by, item, type);
                oreAt[i] = ore >= cfg.minOre ? ore : 0;
            }
            // best[i] = best value using positions < i ; position i may start a drill covering i,i+1
            for (int i = 0; i <= n; i++) {
                best[i] = i == 0 ? 0 : best[i - 1];
                take[i] = 0;
                if (i >= 2 && oreAt[i - 2] > 0) {
                    double v = best[i - 2] + type.rate(oreAt[i - 2], item);
                    if (v > best[i] + 1e-12) { best[i] = v; take[i] = 1; }
                }
            }
            for (int i = n; i > 0; ) {
                if (take[i] == 1) {
                    int a = runLo + i - 2;
                    int bx = horizontal ? a : (side == 0 ? line + 1 : line - 2);
                    int by = horizontal ? (side == 0 ? line + 1 : line - 2) : a;
                    chosen.add(new Drill(bx, by, oreAt[i - 2], side));
                    i -= 2;
                } else i--;
            }
        }
        if (chosen.isEmpty()) return null;
        // keep the best drills until the belt is full (one drill may overshoot)
        chosen.sort(Comparator.comparingInt((Drill d) -> -d.ore));
        double sum = 0;
        List<Drill> kept = new ArrayList<>();
        for (Drill d : chosen) {
            if (sum >= Catalog.CONVEYOR_THROUGHPUT) break;
            kept.add(d);
            sum += type.rate(d.ore, item);
        }
        c.drills = kept;
        c.rate = sum;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (Drill d : kept) {
            int a = horizontal ? d.bx : d.by;
            lo = Math.min(lo, a);
            hi = Math.max(hi, a + 1);
        }
        c.lo = lo;
        c.hi = hi;
        return c;
    }

    // ------------------------------------------------------------------ clusters

    private List<List<int[]>> clusters(Res item) {
        boolean[] seen = new boolean[g.w * g.h];
        List<List<int[]>> out = new ArrayList<>();
        for (int y = 0; y < g.h; y++)
            for (int x = 0; x < g.w; x++) {
                int i = g.idx(x, y);
                if (seen[i] || g.dropAt(x, y) != item || !g.buildable[i]) continue;
                List<int[]> comp = new ArrayList<>();
                java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
                q.add(new int[]{x, y});
                seen[i] = true;
                while (!q.isEmpty()) {
                    int[] c = q.poll();
                    comp.add(c);
                    for (int dy = -2; dy <= 2; dy++)
                        for (int dx = -2; dx <= 2; dx++) {
                            int nx = c[0] + dx, ny = c[1] + dy;
                            if (!g.in(nx, ny)) continue;
                            int ni = g.idx(nx, ny);
                            if (seen[ni] || g.dropAt(nx, ny) != item || !g.buildable[ni]) continue;
                            seen[ni] = true;
                            q.add(new int[]{nx, ny});
                        }
                }
                if (comp.size() >= cfg.minClusterTiles) out.add(comp);
            }
        return out;
    }

    private List<Candidate> candidatesFor(Res item, List<int[]> cluster) {
        boolean pure = pressed(item);                 // coal lanes feed a press and must stay clean
        wantsNonPure = !pure;
        int minX = Integer.MAX_VALUE, maxX = -1, minY = Integer.MAX_VALUE, maxY = -1;
        for (int[] c : cluster) {
            minX = Math.min(minX, c[0]); maxX = Math.max(maxX, c[0]);
            minY = Math.min(minY, c[1]); maxY = Math.max(maxY, c[1]);
        }
        List<Candidate> out = new ArrayList<>();
        for (int axis = 0; axis < 2; axis++) {
            boolean horizontal = axis == 0;
            int lineLo = (horizontal ? minY : minX) - 2, lineHi = (horizontal ? maxY : maxX) + 2;
            int spanLo = (horizontal ? minX : minY) - 2, spanHi = (horizontal ? maxX : maxY) + 2;
            for (int line = lineLo; line <= lineHi; line++) {
                int a = Math.max(0, spanLo);
                int limit = horizontal ? g.w : g.h;
                int b = Math.min(limit - 1, spanHi);
                int runStart = -1;
                for (int t = a; t <= b + 1; t++) {
                    boolean ok = t <= b && (horizontal ? g.free(t, line) && !(pure && adjacentToDrill(t, line))
                                                       : g.free(line, t) && !(pure && adjacentToDrill(line, t)));
                    if (ok && runStart < 0) runStart = t;
                    if (!ok && runStart >= 0) {
                        if (t - runStart >= 3) {
                            Candidate c = evaluateRun(item, horizontal, line, runStart, t - 1);
                            if (c != null) {
                                for (int exit = 0; exit < 2; exit++) {
                                    Candidate k = copyOf(c);
                                    k.exitHigh = exit == 1;
                                    k.estimate = estimate(k, item);
                                    if (k.estimate > 0) out.add(k);
                                }
                            }
                        }
                        runStart = -1;
                    }
                }
            }
        }
        out.sort(Comparator.comparingDouble((Candidate c) -> -c.estimate));
        return out;
    }

    /** Best total drill output of one lane run (package-private: used by tests to check the DP). */
    double bestLaneRate(Res item, boolean horizontal, int line, int lo, int hi) {
        Candidate c = evaluateRun(item, horizontal, line, lo, hi);
        return c == null ? 0 : c.rate;
    }

    private static Candidate copyOf(Candidate c) {
        Candidate k = new Candidate();
        k.horizontal = c.horizontal; k.line = c.line; k.lo = c.lo; k.hi = c.hi;
        k.drills = c.drills; k.rate = c.rate;
        return k;
    }

    private double value(Res item, double rate, boolean press) {
        double w = cfg.weights[(press ? Res.GRAPHITE : item).ordinal()];
        double r = press ? Catalog.GRAPHITE_PRESS.convert(Math.min(rate, Catalog.CONVEYOR_THROUGHPUT)) : rate;
        return w * r * cfg.horizon;
    }

    private double estimate(Candidate c, Res item) {
        int belts = c.hi - c.lo + 1;
        int trunk = g.coreDistance(c.exitX(), c.exitY());
        double cost = belts + trunk + (pressed(item) ? 105 : 0) + 12.0 * c.drills.size();
        return value(item, c.rate, pressed(item)) - cost;
    }

    // ------------------------------------------------------------------ routing

    private boolean routeCandidate(Candidate c, Res item, int siteId) {
        // lane tiles (exit first) are stamped temporarily so the router sees them as ours
        List<int[]> lane = laneCells(c);
        stampLane(c, lane, siteId);
        stampDrills(c, siteId);

        Router.Params rp = cfg.router;
        List<Target> targets = new ArrayList<>();
        int[] press = null;
        boolean ok = false;
        double bestCost = Double.MAX_VALUE;
        Router.Route best = null;

        if (pressed(item)) {
            // press touches the core; the trunk must end next to it and stay free of foreign drills
            List<int[]> spots = pressSpots(c.exitX(), c.exitY());
            Router.Params pure = copyParams(rp);
            pure.pure = true;
            for (int[] spot : spots) {
                stampPress(spot, siteId, true);
                targets = pressTargets(spot);
                Router.Route r = targets.isEmpty() ? null : routeFrom(c, targets, siteId, pure);
                stampPress(spot, siteId, false);
                if (r != null && r.cost() < bestCost) { bestCost = r.cost(); best = r; press = spot; }
            }
        } else {
            for (int[] p : g.perimeter()) if (g.free(p[0], p[1])) targets.add(new Target(p[0], p[1], g.rotTowardCore(p[0], p[1])));
            if (g.rotTowardCore(c.exitX(), c.exitY()) >= 0) {
                best = new Router.Route(new ArrayList<>(), 0, 0, 0);
                bestCost = 0;
            } else if (!targets.isEmpty()) {
                best = routeFrom(c, targets, siteId, rp);
                if (best != null) bestCost = best.cost();
            }
        }
        unstampDrills(c);
        unstampLane(lane);
        if (best == null) return false;
        c.route = best;
        c.press = press;
        return true;
    }

    private Router.Route routeFrom(Candidate c, List<Target> targets, int siteId, Router.Params p) {
        return Router.route(g, c.exitX(), c.exitY(), c.flowDir(), siteId, targets, p);
    }

    private static Router.Params copyParams(Router.Params p) {
        Router.Params q = new Router.Params();
        q.step = p.step; q.turn = p.turn; q.junction = p.junction; q.bridge = p.bridge;
        q.allowBridge = p.allowBridge; q.allowJunction = p.allowJunction; q.perimeter = p.perimeter;
        q.foreignDrill = p.foreignDrill; q.pure = p.pure; q.maxExpansions = p.maxExpansions;
        return q;
    }

    /** lane tiles ordered from the exit end to the far end. */
    private List<int[]> laneCells(Candidate c) {
        List<int[]> out = new ArrayList<>();
        int from = c.exitHigh ? c.hi : c.lo, step = c.exitHigh ? -1 : 1;
        for (int t = from; t >= c.lo && t <= c.hi; t += step)
            out.add(c.horizontal ? new int[]{t, c.line} : new int[]{c.line, t});
        return out;
    }

    private void stampLane(Candidate c, List<int[]> lane, int siteId) {
        for (int i = 0; i < lane.size(); i++) {
            int[] cell = lane.get(i);
            g.put(cell[0], cell[1], Kind.CONVEYOR, c.flowDir(), siteId);
        }
    }

    private void unstampLane(List<int[]> lane) {
        for (int[] cell : lane) g.put(cell[0], cell[1], Kind.FREE, 0, -1);
    }

    private void stampDrills(Candidate c, int siteId) {
        for (Drill d : c.drills)
            for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++) g.put(d.bx + dx, d.by + dy, Kind.DRILL, 0, siteId);
    }

    private void unstampDrills(Candidate c) {
        for (Drill d : c.drills)
            for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++) g.put(d.bx + dx, d.by + dy, Kind.FREE, 0, -1);
    }

    // ------------------------------------------------------------------ press placement

    /** 2x2 spots touching the core, nearest to (x,y) first. */
    private List<int[]> pressSpots(int x, int y) {
        List<int[]> spots = new ArrayList<>();
        for (int by = g.coreY0 - 2; by <= g.coreY1; by++)
            for (int bx = g.coreX0 - 2; bx <= g.coreX1; bx++) {
                boolean touches = false, clear = true;
                for (int dy = 0; dy < 2 && clear; dy++)
                    for (int dx = 0; dx < 2; dx++) {
                        if (!g.free(bx + dx, by + dy)) { clear = false; break; }
                        if (g.rotTowardCore(bx + dx, by + dy) >= 0) touches = true;
                    }
                if (clear && touches) spots.add(new int[]{bx, by});
            }
        spots.sort(Comparator.comparingInt((int[] s) -> Math.abs(s[0] - x) + Math.abs(s[1] - y)));
        return spots.size() > 4 ? new ArrayList<>(spots.subList(0, 4)) : spots;
    }

    private void stampPress(int[] spot, int siteId, boolean on) {
        for (int dy = 0; dy < 2; dy++)
            for (int dx = 0; dx < 2; dx++)
                if (on) g.put(spot[0] + dx, spot[1] + dy, Kind.PRESS, 0, siteId);
                else g.put(spot[0] + dx, spot[1] + dy, Kind.FREE, 0, -1);
    }

    private List<Target> pressTargets(int[] spot) {
        List<Target> t = new ArrayList<>();
        for (int dy = 0; dy < 2; dy++)
            for (int dx = 0; dx < 2; dx++) {
                int px = spot[0] + dx, py = spot[1] + dy;
                for (int d = 0; d < 4; d++) {
                    int nx = px + Grid.DX[d], ny = py + Grid.DY[d];
                    if (!g.free(nx, ny) || g.rotTowardCore(nx, ny) >= 0) continue;   // keep core ring for belts that end there
                    int toward = (d + 2) % 4;
                    boolean dup = false;
                    for (Target q : t) if (q.x() == nx && q.y() == ny) dup = true;
                    if (!dup) t.add(new Target(nx, ny, toward));
                }
            }
        return t;
    }

    // ------------------------------------------------------------------ selection loop

    /** Plans up to {@code maxSites} sites for {@code items}, best net value first. */
    public List<SiteLayout> plan(List<Res> items) {
        List<List<int[]>> allClusters = new ArrayList<>();
        List<Res> clusterItem = new ArrayList<>();
        for (Res r : items) {
            for (List<int[]> cl : clusters(r)) {
                int[] c0 = cl.get(0);
                int best = Integer.MAX_VALUE;
                for (int[] c : cl) best = Math.min(best, g.coreDistance(c[0], c[1]));
                if (best > cfg.maxCoreDistance) continue;
                allClusters.add(cl);
                clusterItem.add(r);
            }
        }
        // Every wanted resource gets its best site before any resource gets a second one: a map with a huge sand
        // field would otherwise fill all slots with sand and leave the economy without copper, lead or coal.
        java.util.Set<Res> covered = new java.util.HashSet<>();
        java.util.Set<Integer> banned = new java.util.HashSet<>();
        java.util.Map<Res, Integer> perItem = new java.util.HashMap<>();
        while (sites.size() < cfg.maxSites) {
            Candidate winner = null;
            Res winnerItem = null;
            int winnerCluster = -1;
            int siteId = sites.size();
            for (int pass = 0; pass < 2 && winner == null; pass++) {
                for (int ci = 0; ci < allClusters.size(); ci++) {
                    if (banned.contains(ci)) continue;
                    Res item = clusterItem.get(ci);
                    if (perItem.getOrDefault(item, 0) >= cfg.maxPerItem) continue;
                    if (pass == 0 && covered.contains(item)) continue;
                    List<Candidate> cands = candidatesFor(item, allClusters.get(ci));
                    int tried = 0;
                    for (Candidate c : cands) {
                        if (tried >= cfg.topK) break;
                        tried++;
                        if (!routeCandidate(c, item, siteId)) continue;
                        double belts = c.hi - c.lo + 1 + c.route.cells().size() + 12.0 * c.drills.size()
                                + c.route.bridges() * 12 + (c.press != null ? 105 : 0);
                        c.score = value(item, c.rate, c.press != null) - belts;
                        if (winner == null || c.score > winner.score) { winner = c; winnerItem = item; winnerCluster = ci; }
                    }
                }
                if (pass == 0 && (winner == null || winner.score <= 0)) {
                    winner = null;                                   // nothing uncovered is worth a site: all remaining items count as covered
                    for (Res r : clusterItem) covered.add(r);
                }
            }
            if (winner == null || winner.score <= 0) break;
            // commit tentatively; a site the independent validator does not accept is rolled back and its cluster skipped
            Grid snapshot = g.copy();
            List<List<Cell>> beltsBefore = new ArrayList<>();
            for (SiteLayout l : sites) beltsBefore.add(new ArrayList<>(l.belts));
            SiteLayout layout = commit(winner, winnerItem, siteId);
            sites.add(layout);
            if (!LayoutValidator.validate(g, sites).isEmpty()) {
                sites.remove(sites.size() - 1);
                g.restoreFrom(snapshot);
                for (int i = 0; i < sites.size(); i++) { sites.get(i).belts.clear(); sites.get(i).belts.addAll(beltsBefore.get(i)); }
                pureSites.remove(siteId);
                banned.add(winnerCluster);
                continue;
            }
            covered.add(winnerItem);
            perItem.merge(winnerItem, 1, Integer::sum);
        }
        return sites;
    }

    private SiteLayout commit(Candidate c, Res item, int siteId) {
        List<int[]> lane = laneCells(c);
        List<Cell> belts = new ArrayList<>();
        // trunk, downstream-first: route cells run start -> goal, so reverse them
        List<Cell> trunk = c.route.cells();
        for (int i = trunk.size() - 1; i >= 0; i--) belts.add(trunk.get(i));
        int trunkLen = belts.size();
        int firstTrunkDir = -1;
        if (!trunk.isEmpty()) {
            Cell f = trunk.get(0);
            int ex = c.exitX(), ey = c.exitY();
            firstTrunkDir = f.x() > ex ? 0 : f.y() > ey ? 1 : f.x() < ex ? 2 : 3;
            // an input-end bridge sits on the first trunk cell only when it is not the lane exit, so the exit
            // belt simply points at the first trunk tile
        }
        for (int i = 0; i < lane.size(); i++) {
            int[] cell = lane.get(i);
            int rot = c.flowDir();
            if (i == 0) rot = trunk.isEmpty() ? g.rotTowardCore(cell[0], cell[1]) : firstTrunkDir;
            belts.add(new Cell(cell[0], cell[1], rot, Kind.CONVEYOR));
        }
        // stamp the finished structure
        for (Cell b : belts) {
            if (b.kind() == Kind.JUNCTION) {
                int prev = g.owner[g.idx(b.x(), b.y())];
                if (prev >= 0 && prev < sites.size()) sites.get(prev).setKind(b.x(), b.y(), Kind.JUNCTION);
                g.put(b.x(), b.y(), Kind.JUNCTION, b.rot(), siteId);
            } else g.put(b.x(), b.y(), b.kind(), b.rot(), siteId, b.link());
        }
        stampDrills(c, siteId);
        if (c.press != null) { stampPress(c.press, siteId, true); pureSites.add(siteId); }

        // slots in build order: by the first belt index that touches them, richest first
        int[] index = new int[g.w * g.h];
        java.util.Arrays.fill(index, -1);
        for (int i = 0; i < belts.size(); i++) index[g.idx(belts.get(i).x(), belts.get(i).y())] = i;
        List<SiteLayout.Slot> slots = new ArrayList<>();
        for (Drill d : c.drills) {
            int need = Integer.MAX_VALUE;
            for (int dy = -1; dy <= 2; dy++)
                for (int dx = -1; dx <= 2; dx++) {
                    boolean edge = (dx == -1 || dx == 2) != (dy == -1 || dy == 2);      // 4-neighbour ring, no corners
                    if (!edge) continue;
                    int x = d.bx + dx, y = d.by + dy;
                    if (!g.in(x, y)) continue;
                    int bi = index[g.idx(x, y)];
                    if (bi >= trunkLen) need = Math.min(need, bi + 1);                 // adjacent lane tile
                }
            slots.add(new SiteLayout.Slot(d.bx, d.by, d.ore, need));
        }
        slots.sort(Comparator.comparingInt(SiteLayout.Slot::beltsNeeded).thenComparingInt(s -> -s.ore()));
        return new SiteLayout(siteId, item, belts, slots, c.press, trunkLen);
    }
}
