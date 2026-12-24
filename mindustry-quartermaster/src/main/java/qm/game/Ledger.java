package qm.game;

import java.util.*;
import java.util.stream.*;

/**
 * Finds out what arrives in the core for reasons that the agent does not know about, for example from drills and units of the
 * player. There are two ways to tell. The game counts what buildings deliver, for one team; that works at any time, but leaves out
 * what units bring. And the stock changes, which includes everything, but the builder takes from it as well, so that this only works
 * while nothing is being built. Neither sees more than there is, hence the larger one counts. Units bring items in bursts, so it
 * takes the average over some time, and a single event must not matter, so the extremes are left out.
 */
final class Ledger{
    /** Ticks per window, and ticks after the end of building until everything has reached its final speed. */
    private static final int WINDOW = 480, SETTLING = 900;
    /** Number of windows that are remembered. */
    private static final int KEPT = 12;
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

    /** What others have brought per second in a window, by the count of the game and by the stock; NaN where that is unknown. */
    private record Window(double[] counted, double[] seen){}

    private final Deque<Window> windows = new ArrayDeque<>();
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

    private Window compare(Page a, Page b){
        int n = a.stock.length;
        Window w = new Window(new double[n], new double[n]);
        double perSecond = 60.0 / age;
        for(int i = 0; i < n; i++){
            boolean counted = a.delivered != null && b.delivered != null, seen = quiet >= SETTLING + age && a.free[i] && b.free[i];
            //what has just been built takes a while to deliver
            w.counted[i] = counted ? (b.delivered[i] - a.delivered[i]) * perSecond - Math.max(a.delivery[i], b.delivery[i]) : Double.NaN;
            w.seen[i] = seen ? (b.stock[i] - a.stock[i]) * perSecond - a.gain[i] : Double.NaN;
        }
        return w;
    }

    /**
     * Items per second that others bring.
     *
     * @param delivery what the agent's own buildings deliver
     */
    double[] others(double[] delivery){
        double[] r = new double[delivery.length];
        for(int i = 0; i < r.length; i++){
            int item = i;
            double most = Math.max(typical(windows.stream().mapToDouble(w -> w.counted[item])), typical(windows.stream().mapToDouble(w -> w.seen[item])));
            if(most > TOLERANCE + SHARE * delivery[i]) r[i] = most;
        }
        return r;
    }

    /** Average without the extremes; as long as there are only a few values, something in the middle. */
    private static double typical(DoubleStream values){
        double[] v = values.filter(x -> !Double.isNaN(x)).sorted().toArray();
        if(v.length < 2) return 0;
        if(v.length < 5) return v[(v.length - 1) / 2];
        int cut = Math.max(1, v.length / 6);
        return Arrays.stream(v, cut, v.length - cut).average().orElse(0);
    }
}
