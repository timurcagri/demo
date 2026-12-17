package econ.layout;

import econ.model.Res;

/**
 * Engine-independent tile map. Coordinates follow Mindustry: x to the right, y up, rotation 0 = +x,
 * 1 = +y, 2 = -x, 3 = -y. The engine adapter fills {@link #drop} and {@link #buildable}; the layout
 * and router write planned structures into {@link #kind}/{@link #rot}/{@link #owner}.
 */
public final class Grid {
    public static final int[] DX = {1, 0, -1, 0};
    public static final int[] DY = {0, 1, 0, -1};

    public enum Kind { FREE, CONVEYOR, JUNCTION, BRIDGE, DRILL, CORE, PRESS, BLOCKED }

    public final int w, h;
    /** item a drill would mine on this tile (ore overlay, else floor drop) as Res ordinal + 1, or 0. */
    public final byte[] drop;
    /** terrain permits building (not wall, deep water, void...). */
    public final boolean[] buildable;
    public final Kind[] kind;
    public final byte[] rot;
    /** for a bridge input end: tiles to its output end (2..4); 0 otherwise. */
    public final byte[] link;
    /** planned site that owns the tile, -1 for none. */
    public final int[] owner;

    // core rectangle, inclusive-exclusive
    public int coreX0, coreY0, coreX1, coreY1;

    public Grid(int w, int h) {
        this.w = w;
        this.h = h;
        drop = new byte[w * h];
        buildable = new boolean[w * h];
        kind = new Kind[w * h];
        rot = new byte[w * h];
        link = new byte[w * h];
        owner = new int[w * h];
        java.util.Arrays.fill(kind, Kind.FREE);
        java.util.Arrays.fill(owner, -1);
    }

    public int idx(int x, int y) { return y * w + x; }
    public boolean in(int x, int y) { return x >= 0 && y >= 0 && x < w && y < h; }

    /** terrain allows building and nothing is planned or built there. */
    public boolean free(int x, int y) {
        return in(x, y) && buildable[idx(x, y)] && kind[idx(x, y)] == Kind.FREE;
    }

    public Res dropAt(int x, int y) {
        int d = drop[idx(x, y)];
        return d == 0 ? null : Res.values()[d - 1];
    }

    public void setCore(int x0, int y0, int size) {
        coreX0 = x0; coreY0 = y0; coreX1 = x0 + size; coreY1 = y0 + size;
        for (int y = y0; y < y0 + size; y++)
            for (int x = x0; x < x0 + size; x++) {
                kind[idx(x, y)] = Kind.CORE;
                buildable[idx(x, y)] = false;
            }
    }

    public boolean isCore(int x, int y) { return x >= coreX0 && x < coreX1 && y >= coreY0 && y < coreY1; }

    /** distance in tiles from (x,y) to the core rectangle (Chebyshev-free Manhattan to the nearest core tile). */
    public int coreDistance(int x, int y) {
        int dx = Math.max(Math.max(coreX0 - x, 0), x - (coreX1 - 1));
        int dy = Math.max(Math.max(coreY0 - y, 0), y - (coreY1 - 1));
        return dx + dy;
    }

    /** Rotation that makes a conveyor at (x,y) face the core, or -1 if (x,y) is not edge-adjacent to it. */
    public int rotTowardCore(int x, int y) {
        for (int d = 0; d < 4; d++) if (isCore(x + DX[d], y + DY[d])) return d;
        return -1;
    }

    /** All free tiles edge-adjacent to the core (the shard has 12). */
    public java.util.List<int[]> perimeter() {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        for (int y = coreY0 - 1; y <= coreY1; y++)
            for (int x = coreX0 - 1; x <= coreX1; x++) {
                if (isCore(x, y) || !in(x, y)) continue;
                if (rotTowardCore(x, y) >= 0) out.add(new int[]{x, y});
            }
        return out;
    }

    public void put(int x, int y, Kind k, int rotation, int site) { put(x, y, k, rotation, site, 0); }

    public void put(int x, int y, Kind k, int rotation, int site, int linkLen) {
        int i = idx(x, y);
        kind[i] = k;
        rot[i] = (byte) rotation;
        owner[i] = site;
        link[i] = (byte) linkLen;
    }

    /** Puts the mutable planning state (what is built where) back to that of {@code o}, a {@link #copy()} of this grid taken earlier. */
    public void restoreFrom(Grid o) {
        System.arraycopy(o.kind, 0, kind, 0, kind.length);
        System.arraycopy(o.rot, 0, rot, 0, rot.length);
        System.arraycopy(o.link, 0, link, 0, link.length);
        System.arraycopy(o.owner, 0, owner, 0, owner.length);
    }

    public Grid copy() {
        Grid g = new Grid(w, h);
        System.arraycopy(drop, 0, g.drop, 0, drop.length);
        System.arraycopy(buildable, 0, g.buildable, 0, buildable.length);
        System.arraycopy(kind, 0, g.kind, 0, kind.length);
        System.arraycopy(rot, 0, g.rot, 0, rot.length);
        System.arraycopy(link, 0, g.link, 0, link.length);
        System.arraycopy(owner, 0, g.owner, 0, owner.length);
        g.coreX0 = coreX0; g.coreY0 = coreY0; g.coreX1 = coreX1; g.coreY1 = coreY1;
        return g;
    }
}
