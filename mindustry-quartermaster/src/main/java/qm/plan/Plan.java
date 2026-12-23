package qm.plan;

import java.util.*;

/** Result of planning: a blueprint and the order in which to realize it. */
public final class Plan{
    public Problem problem;
    public Blueprint bp;
    public Economy.Start start;
    public double[] price;
    public int[] seq;
    /** The schedule with concrete objects and predicted times. */
    public List<Economy.Step> steps = new ArrayList<>();
    public double value;
    public int evaluations;

    /** A simulator set up for this plan. */
    public Economy economy(Economy.Start from){
        return new Economy(bp, from, price, Planner.SURPLUS, problem.horizon, problem.impatience / problem.horizon);
    }
}
