package econ.plan;

import econ.model.Res;

import java.util.List;

/**
 * Myopic build policies. They serve two roles: strong baselines to beat, and the "base policy" that the
 * planner's rollout evaluation continues with (rollout algorithms provably never do worse than their base
 * policy, which is what makes the lookahead safe).
 */
public final class Policies {
    private Policies() {}

    /**
     * Payback-greedy: repeatedly take the action that minimises (time until it can start) + (its cost in
     * value units / the income value it adds), skipping anything that cannot repay itself before the
     * horizon. This is what a good human does by feel; it has no view of what an action unlocks.
     *
     * <p>Mutates {@code s} in place. When {@code chain} is true each step is a fresh {@link State} linked
     * to its parent so the plan can be extracted; the final state is returned. Otherwise {@code s} itself
     * is advanced and returned (allocation-free, used for rollout scoring).
     */
    public static State greedyRoi(Model m, State s, double horizon, boolean chain) {
        int[] cost = new int[Res.N];
        int[] bestCost = new int[Res.N];
        double[] when = new double[2];                       // [0] start time, [1] duration of the chosen action
        while (true) {
            // Phase 1 grows the economy (only spendable resources count); phase 2 mops up pure tonnage.
            Action bestA = pick(m, s, horizon, m.growthWeights, cost, bestCost, when);
            if (bestA == null) bestA = pick(m, s, horizon, m.weights, cost, bestCost, when);
            if (bestA == null) bestA = coreUpIfWorthIt(m, s, horizon, bestCost, when);
            if (bestA == null) return s;
            if (chain) {
                State next = new State(s);
                next.parent = s;
                next.action = bestA;
                next.startedAt = when[0];
                s = next;
            }
            m.commit(s, bestA, when[0], when[0] + when[1], bestCost);
        }
    }

    /**
     * The Foundation upgrade has no income of its own (it raises the cap and the builder speed), so payback
     * logic cannot rank it. Take it when, played out idle to the horizon, the state with it is worth more
     * than the state without it.
     */
    private static Action coreUpIfWorthIt(Model m, State s, double horizon, int[] bestCost, double[] out) {
        Action up = Action.coreUp();
        if (!m.legal(s, up)) return null;
        double dur = m.cost(s, up, bestCost);
        double start = m.earliestStart(s, bestCost);
        if (!(start + dur < horizon)) return null;
        State after = new State(s);
        m.commit(after, up, start, start + dur, bestCost);
        if (m.idleValue(after, horizon, 0) <= m.idleValue(s, horizon, 0)) return null;
        out[0] = start; out[1] = dur;
        return up;
    }

    /**
     * Cheapest action that adds copper income: the "restart" cost. A policy must never spend itself into a
     * state where copper income is zero and the stockpile cannot pay for one of these (the economy would be
     * dead: every block costs copper). Weight-based payback alone happily does this by buying lead or scrap.
     */
    static double restartCost(Model m, State s, int[] buf) {
        int cu = Res.COPPER.ordinal();
        double best = Double.MAX_VALUE;
        for (Action a : m.actions) {
            if (!m.legal(s, a)) continue;
            double[] only = COPPER_ONLY;
            if (m.deltaIncome(s, a, only) <= 1e-12) continue;
            m.cost(s, a, buf);
            best = Math.min(best, buf[cu]);
        }
        return best;
    }

    private static final double[] COPPER_ONLY = new double[Res.N];
    static { COPPER_ONLY[Res.COPPER.ordinal()] = 1; }

    private static Action pick(Model m, State s, double horizon, double[] w, int[] cost, int[] bestCost, double[] out) {
        int cu = Res.COPPER.ordinal();
        double restart = restartCost(m, s, new int[Res.N]);
        Action bestA = null;
        double bestScore = Double.MAX_VALUE;
        {
            for (Action a : m.actions) {
                if (!m.legal(s, a)) continue;
                double dur = m.cost(s, a, cost);
                double start = m.earliestStart(s, cost);
                if (start + dur >= horizon) continue;
                double gain = m.deltaIncome(s, a, w);
                if (gain <= 1e-12) continue;
                // liveness guard: keep copper flowing, or keep enough copper to restart it
                double cuIncomeAfter = s.rate[cu] + m.deltaIncome(s, a, COPPER_ONLY);
                if (cuIncomeAfter <= 1e-9) {
                    double cuAtStart = Math.min(m.capOf(s), s.stock[cu] + s.rate[cu] * (start - s.t));
                    if (cuAtStart - cost[cu] < restart) continue;
                }
                double costValue = 0;
                for (int r = 0; r < Res.N; r++) costValue += m.weights[r] * cost[r];
                double lat = m.latencyOf(s, a);
                if (gain * (horizon - (start + dur) - lat) <= costValue) continue;      // never repays
                double score = (start - s.t) + lat + costValue / gain;
                if (score < bestScore) {
                    bestScore = score; bestA = a; out[0] = start; out[1] = dur;
                    System.arraycopy(cost, 0, bestCost, 0, Res.N);
                }
            }
        }
        return bestA;
    }

    /** Convenience for baselines: chained greedy; the input state is left untouched (each step is a new State). */
    public static State greedyRoi(Model m, State s, double horizon) {
        return greedyRoi(m, s, horizon, true);
    }

    /**
     * Fixed build order, the way most players open: finish every slot of the first site in {@code order}
     * before moving on, upgrading drills whenever graphite is on hand. No evaluation of alternatives.
     */
    public static State scripted(Model m, State s, double horizon, List<Integer> order) {
        int[] buf = new int[Res.N];
        outer:
        while (true) {
            for (int i : order) {
                Action a = Action.drill(i);
                if (m.legal(s, a)) {
                    State c = m.step(s, a, horizon, buf);
                    if (c == null) return s;
                    s = c;
                    continue outer;
                }
            }
            for (int i : order) {
                Action a = Action.upgrade(i);
                if (m.legal(s, a) && s.stock[Res.GRAPHITE.ordinal()] >= 10) {
                    State c = m.step(s, a, horizon, buf);
                    if (c != null) { s = c; continue outer; }
                }
            }
            return s;
        }
    }
}
