package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;

/** Everything that a plan depends on, copied from the game so that planning can happen on other threads. */
public final class Problem{
    public Catalog cat;
    public Grid grid;
    public Catalog.Core core;
    /** Capacity of the core per item, including linked storage. */
    public int capacity;
    public double[] stock;
    /** Items per second from sources outside the plan, such as buildings of the player. */
    public double[] otherIncome;
    /** Stock that must not be spent. */
    public double[] reserve;
    /** Prices set by the player, NaN where the planner derives them; may be null. */
    public double[] fixedPrices;
    /** Tile per item that is kept free for mining by hand, or -1 where the unit cannot mine the item. */
    public int[] handTile;
    public List<Demand> demands = new ArrayList<>();
    /** What the agent has built before and still stands, and the belt lines among it. */
    public Standing standing;
    public List<Line> lines = new ArrayList<>();
    /** Lines and drills of the current plan that have not been built yet: a place to start the search from. */
    public List<Line> plannedLines = new ArrayList<>();
    public List<Placement> plannedDrills = new ArrayList<>();
    /** For drills of the current plan, by the tile of their lower left corner: the belt tile that each of them serves. */
    public Map<Integer, Integer> feeds = new HashMap<>();
    /** Seconds that the planner looks ahead. */
    public double horizon = 600;
    /** Weight of early against late results: the discount over the whole horizon. */
    public double impatience = 0.7;

    public boolean[] byHand(){
        boolean[] out = new boolean[handTile.length];
        for(int i = 0; i < out.length; i++) out[i] = handTile[i] != -1;
        return out;
    }

    /** Usable ore tiles per item. */
    public int[] oreTiles(){
        int[] out = new int[cat.itemCount()];
        for(int t = 0; t < grid.w * grid.h; t++) if(grid.free[t] && grid.zone[t] && grid.ore[t] >= 0) out[grid.ore[t]]++;
        return out;
    }
}
