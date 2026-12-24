package qm.plan;

import qm.model.*;

/** One block of a blueprint: what stands where. Coordinates are local to the grid and refer to the lower left corner. */
public final class Placement{
    public static final int NO_CONFIG = 0, ITEM = 1, LINK = 2;

    public final Catalog.Block block;
    public final int x, y, rotation;
    public final int configKind;
    /** Item id, or the x offset of a link. */
    public final int configA;
    /** The y offset of a link. */
    public final int configB;
    /** For the junction where two belts cross: the belt in the direction of the rotation that does as well while the other one is not there. */
    public final Catalog.Belt alone;

    public Placement(Catalog.Block block, int x, int y, int rotation, int configKind, int configA, int configB){
        this(block, x, y, rotation, configKind, configA, configB, null);
    }

    private Placement(Catalog.Block block, int x, int y, int rotation, int configKind, int configA, int configB, Catalog.Belt alone){
        this.block = block;
        this.x = x;
        this.y = y;
        this.rotation = rotation;
        this.configKind = configKind;
        this.configA = configA;
        this.configB = configB;
        this.alone = alone;
    }

    public Placement(Catalog.Block block, int x, int y, int rotation){
        this(block, x, y, rotation, NO_CONFIG, 0, 0);
    }

    public static Placement item(Catalog.Block block, int x, int y, int item){
        return new Placement(block, x, y, 0, ITEM, item, 0);
    }

    public static Placement link(Catalog.Block block, int x, int y, int rotation, int dx, int dy){
        return new Placement(block, x, y, rotation, LINK, dx, dy);
    }

    public static Placement crossing(Catalog.Block junction, int x, int y, int rotation, Catalog.Belt alone){
        return new Placement(junction, x, y, rotation, NO_CONFIG, 0, 0, alone);
    }

    /** The same block at another position. */
    public Placement shift(int dx, int dy){
        return dx == 0 && dy == 0 ? this : new Placement(block, x + dx, y + dy, rotation, configKind, configA, configB, alone);
    }

    /** Whether the other one is the same block at the same position with the same settings. */
    public boolean same(Placement o){
        return o != null && o.block == block && o.x == x && o.y == y && o.rotation == rotation && o.configKind == configKind && o.configA == configA && o.configB == configB;
    }

    @Override
    public String toString(){
        return block.name + "@" + x + "," + y;
    }
}
