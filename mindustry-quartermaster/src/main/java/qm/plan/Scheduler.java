package qm.plan;

import qm.model.*;

import java.util.*;

/**
 * Searches for the order in which to realize a blueprint. Reinvestment problems of this kind are NP-hard even with a single
 * resource, so the search combines a constructive heuristic, run with many different weightings of the resources, with simulated
 * annealing over whole schedules. Every candidate is judged by its simulated outcome at the end of the horizon, never by its
 * immediate benefit; that is what lets the search accept sacrifices early on.
 *
 * <p>Several chains start from different schedules and compete in a tournament, because where a chain starts often decides which
 * chain of technologies it discovers.
 */
public final class Scheduler{
    public static final class Result{
        public int[] seq;
        public double value;
        public int evaluations;
        /** Best value of the constructive heuristic alone. */
        public double constructed = Double.NEGATIVE_INFINITY;
    }

    /** One annealing chain. */
    private final class Chain{
        int[] cur = new int[cap + 1], next = new int[cap + 1];
        int[] count = new int[eco.tokens], nextCount = new int[eco.tokens];
        int n;
        double value = Double.NEGATIVE_INFINITY, bestValue = Double.NEGATIVE_INFINITY;
        int[] best = {};

        void start(int[] seq){
            n = 0;
            Arrays.fill(count, 0);
            for(int t : seq) if(n < cap && count[t] < eco.tMax[t]){
                cur[n++] = t;
                count[t]++;
            }
            value = evaluate(cur, n);
            keep();
        }

        void keep(){
            if(value > bestValue + 1e-9){
                bestValue = value;
                best = Arrays.copyOf(cur, n);
            }
        }

        /** Anneals until a point in time or until the evaluations are used up; the temperature falls to zero towards the end. */
        void anneal(double heat, int budget, long until){
            int begin = evaluations;
            long from = clock.now();
            double t0 = Math.abs(bestValue) * heat, progress = 0;
            for(int it = 0; evaluations - begin < budget; it++){
                if((it & 7) == 0){
                    long now = clock.now();
                    if(now >= until) break;
                    progress = Math.max((evaluations - begin) / (double)budget, (now - from) / (double)Math.max(1, until - from));
                }
                System.arraycopy(cur, 0, next, 0, n);
                System.arraycopy(count, 0, nextCount, 0, count.length);
                int nn = move(next, n, nextCount);
                if(nn < 0){
                    clock.spend(TRIAL);
                    continue;
                }
                double v = evaluate(next, nn), temp = t0 * (1 - progress) * (1 - progress);
                if(v >= value || temp > 0 && rng.next() < Math.exp((v - value) / temp)){
                    int[] h = cur;
                    cur = next;
                    next = h;
                    h = count;
                    count = nextCount;
                    nextCount = h;
                    n = nn;
                    value = v;
                    keep();
                }
            }
        }

        void reset(){
            start(best);
        }
    }

    /** Typical nanoseconds per simulation, and per token that is tried for each step of a construction. */
    private static final long EVALUATION = 45_000, TRIAL = 1_000;

    private final Economy eco;
    private final Clock clock;
    private final Rng rng;
    /** Longest possible schedule. */
    private final int cap;
    private int evaluations;

    public Scheduler(Economy eco, long seed, Clock clock){
        this.eco = eco;
        this.clock = clock;
        rng = new Rng(seed);
        int c = 0;
        for(int t = 0; t < eco.tokens; t++) c += eco.tMax[t];
        cap = c;
    }

    private double evaluate(int[] seq, int n){
        evaluations++;
        clock.spend(EVALUATION);
        return eco.simulate(seq, n, null);
    }

