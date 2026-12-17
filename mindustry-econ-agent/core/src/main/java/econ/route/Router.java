package econ.route;

import econ.layout.Grid;
import econ.layout.Grid.Kind;
import econ.model.Catalog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Belt router. A* over (cell, incoming direction), because Mindustry belts are directional and a bridge or
 * junction constrains what may come before and after it.
 *
 * <p>Edges:
 * <ul>
 *   <li><b>step</b> onto a free tile (conveyor);</li>
 *   <li><b>junction jump</b> straight across a perpendicular belt that is mid-segment (the belt tile becomes
 *       a junction, both lines keep flowing);</li>
 *   <li><b>bridge jump</b> of 2..{@link Catalog#BRIDGE_RANGE} tiles over anything (walls, water, buildings) to
 *       a free tile.</li>
 * </ul>
 * Costs are in "tile equivalents" so a bridge only wins when the detour it avoids is longer than its price.
 */
public final class Router {

    /** {@code link} is the jump length for a bridge input end (2..4), 0 for everything else. */
    public record Cell(int x, int y, int rot, Kind kind, int link) {
        public Cell(int x, int y, int rot, Kind kind) { this(x, y, rot, kind, 0); }
    }

    /** {@code cells} runs from the first tile after the start to the target tile inclusive. */
    public record Route(List<Cell> cells, double cost, int bridges, int junctions) {}

    /** A goal tile and the rotation its conveyor must have to deliver into the consumer. */
    public record Target(int x, int y, int rot) {}

    public static final class Params {
        public double step = 1.0;
        public double turn = 0.2;
        public double junction = 4.0;
        public double bridge = 14.0;
        public boolean allowBridge = true;
        public boolean allowJunction = true;
        /** extra cost for stepping on a core-adjacent tile that is not the goal (keeps entry slots free). */
        public double perimeter = 6.0;
        /** extra cost per neighbouring foreign drill (it would dump into the belt). */
        public double foreignDrill = 3.0;
        /** if true, foreign drills next to the belt are forbidden (belts that feed crafters must stay pure). */
        public boolean pure = false;
        /** hard cap on search effort. */
        public int maxExpansions = 400_000;
    }

    private static final int NONE = 4;

    public static Route route(Grid g, int sx, int sy, int startDir, int owner, List<Target> targets, Params p) {
        int w = g.w, h = g.h, states = w * h * 5;
        double[] dist = new double[states];
        int[] prev = new int[states];
        byte[] via = new byte[states];          // 0 step, 1 junction jump, 2 bridge jump
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        Arrays.fill(prev, -1);
        boolean[] done = new boolean[states];

        int[] tIndex = new int[w * h];
        Arrays.fill(tIndex, -1);
        for (int i = 0; i < targets.size(); i++) tIndex[g.idx(targets.get(i).x(), targets.get(i).y())] = i;

        Heap heap = new Heap();
        int start = (g.idx(sx, sy)) * 5 + (startDir < 0 ? NONE : startDir);
        dist[start] = 0;
        heap.push(heuristic(sx, sy, targets), start);
        int expansions = 0, goalState = -1;

        while (!heap.isEmpty()) {
            int cur = heap.pop();
            if (done[cur]) continue;
            done[cur] = true;
            if (++expansions > p.maxExpansions) break;
            int cell = cur / 5, din = cur % 5;
            int x = cell % w, y = cell / w;
            if (cur != start && tIndex[cell] >= 0) { goalState = cur; break; }

            for (int d = 0; d < 4; d++) {
                if (din != NONE && d == (din + 2) % 4) continue;                  // no U-turns
                double turn = (din != NONE && d != din) ? p.turn : 0;
                int nx = x + Grid.DX[d], ny = y + Grid.DY[d];
                if (!g.in(nx, ny)) continue;

                // plain step
                if (g.free(nx, ny)) {
                    double c = stepCost(g, nx, ny, d, owner, tIndex, p);
                    if (c >= 0) relax(cur, g.idx(nx, ny) * 5 + d, dist[cur] + c + turn, (byte) 0, dist, prev, via, heap, nx, ny, targets);
                } else if (p.allowJunction && canCross(g, nx, ny, d)) {
                    int wx = nx + Grid.DX[d], wy = ny + Grid.DY[d];
                    if (g.free(wx, wy)) {
                        double c = stepCost(g, wx, wy, d, owner, tIndex, p);
                        if (c >= 0)
                            relax(cur, g.idx(wx, wy) * 5 + d, dist[cur] + c + p.step + p.junction + turn, (byte) 1, dist, prev, via, heap, wx, wy, targets);
                    }
                }

                // bridge: current tile becomes the input end
                if (p.allowBridge && cur != start && g.kind[cell] == Kind.FREE) {
                    for (int len = 2; len <= Catalog.BRIDGE_RANGE; len++) {
                        int bx = x + Grid.DX[d] * len, by = y + Grid.DY[d] * len;
                        if (!g.in(bx, by)) break;
                        if (!g.free(bx, by)) continue;
                        double c = stepCost(g, bx, by, d, owner, tIndex, p);
                        if (c < 0) continue;
                        // a bridge end must not sit directly in front of the goal's approach in a way that loops back
                        relax(cur, g.idx(bx, by) * 5 + d, dist[cur] + p.bridge + c + turn, (byte) 2, dist, prev, via, heap, bx, by, targets);
                    }
                }
            }
        }
        if (goalState < 0) return null;
        return reconstruct(g, goalState, start, prev, via, targets, tIndex, dist);
    }

    private static void relax(int from, int to, double nd, byte how, double[] dist, int[] prev, byte[] via, Heap heap,
                              int x, int y, List<Target> targets) {
        if (nd < dist[to]) {
            dist[to] = nd;
            prev[to] = from;
            via[to] = how;
            heap.push(nd + heuristic(x, y, targets), to);
        }
    }

    private static double heuristic(int x, int y, List<Target> targets) {
        int best = Integer.MAX_VALUE;
        for (Target t : targets) best = Math.min(best, Math.abs(t.x() - x) + Math.abs(t.y() - y));
        return best;
    }

    /** cost of occupying (x,y) with a belt heading {@code d}, or -1 if forbidden. */
    private static double stepCost(Grid g, int x, int y, int d, int owner, int[] tIndex, Params p) {
        double c = p.step;
        boolean isGoal = tIndex[g.idx(x, y)] >= 0;
        if (!isGoal && g.rotTowardCore(x, y) >= 0) c += p.perimeter;
        for (int k = 0; k < 4; k++) {
            int ax = x + Grid.DX[k], ay = y + Grid.DY[k];
            if (!g.in(ax, ay)) continue;
            int ai = g.idx(ax, ay);
            Kind kd = g.kind[ai];
            if (kd == Kind.DRILL && g.owner[ai] != owner) {
                if (p.pure) return -1;
                c += p.foreignDrill;
            }
            // a foreign belt pointing at this tile would inject items into our line
            if ((kd == Kind.CONVEYOR || kd == Kind.BRIDGE) && g.owner[ai] != owner) {
                int r = g.rot[ai];
                if (ax + Grid.DX[r] == x && ay + Grid.DY[r] == y) return -1;
            }
        }
        return c;
    }

    /** A perpendicular, mid-segment belt tile that may be swapped for a junction. */
    static boolean canCross(Grid g, int x, int y, int d) {
        int i = g.idx(x, y);
        if (g.kind[i] != Kind.CONVEYOR) return false;
        int r = g.rot[i];
        if (r % 2 == d % 2) return false;                          // must cross perpendicular
        int bx = x - Grid.DX[r], by = y - Grid.DY[r];              // tile behind
        int fx = x + Grid.DX[r], fy = y + Grid.DY[r];              // tile ahead
        if (!g.in(bx, by) || !g.in(fx, fy)) return false;
        Kind bk = g.kind[g.idx(bx, by)], fk = g.kind[g.idx(fx, fy)];
        boolean behindFeeds = (bk == Kind.CONVEYOR && g.rot[g.idx(bx, by)] == r);
        boolean aheadOk = fk == Kind.CONVEYOR || fk == Kind.CORE || fk == Kind.PRESS;
        return behindFeeds && aheadOk;
    }

    private static Route reconstruct(Grid g, int goal, int start, int[] prev, byte[] via, List<Target> targets, int[] tIndex, double[] dist) {
        List<int[]> seq = new ArrayList<>();           // {x, y, code(0 belt,1 junction,3 bridge out), dir, jumpLen}
        int bridges = 0, junctions = 0;
        int s = goal;
        while (s != start) {
            int cell = s / 5, d = s % 5;
            int x = cell % g.w, y = cell / g.w;
            int ps = prev[s];
            if (via[s] == 1) {                         // junction jump: the crossed tile sits before this one
                seq.add(new int[]{x, y, 0, d, 0});
                seq.add(new int[]{x - Grid.DX[d], y - Grid.DY[d], 1, d, 0});
                junctions++;
            } else if (via[s] == 2) {                  // bridge: output end here, input end = previous tile
                int pc = ps / 5;
                int len = Math.abs(x - pc % g.w) + Math.abs(y - pc / g.w);
                seq.add(new int[]{x, y, 3, d, len});
                bridges++;
            } else {
                seq.add(new int[]{x, y, 0, d, 0});
            }
            s = ps;
        }
        Collections.reverse(seq);
        int n = seq.size();
        Kind[] kinds = new Kind[n];
        int[] rots = new int[n];
        int[] links = new int[n];
        for (int i = 0; i < n; i++) {
            int code = seq.get(i)[2];
            kinds[i] = code == 1 ? Kind.JUNCTION : code == 3 ? Kind.BRIDGE : Kind.CONVEYOR;
        }
        for (int i = 0; i < n; i++) {
            int[] c = seq.get(i);
            if (c[2] == 3) {                           // the tile before a bridge output is its input end
                if (i > 0) { kinds[i - 1] = Kind.BRIDGE; links[i - 1] = c[4]; rots[i - 1] = c[3]; }
                rots[i] = c[3];
            }
        }
        for (int i = 0; i < n; i++) {
            int[] c = seq.get(i);
            if (kinds[i] == Kind.JUNCTION) { rots[i] = c[3]; continue; }
            if (kinds[i] == Kind.BRIDGE) continue;     // rotation already set to the link direction
            if (i + 1 < n) {
                int[] nx = seq.get(i + 1);
                rots[i] = dirTo(c[0], c[1], nx[0], nx[1]);
            }
        }
        int[] last = seq.get(n - 1);
        if (kinds[n - 1] == Kind.CONVEYOR) rots[n - 1] = targets.get(tIndex[g.idx(last[0], last[1])]).rot();
        List<Cell> cells = new ArrayList<>(n);
        for (int i = 0; i < n; i++) cells.add(new Cell(seq.get(i)[0], seq.get(i)[1], rots[i], kinds[i], links[i]));
        return new Route(cells, dist[goal], bridges, junctions);
    }

    private static int dirTo(int x, int y, int nx, int ny) {
        if (nx > x) return 0;
        if (ny > y) return 1;
        if (nx < x) return 2;
        return 3;
    }

    /** Minimal binary min-heap of (key, value) with lazy deletion. */
    private static final class Heap {
        double[] k = new double[1024];
        int[] v = new int[1024];
        int n;
        boolean isEmpty() { return n == 0; }
        void push(double key, int val) {
            if (n == k.length) { k = Arrays.copyOf(k, n * 2); v = Arrays.copyOf(v, n * 2); }
            int i = n++;
            while (i > 0) {
                int parent = (i - 1) >> 1;
                if (k[parent] <= key) break;
                k[i] = k[parent]; v[i] = v[parent];
                i = parent;
            }
            k[i] = key; v[i] = val;
        }
        int pop() {
            int top = v[0];
            n--;
            if (n > 0) {
                double key = k[n]; int val = v[n];
                int i = 0;
                while (true) {
                    int c = 2 * i + 1;
                    if (c >= n) break;
                    if (c + 1 < n && k[c + 1] < k[c]) c++;
                    if (k[c] >= key) break;
                    k[i] = k[c]; v[i] = v[c];
                    i = c;
                }
                k[i] = key; v[i] = val;
            }
            return top;
        }
    }
}
