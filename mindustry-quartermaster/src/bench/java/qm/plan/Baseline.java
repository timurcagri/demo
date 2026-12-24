package qm.plan;

import java.util.*;

/**
 * Rules of thumb to compare the planner with. They know what each single step costs and yields, from the same simulator that the
 * planner uses, but they never look further ahead than that one step.
 */
public enum Baseline{
    /** Always works towards the step that pays for itself fastest. */
    PAYBACK,
    /** Spends on whatever is affordable first, and among several such steps on the one that pays for itself fastest. */
    IMPATIENT,
    /** Builds nothing; the unit mines by hand. */
    NOTHING;

    public Plan answer(Planner planner, Planner.Request q) throws InterruptedException{
        Plan ground = q.current == null ? planner.plan(q.problem, q.millis) : q.current;
        Plan r = ground.rebase(q.problem, ground.price);
        r.start = q.current == null ? ground.start : q.from;
        Economy eco = r.economy(r.start);
        r.seq = order(eco);
        r.value = eco.simulate(r.seq, r.seq.length, r.steps);
        return r;
    }

    private int[] order(Economy eco){
        int most = Arrays.stream(eco.tMax).sum(), n = 0;
        int[] seq = new int[most + 1], count = new int[eco.tokens];
        while(this != NOTHING && n < most){
            List<Economy.Step> steps = new ArrayList<>();
            eco.simulate(seq, n, steps);
            double income = worth(eco, eco.income()), spent = spent(eco, steps), ready = end(steps);
            int best = -1;
            double least = Double.POSITIVE_INFINITY;
            for(int t = 0; t < eco.tokens; t++){
                if(count[t] >= eco.tMax[t]) continue;
                seq[n] = t;
                steps.clear();
                eco.simulate(seq, n + 1, steps);
                if(steps.size() <= n) continue;
                double gain = worth(eco, eco.income()) - income, payback = (spent(eco, steps) - spent) / gain;
                if(gain <= 1e-6 || end(steps) + payback > eco.horizon) continue;
                double score = this == PAYBACK ? payback : Math.max(0, end(steps) - ready - 2) * 1000 + payback;
                if(score < least){
                    least = score;
                    best = t;
                }
            }
            if(best == -1) break;
            count[best]++;
            seq[n++] = best;
        }
        return Arrays.copyOf(seq, n);
    }

    private static double worth(Economy eco, double[] items){
        double v = 0;
        for(int i = 0; i < eco.m; i++) v += eco.price[i] * items[eco.item[i]];
        return v;
    }

    private static double spent(Economy eco, List<Economy.Step> steps){
        double v = 0;
        for(Economy.Step s : steps) v += worth(eco, s.cost);
        return v;
    }

    private static double end(List<Economy.Step> steps){
        double e = 0;
        for(Economy.Step s : steps) e = Math.max(e, s.finish);
        return e;
    }
}
