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

    /** The same blueprint for a problem that has changed in details, such as stock or prices. */
    Plan rebase(Problem p, double[] price){
        Plan r = new Plan();
        r.problem = p;
        r.bp = bp;
        r.price = price;
        return r;
    }

    /** A simulator set up for this plan. */
    public Economy economy(Economy.Start from){
        return new Economy(bp, from, price, Planner.SURPLUS, problem.horizon, problem.impatience / problem.horizon);
    }
}
