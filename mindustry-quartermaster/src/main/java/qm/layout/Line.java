package qm.layout;

import java.util.*;

/**
 * One belt line: a chain of tiles from its first tile to a sink. The sink is the core, a demand tile or a tile of another line.
 * Lines are immutable once created, which lets the layout search recombine them freely.
 */
public final class Line{
    /** Roles of a tile within its line. */
    public static final byte BELT = 0, BRIDGE_IN = 1, BRIDGE_OUT = 2;
    /** Values of {@link #join} for lines that do not end in another line. */
    public static final int CORE = -1, DEMAND = -2;

    /** Tiles in flow direction. */
    public final int[] tiles;
    /** Output direction of each tile. */
    public final byte[] dirs;
    public final byte[] roles;
    /** Tile of another line that receives the items, or one of the constants. */
    public final int join;
    /** Sites whose drills feed this line. */
    public final List<Integer> sites = new ArrayList<>();
    /** Item that the line is dedicated to, or -1 for mixed lines. */
    public int only = -1;
    /** Demand served by this line, or -1. */
    public int demand = -1;

    public Line(int[] tiles, byte[] dirs, byte[] roles, int join){
        this.tiles = tiles;
        this.dirs = dirs;
        this.roles = roles;
        this.join = join;
    }

    public int length(){
        return tiles.length;
    }
}