    /**
     * @param hint schedule to start from, may be null
     * @param budget number of simulations
     * @param millis time after which the search stops in any case
     */
    public Result optimize(int[] hint, int budget, long millis){
        long begin = clock.now(), total = Math.max(1, millis) * 1000000L, deadline = begin + total;
        Result r = new Result();
        List<Chain> chains = new ArrayList<>();
        if(hint != null){
            Chain c = new Chain();
            c.start(hint);
            chains.add(c);
        }
        int starts = hint == null ? 6 : 2;
        for(int k = 0; k < starts && eco.tokens > 0; k++){
            Chain c = new Chain();
            construct(c, 5, k == 0 && hint == null, begin + total * (k + 1) / (starts * 4));
            r.constructed = Math.max(r.constructed, c.bestValue);
            chains.add(c);
        }
        if(chains.isEmpty()){
            //there is nothing to build
            Chain c = new Chain();
            c.start(new int[0]);
            chains.add(c);
        }
        Comparator<Chain> order = Comparator.comparingDouble(c -> -c.bestValue);
        if(eco.tokens > 0){
            //half of the time to find out which start is promising, the rest for the most promising ones
            long now = clock.now(), left = Math.max(0, deadline - now);
            int spent = evaluations, open = Math.max(0, budget - spent);
            double[] share = {0.45, 0.25, 0.3}, heat = {0.004, 0.003, 0.002};
            for(int round = 0; round < 3; round++){
                chains.sort(order);
                int alive = round == 0 ? chains.size() : round == 1 ? Math.min(2, chains.size()) : 1;
                double before = 0;
                for(int q = 0; q < round; q++) before += share[q];
                for(int k = 0; k < alive; k++){
                    if(round > 0) chains.get(k).reset();
                    long end = now + (long)(left * (before + share[round] * (k + 1) / alive));
                    chains.get(k).anneal(heat[round], Math.max(1, (int)(open * share[round] / alive)), end);
                }
            }
        }
        chains.sort(order);
        r.seq = chains.get(0).best;
        r.value = chains.get(0).bestValue;
        r.evaluations = evaluations;
        return r;
    }

    /**
     * Completes a schedule that has been carried over from a similar blueprint, and improves it a little if it is promising.
     *
     * @param more per token, the number of steps that the other blueprint did not have
     * @param floor value that is needed before any more time is spent
     */
    public Result adapt(int[] hint, int[] more, double floor, long millis){
        long end = clock.now() + millis * 1000000L;
        int n = hint.length;
        int[] seq = Arrays.copyOf(hint, cap), trial = new int[cap], count = new int[eco.tokens], order = new int[eco.tokens];
        for(int t : hint) count[t]++;
        for(int t = 0; t < order.length; t++){
            int o = rng.nextInt(t + 1);
            order[t] = order[o];
            order[o] = t;
        }
        double value = evaluate(seq, n);
        for(int t : order){
            int room = Math.min(more[t], eco.tMax[t] - count[t]), at = -1, len = 0;
            //one or all of them, at different times
            for(int k = 0; k < (room > 1 ? 2 * PLACES : room > 0 ? PLACES : 0); k++){
                int p = n * (k % PLACES) / (PLACES - 1), l = k < PLACES ? 1 : room;
                System.arraycopy(seq, 0, trial, 0, p);
                Arrays.fill(trial, p, p + l, t);
                System.arraycopy(seq, p, trial, p + l, n - p);
                double v = evaluate(trial, n + l);
                if(v <= value) continue;
                value = v;
                at = p;
                len = l;
            }
            if(at == -1) continue;
            System.arraycopy(seq, at, seq, at + len, n - at);
            Arrays.fill(seq, at, at + len, t);
            n += len;
        }
        //these simulations have less in common than those of an annealing chain
        clock.spend(evaluations * EVALUATION * 2);
        Chain c = new Chain();
        c.start(Arrays.copyOf(seq, n));
        if(value > floor && eco.tokens > 0) c.anneal(0.001, Integer.MAX_VALUE, end);
        Result r = new Result();
        r.seq = c.best;
        r.value = c.bestValue;
        r.evaluations = evaluations;
        return r;
    }

    /** Number of points in time that are tried for an additional step. */
    private static final int PLACES = 5;

    /** Starts a chain with the best of several constructed schedules: first from random weights, then around the best weights. */
    private void construct(Chain c, int tries, boolean plain, long deadline){
        double[] w = new double[eco.m + 1], bw = null;
        double best = Double.NEGATIVE_INFINITY;
        int[] seq = {};
        for(int k = 0; k < tries; k++){
            for(int i = 0; i < w.length; i++){
                if(k == 0 && plain) w[i] = 1;
                else if(k < tries / 2 + 1 || bw == null) w[i] = Math.exp(rng.range(-1.4, 1.4));
                else w[i] = bw[i] * Math.exp(rng.range(-0.5, 0.5));
            }
            //demands can be served at once by hand, or after the economy has grown
            if(k > 0 && k < tries / 2 + 1) w[eco.m] = Math.exp(rng.range(-4, 1));
            int[] q = eco.construct(w, cap);
            clock.spend(TRIAL * eco.tokens * (q.length + 1));
            double v = evaluate(q, q.length);
            if(v > best){
                best = v;
                seq = q;
                bw = w.clone();
            }
            if(clock.now() > deadline) break;
        }
        c.start(seq);
    }

    //region moves

