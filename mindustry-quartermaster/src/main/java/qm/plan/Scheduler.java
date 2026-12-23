package qm.plan;

import qm.model.*;

import java.util.*;

/**
 * Searches for the order in which to realize a blueprint. Reinvestment problems of this kind are NP-hard even with a single
 * resource, so the search combines a constructive heuristic, run with many different weightings of the resources, with simulated
 * annealing over whole schedules. Every candidate is judged by its simulated outcome at the end of the horizon, never by its
 * immediate benefit; that is what lets the search accept sacrifices early on.
 */
public final class Scheduler{
    public static final class Result{
        public int[] seq;
        public double value;
        public int evaluations;
        public double constructed;
    }

    private final Economy eco;
    private final Rng rng;
    private int evaluations;

    public Scheduler(Economy eco, long seed){
        this.eco = eco;
        rng = new Rng(seed);
    }

    /**
     * @param hint schedule to start from, may be null
     * @param budget number of simulations; the search also stops at the deadline
     */
    public Result optimize(int[] hint, int budget, long deadline){
        int cap = 0;
        for(int c = 0; c < eco.tokens; c++) cap += eco.tMax[c];
        Result best = new Result();
        best.value = Double.NEGATIVE_INFINITY;
        if(hint != null) offer(best, hint);

        //construction with varying weights, first at random and then around the best weights found
        double[] w = new double[eco.m], bw = null;
        int tries = Math.max(6, Math.min(40, budget / 60));
        for(int k = 0; k < tries && System.currentTimeMillis() < deadline; k++){
            for(int i = 0; i < w.length; i++){
                if(k == 0) w[i] = 1;
                else if(k < tries / 2 || bw == null) w[i] = Math.exp(rng.range(-1.2, 1.2));
                else w[i] = bw[i] * Math.exp(rng.range(-0.5, 0.5));
            }
            int[] seq = eco.construct(w, cap);
            evaluations += 10;
            if(offer(best, seq)) bw = w.clone();
        }
        best.constructed = best.value;
        anneal(best, cap, budget, deadline);
        best.evaluations = evaluations;
        return best;
    }

    private boolean offer(Result best, int[] seq){
        double v = eco.simulate(seq, seq.length, null);
        evaluations++;
        if(v <= best.value) return false;
        best.value = v;
        best.seq = seq.clone();
        return true;
    }

    private void anneal(Result best, int cap, int budget, long deadline){
        int[] cur = new int[cap + 1], next = new int[cap + 1], count = new int[eco.tokens], nextCount = new int[eco.tokens];
        int n = best.seq.length;
        System.arraycopy(best.seq, 0, cur, 0, n);
        for(int i = 0; i < n; i++) count[cur[i]]++;
        double value = best.value;
        double t0 = Math.abs(best.value) * 0.004;
        int begin = evaluations;
        long startTime = System.currentTimeMillis();
        while(evaluations < budget){
            double byBudget = (evaluations - begin) / (double)Math.max(1, budget - begin);
            if((evaluations & 7) == 0 && System.currentTimeMillis() >= deadline) break;
            double byTime = (System.currentTimeMillis() - startTime) / (double)Math.max(1, deadline - startTime);
            double progress = Math.max(byBudget, byTime);
            System.arraycopy(cur, 0, next, 0, n);
            System.arraycopy(count, 0, nextCount, 0, count.length);
            int nn = move(next, n, nextCount, cap);
            if(nn < 0) continue;
            double v = eco.simulate(next, nn, null);
            evaluations++;
            double temp = t0 * (1 - progress) * (1 - progress);
            if(v >= value || temp > 0 && rng.next() < Math.exp((v - value) / temp)){
                int[] h = cur;
                cur = next;
                next = h;
                h = count;
                count = nextCount;
                nextCount = h;
                n = nn;
                value = v;
                if(v > best.value + 1e-9){
                    best.value = v;
                    best.seq = Arrays.copyOf(cur, n);
                }
            }
        }
    }

    /** Applies a random change to the schedule; returns the new length or -1 if nothing changed. */
    private int move(int[] seq, int n, int[] count, int cap){
        double r = rng.next();
        if(r < 0.45 && n > 1){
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
        if(r < 0.6 && n > 1){
            int i = rng.nextInt(n), j = rng.nextInt(n);
            if(seq[i] == seq[j]) return -1;
            int h = seq[i];
            seq[i] = seq[j];
            seq[j] = h;
            return n;
        }
        if(r < 0.88){
            //add steps that are not used yet
            int token = rng.nextInt(eco.tokens), room = Math.min(eco.tMax[token] - count[token], cap - n);
            if(room <= 0) return -1;
            int len = rng.next() < 0.5 ? 1 : 1 + rng.nextInt(Math.min(room, 12)), j = rng.nextInt(n + 1);
            System.arraycopy(seq, j, seq, j + len, n - j);
            for(int k = 0; k < len; k++) seq[j + k] = token;
            count[token] += len;
            return n + len;
        }
        if(n > 1){
            int i = rng.nextInt(n), len = 1;
            if(rng.next() < 0.3) while(i + len < n && seq[i + len] == seq[i] && len < 12) len++;
            count[seq[i]] -= len;
            System.arraycopy(seq, i + len, seq, i, n - i - len);
            return n - len;
        }
        return -1;
    }
}
