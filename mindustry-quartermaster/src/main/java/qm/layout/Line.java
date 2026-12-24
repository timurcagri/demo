package qm.layout;

import qm.model.*;

import java.util.*;
import java.util.function.*;

/**
 * One belt line: a chain of tiles from its first tile to a sink. The sink is the core, a demand tile or a tile of another line.
 * The course of a line never changes, which lets the layout search recombine lines freely.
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
    /** Stable id of the demand served by this line, or -1. */
    public int demand = -1;
    /** Items per second that can be put on the line, if that is less than what a belt can carry. */
    public double limit = Double.POSITIVE_INFINITY;
    /** Number of leading tiles where drills may add to a dedicated line. */
    public int open = Integer.MAX_VALUE;

    public Line(int[] tiles, byte[] dirs, byte[] roles, int join){
        this.tiles = tiles;
        this.dirs = dirs;
        this.roles = roles;
        this.join = join;
    }

    /** The part that begins with a tile, or null if nothing is left. */
    public Line from(int k){
        while(k < tiles.length && roles[k] == BRIDGE_OUT) k++;
        if(k >= tiles.length) return null;
        Line l = new Line(Arrays.copyOfRange(tiles, k, tiles.length), Arrays.copyOfRange(dirs, k, tiles.length), Arrays.copyOfRange(roles, k, tiles.length), join);
        l.only = only;
        l.demand = demand;
        l.limit = limit;
        return l;
    }

    /** Copy with its own limits. */
    public Line copy(){
        return copy(t -> t);
    }

    /** Copy for another numbering of the tiles. */
    public Line copy(IntUnaryOperator to){
        Line l = new Line(Arrays.stream(tiles).map(to).toArray(), dirs, roles, join < 0 ? join : to.applyAsInt(join));
        l.only = only;
        l.demand = demand;
        l.limit = limit;
        l.open = open;
        return l;
    }

    public int length(){
        return tiles.length;
    }

    /**
     * Whether everything on the line goes its way once: it passes no tile twice, the one that it ends in included, and does not come
     * back beside the end of one of its bridges, which hands items to every belt around it.
     *
     * @param w width of the grid
     */
    public boolean isSimple(int w){
        for(int i = 0; i < tiles.length; i++){
            if(tiles[i] == join) return false;
            for(int k = i + 1; k < tiles.length; k++) if(tiles[k] == tiles[i]) return false;
            for(int k = 0; k < tiles.length && roles[i] == BRIDGE_OUT; k++){
                if(k >= i - 1 && k <= i + 1 || roles[k] == BRIDGE_OUT) continue;
                int dx = tiles[k] % w - tiles[i] % w, dy = tiles[k] / w - tiles[i] / w;
                if(Math.abs(dx) + Math.abs(dy) == 1 && dirs[k] != Dir.opposite(Dir.of(dx, dy))) return false;
            }
        }
        return true;
    }
}
