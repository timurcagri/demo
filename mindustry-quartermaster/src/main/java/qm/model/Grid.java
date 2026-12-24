package qm.model;

/**
 * Snapshot of the part of the map that matters for planning: the bounding box of the allowed zone and the core. All planner
 * coordinates are local to this box; {@link #offX}/{@link #offY} convert back to world tiles.
 */
public final class Grid{
    public final int w, h, offX, offY;
    /** Item that a ground drill gets from the tile, or -1. */
    public final short[] ore;
    /** Terrain allows construction and no foreign building stands here. */
    public final boolean[] free;
    /** Player allowed the agent to build here. */
    public final boolean[] zone;
    /** What a pump gets on the tile, relative to shallow water; 0 where there is no water or where nothing can stand on it. */
    public final float[] water;
    /** Tiles of buildings of the player that hand items to whatever is beside them. */
    public final boolean[] emits;
    /** Tiles of buildings of the player that take items from whatever is beside them. */
    public final boolean[] accepts;
    /** Tiles that a conveyor of the player leads to. */
    public final boolean[] fed;
    /** Per tile * 4 + direction: the next tile in that direction, or -1. */
    public final int[] next;
    /** Lower left corner and size of the core. */
    public int coreX, coreY, coreSize;

    public Grid(int w, int h, int offX, int offY){
        this.w = w;
        this.h = h;
        this.offX = offX;
        this.offY = offY;
        ore = new short[w * h];
        java.util.Arrays.fill(ore, (short)-1);
        free = new boolean[w * h];
        zone = new boolean[w * h];
        water = new float[w * h];
        emits = new boolean[w * h];
        accepts = new boolean[w * h];
        fed = new boolean[w * h];
        next = new int[w * h * 4];
        for(int k = 0; k < next.length; k++){
            int x = (k >> 2) % w + Dir.DX[k & 3], y = (k >> 2) / w + Dir.DY[k & 3];
            next[k] = in(x, y) ? idx(x, y) : -1;
        }
    }

    public int idx(int x, int y){
        return x + y * w;
    }

    public boolean in(int x, int y){
        return x >= 0 && y >= 0 && x < w && y < h;
    }

    public boolean usable(int x, int y){
        return in(x, y) && free[x + y * w] && zone[x + y * w];
    }

    public boolean isCore(int x, int y){
        return x >= coreX && y >= coreY && x < coreX + coreSize && y < coreY + coreSize;
    }

    /** Whether a building of the player that takes items touches the tile. */
    public boolean besideAcceptor(int x, int y){
        return x > 0 && accepts[idx(x - 1, y)] || x < w - 1 && accepts[idx(x + 1, y)] || y > 0 && accepts[idx(x, y - 1)] || y < h - 1 && accepts[idx(x, y + 1)];
    }

    /** Footprint check for a square block with its lower left corner at (x, y). */
    public boolean usable(int x, int y, int size){
        for(int dy = 0; dy < size; dy++){
            for(int dx = 0; dx < size; dx++){
                if(!usable(x + dx, y + dy)) return false;
            }
        }
        return true;
    }

    /** Chebyshev distance from a tile to the core footprint. */
    public int coreDistance(int x, int y){
        int dx = Math.max(0, Math.max(coreX - x, x - (coreX + coreSize - 1)));
        int dy = Math.max(0, Math.max(coreY - y, y - (coreY + coreSize - 1)));
        return Math.max(dx, dy);
    }
}
