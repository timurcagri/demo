package qm.game;

import java.util.*;

/**
 * Finds out what arrives in the core for reasons that the agent does not know about, for example from drills and units of the
 * player. There are two ways to tell. The game counts what buildings deliver, for one team; that works at any time. And the stock
 * changes, which includes what units bring, but the builder takes from it as well, so that this only works while nothing is being
 * built. Either may miss something, but neither sees more than there is, hence the larger one counts; and the median over some time,
 * so that a single event does not matter.
 */
final class Ledger{
    /** Ticks per window, and ticks after the end of building until everything has reached its final speed. */
    private static final int WINDOW = 480, SETTLING = 900;
    /** Number of windows that are remembered. */
    private static final int KEPT = 9;
    /** Differences below this many items per second, plus a share of what the agent's buildings deliver, are errors of the model. */
    private static final double TOLERANCE = 0.15, SHARE = 0.06;

    /** What is known at a point in time, per item. */
    static final class Page{
        /** What is in the core, not counting what the agent's unit has brought or taken; and whether that can go up and down freely. */
        double[] stock;
        boolean[] free;
        /** Number of items that buildings have delivered so far, or null if nobody counts them. */
        double[] delivered;
        /** Items per second: how the stock should change, and what should be delivered, by what the agent has built. */
        double[] gain, delivery;
    }

    private final Deque<double[]> windows = new ArrayDeque<>();
    private Page last;
    private int age, quiet;

    /**
     * One tick.
     *
     * @param busy whether something is being built
     * @return whether a new page is needed
     */
    boolean tick(boolean busy){
        quiet = busy ? 0 : quiet + 1;
        return ++age >= WINDOW || last == null;
    }

    /** Begins a new window. The page may be null, if there is no telling at present what the agent's buildings do. */
    void turn(Page now){
        if(last != null && now != null) windows.addLast(compare(last, now));
        if(windows.size() > KEPT) windows.removeFirst();
        last = now;
        age = 0;
    }

    private double[] compare(Page a, Page b){
        double[] r = new double[a.stock.length];
        double perSecond = 60.0 / age;
        for(int i = 0; i < r.length; i++){
            r[i] = Double.NEGATIVE_INFINITY;
            //what has just been built takes a while to deliver
            if(a.delivered != null && b.delivered != null) r[i] = (b.delivered[i] - a.delivered[i]) * perSecond - Math.max(a.delivery[i], b.delivery[i]);
            if(quiet >= SETTLING + age && a.free[i] && b.free[i]) r[i] = Math.max(r[i], (b.stock[i] - a.stock[i]) * perSecond - a.gain[i]);
        }
        return r;
    }

    /**
     * Items per second that others bring.
     *
     * @param delivery what the agent's own buildings deliver
     */
    double[] others(double[] delivery){
        double[] r = new double[delivery.length], v = new double[KEPT];
        for(int i = 0; i < r.length; i++){
            int n = 0;
            for(double[] w : windows) if(w[i] != Double.NEGATIVE_INFINITY) v[n++] = w[i];
            if(n < 2) continue;
            Arrays.sort(v, 0, n);
            double median = v[(n - 1) / 2];
            if(median > TOLERANCE + SHARE * delivery[i]) r[i] = median;
        }
        return r;
    }
}
