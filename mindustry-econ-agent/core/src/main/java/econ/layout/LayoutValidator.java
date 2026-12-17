package econ.layout;

import econ.layout.Grid.Kind;

import java.util.ArrayList;
import java.util.List;

/**
 * Independent check of a planned layout. It walks every drill's output tile by tile using Mindustry's
 * acceptance rules (a conveyor takes items from behind and the sides but not from its front; a junction
 * passes items straight through; a bridge input teleports them to its linked output) and reports any
 * drill whose items would not end up in the core. It deliberately shares no code with the router.
 */
public final class LayoutValidator {
    private LayoutValidator() {}

    public enum Outcome { CORE, PRESS, DEAD_END, LOOP, MIXED_IN }

    /** Returns human-readable problems; empty means the layout delivers everything. */
    public static List<String> validate(Grid g, List<SiteLayout> sites) {
        List<String> problems = new ArrayList<>();
        for (SiteLayout s : sites) {
            for (SiteLayout.Slot slot : s.slots) {
                Outcome o = outcomeOfDrill(g, s.id, slot.bx(), slot.by());
                boolean wantPress = s.press != null;
                if (wantPress ? o != Outcome.PRESS : o != Outcome.CORE)
                    problems.add("site " + s.id + " drill (" + slot.bx() + "," + slot.by() + ") -> " + o);
            }
            if (s.press != null && !touchesCore(g, s.press)) problems.add("site " + s.id + " press does not touch the core");
        }
        // no tile may belong to two structures: checked implicitly by the single-owner grid, but verify drills stay inside
        return problems;
    }

    private static boolean touchesCore(Grid g, int[] press) {
        for (int dy = 0; dy < 2; dy++)
            for (int dx = 0; dx < 2; dx++)
                if (g.rotTowardCore(press[0] + dx, press[1] + dy) >= 0) return true;
        return false;
    }

    /** Where the items of the drill with bottom-left (bx,by) end up. */
    static Outcome outcomeOfDrill(Grid g, int site, int bx, int by) {
        Outcome best = Outcome.DEAD_END;
        for (int dy = -1; dy <= 2; dy++)
            for (int dx = -1; dx <= 2; dx++) {
                if ((dx == -1 || dx == 2) == (dy == -1 || dy == 2)) continue;
                int x = bx + dx, y = by + dy;
                if (!g.in(x, y)) continue;
                int i = g.idx(x, y);
                if (g.owner[i] != site || g.kind[i] != Kind.CONVEYOR) continue;
                int r = g.rot[i];
                if (x + Grid.DX[r] >= bx && x + Grid.DX[r] < bx + 2 && y + Grid.DY[r] >= by && y + Grid.DY[r] < by + 2) continue; // faces the drill
                Outcome o = trace(g, x, y, r, site);
                if (o == Outcome.CORE || o == Outcome.PRESS) return o;
                best = o;
            }
        return best;
    }

    /** Follow an item sitting on the conveyor at (x,y) travelling in direction {@code d}. */
    static Outcome trace(Grid g, int x, int y, int d, int site) {
        int guard = 0;
        while (guard++ < 4000) {
            int i = g.idx(x, y);
            Kind k = g.kind[i];
            if (k == Kind.CONVEYOR) d = g.rot[i];
            else if (k == Kind.BRIDGE && g.link[i] > 0) {
                int r = g.rot[i];
                int qx = x + Grid.DX[r] * g.link[i], qy = y + Grid.DY[r] * g.link[i];
                if (!g.in(qx, qy) || g.kind[g.idx(qx, qy)] != Kind.BRIDGE) return Outcome.DEAD_END;
                x = qx; y = qy; i = g.idx(x, y);
                if (g.link[i] > 0) continue;                       // relay: jump again
                // bridge output dumps into any acceptor except backwards
                Outcome o = dumpFrom(g, x, y, (r + 2) % 4, site);
                return o == null ? Outcome.DEAD_END : o;
            }
            int nx = x + Grid.DX[d], ny = y + Grid.DY[d];
            if (!g.in(nx, ny)) return Outcome.DEAD_END;
            int ni = g.idx(nx, ny);
            switch (g.kind[ni]) {
                case CORE -> { return Outcome.CORE; }
                case PRESS -> { return g.owner[ni] == site ? Outcome.PRESS : Outcome.MIXED_IN; }
                case CONVEYOR -> {
                    int nr = g.rot[ni];
                    if (nx + Grid.DX[nr] == x && ny + Grid.DY[nr] == y) return Outcome.DEAD_END;   // faces us: refuses
                    x = nx; y = ny;
                }
                case JUNCTION -> {                                 // passes straight through
                    int jx = nx, jy = ny;
                    int hops = 0;
                    while (hops++ < 8 && g.in(jx, jy) && g.kind[g.idx(jx, jy)] == Kind.JUNCTION) { jx += Grid.DX[d]; jy += Grid.DY[d]; }
                    if (!g.in(jx, jy)) return Outcome.DEAD_END;
                    Kind after = g.kind[g.idx(jx, jy)];
                    if (after == Kind.CORE) return Outcome.CORE;
                    if (after == Kind.PRESS) return g.owner[g.idx(jx, jy)] == site ? Outcome.PRESS : Outcome.MIXED_IN;
                    if (after != Kind.CONVEYOR && after != Kind.BRIDGE) return Outcome.DEAD_END;
                    int ar = g.rot[g.idx(jx, jy)];
                    if (after == Kind.CONVEYOR && jx + Grid.DX[ar] == jx - Grid.DX[d] && jy + Grid.DY[ar] == jy - Grid.DY[d])
                        return Outcome.DEAD_END;
                    x = jx; y = jy;
                }
                case BRIDGE -> { x = nx; y = ny; if (g.link[ni] == 0) return Outcome.DEAD_END; }
                default -> { return Outcome.DEAD_END; }
            }
        }
        return Outcome.LOOP;
    }

    /** A bridge output at (x,y) dumps into any adjacent acceptor except toward {@code back}. */
    private static Outcome dumpFrom(Grid g, int x, int y, int back, int site) {
        Outcome fallback = null;
        for (int d = 0; d < 4; d++) {
            if (d == back) continue;
            int nx = x + Grid.DX[d], ny = y + Grid.DY[d];
            if (!g.in(nx, ny)) continue;
            int ni = g.idx(nx, ny);
            switch (g.kind[ni]) {
                case CORE -> { return Outcome.CORE; }
                case PRESS -> { if (g.owner[ni] == site) return Outcome.PRESS; }
                case CONVEYOR -> {
                    int nr = g.rot[ni];
                    if (nx + Grid.DX[nr] == x && ny + Grid.DY[nr] == y) continue;
                    if (g.owner[ni] != site) continue;
                    Outcome o = trace(g, nx, ny, nr, site);
                    if (o == Outcome.CORE || o == Outcome.PRESS) return o;
                    fallback = o;
                }
                default -> { }
            }
        }
        return fallback;
    }
}