    /** Applies a random change to the schedule; returns the new length or -1 if nothing changed. */
    private int move(int[] seq, int n, int[] count){
        double r = rng.next();
        if(r < 0.40 && n > 1){
            //move a run of equal steps, or a part of it, to another place
            int i = rng.nextInt(n), len = 1;
            if(rng.next() < 0.6) while(i + len < n && seq[i + len] == seq[i] && len < 24) len++;
            if(len > 1 && rng.next() < 0.5) len = 1 + rng.nextInt(len);
            int span = rng.next() < 0.5 ? 12 : n;
            int j = Math.max(0, Math.min(n - len, i + rng.nextInt(2 * span + 1) - span));
            if(j == i) return -1;
            int token = seq[i];
            if(j > i) System.arraycopy(seq, i + len, seq, i, j - i);
            else System.arraycopy(seq, j, seq, j + len, i - j);
            for(int k = 0; k < len; k++) seq[j + k] = token;
            return n;
        }
        if(r < 0.53 && n > 1){
            int i = rng.nextInt(n), j = rng.nextInt(n);
            if(seq[i] == seq[j]) return -1;
            int h = seq[i];
            seq[i] = seq[j];
            seq[j] = h;
            return n;
        }
        if(r < 0.58 && n > 1){
            //replace a step by another one of the same kind, for example a better drill
            int i = rng.nextInt(n), token = rng.nextInt(eco.tokens);
            if(token == seq[i] || count[token] >= eco.tMax[token]) return -1;
            count[seq[i]]--;
            count[token]++;
            seq[i] = token;
            return n;
        }
        if(r < 0.78){
            //add steps that are not used yet
            int token = rng.nextInt(eco.tokens), room = Math.min(eco.tMax[token] - count[token], cap - n);
            if(room <= 0) return -1;
            int len = rng.next() < 0.5 ? 1 : 1 + rng.nextInt(Math.min(room, 12)), j = rng.nextInt(n + 1);
            System.arraycopy(seq, j, seq, j + len, n - j);
            for(int k = 0; k < len; k++) seq[j + k] = token;
            count[token] += len;
            return n + len;
        }
        if(r < 0.88 && eco.factoryTokens.length > 0) return bundle(seq, n, count);
        if(n > 1){
            int i = rng.nextInt(n), len = 1;
            if(rng.next() < 0.3) while(i + len < n && seq[i + len] == seq[i] && len < 12) len++;
            count[seq[i]] -= len;
            System.arraycopy(seq, i + len, seq, i, n - i - len);
            return n - len;
        }
        return -1;
    }

    private final int[] want = new int[64];

    /**
     * Inserts a factory together with things that it depends on: producers of its ingredients and of materials that it is made of.
     * Single insertions would hardly ever get there, because each part of such a chain is a loss without the others.
     */
    private int bundle(int[] seq, int n, int[] count){
        int f = eco.factoryTokens[rng.nextInt(eco.factoryTokens.length)], j = rng.nextInt(n + 1), w = 0;
        want[w++] = f;
        //later entries end up in front of earlier ones, so a chain of prerequisites can be followed from back to front
        for(int q = 0; q < w && w < 40; q++){
            int t = want[q];
            for(int i : eco.needs[t]){
                boolean material = i < 0;
                int it = material ? -i - 1 : i;
                int[] producers = eco.producers(it, t, !material);
                if(producers.length == 0) continue;
                if(material){
                    //materials: one source is enough, unless the schedule already has one before this point
                    boolean known = false;
                    for(int k = 0; k < j && !known; k++) known = eco.produces[seq[k]][it];
                    if(known && rng.next() < 0.7) continue;
                }
                int k = material ? 1 + rng.nextInt(2) : rng.nextInt(6);
                int p = producers[rng.nextInt(producers.length)];
                while(k-- > 0 && w < 40){
                    want[w++] = p;
                    if(rng.next() < 0.3) p = producers[rng.nextInt(producers.length)];
                }
            }
            if(rng.next() < 0.15) break;
        }
        boolean changed = false;
        for(int q = 0; q < w; q++){
            int t = want[q], at = -1;
            //bring a later occurrence forward, or add a new one
            for(int k = j; k < n && at == -1; k++) if(seq[k] == t) at = k;
            if(at != -1 && (count[t] >= eco.tMax[t] || rng.next() < 0.5)){
                System.arraycopy(seq, j, seq, j + 1, at - j);
                seq[j] = t;
                changed |= at != j;
            }else if(count[t] < eco.tMax[t] && n < cap){
                System.arraycopy(seq, j, seq, j + 1, n - j);
                seq[j] = t;
                count[t]++;
                n++;
                changed = true;
            }
        }
        return changed ? n : -1;
    }

    //endregion
}
