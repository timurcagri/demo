package qm.plan;

/** A tile that the player wants to be supplied with one item. Coordinates are local to the grid. */
public final class Demand{
    /** Stable identity across plans. */
    public int id;
    public int x, y;
    public int item;
    /** Items per second that the consumer is expected to take. */
    public double rate = 1;
    /** Importance relative to an ordinary demand. */
    public double weight = 1;
    /** Footprint of the building on the tile; size 0 when the tile is empty. */
    public int bx, by, size;

    public Demand copy(){
        Demand d = new Demand();
        d.id = id;
        d.x = x;
        d.y = y;
        d.item = item;
        d.rate = rate;
        d.weight = weight;
        d.bx = bx;
        d.by = by;
        d.size = size;
        return d;
    }
}
