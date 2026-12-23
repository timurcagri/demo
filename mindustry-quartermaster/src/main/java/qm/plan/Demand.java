package qm.plan;

/** A tile that is to be supplied with one item, as the planner sees it. Coordinates are local to the grid of a {@link Problem}. */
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
    /** Directions in which a belt may lead into the building, one bit each. */
    public int entry = 15;
    /** Seconds of the unit's time for each item that it brings by hand, 0 if that is impossible. */
    public double carry;
}
