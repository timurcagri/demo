package econ.plan;

import econ.model.Res;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Non-greedy investment planner: beam search over build sequences with exact Pareto-dominance pruning,
 * scored either by idle-continuation value or by a greedy rollout.
 *
 * <ul>
 *   <li><b>Dominance.</b> Two states with the same built structure have the same future; one that is not
 *       later and holds at least as much of everything dominates the other, so the other is discarded.
 *       This is lossless.</li>
 *   <li><b>Beam.</b> At each depth only the {@code beam} best-scoring survivors are expanded. With
 *       {@code beam = Integer.MAX_VALUE} nothing is cut and the search is exact for the model.</li>
 *   <li><b>Rollout scoring.</b> A state is scored by the value reached when the greedy policy plays on
 *       from it. That lets the search see what an action <em>unlocks</em> (a graphite press that only pays
 *       once pneumatic drills are bought) which a myopic score cannot.</li>
 * </ul>
 */
public final class Planner {
    private Planner() {}

    /**
     * @param rolloutPool when rollout scoring is on, only the best {@code rolloutPool} candidates per depth
     *                    (ranked by the cheap idle score) are rolled out; the rest are dropped.
     */
    public record Config(double horizon, double tail, int beam, boolean rollout, int maxDepth, int rolloutPool, long deadlineNanos) {
        public Config(double horizon, double tail, int beam, boolean rollout, int maxDepth, int rolloutPool) {
            this(horizon, tail, beam, rollout, maxDepth, rolloutPool, 0L);
        }
        public Config(double horizon, double tail, int beam, boolean rollout, int maxDepth) {
            this(horizon, tail, beam, rollout, maxDepth, Math.max(beam, 1) * 3, 0L);
        }
        /** Same search, stopped at the given {@link System#nanoTime()} (0 = never). */
        public Config withDeadline(long nanos) { return new Config(horizon, tail, beam, rollout, maxDepth, rolloutPool, nanos); }
        boolean over() { return deadlineNanos != 0 && System.nanoTime() > deadlineNanos; }
        public static Config exact(double horizon) { return new Config(horizon, 0, Integer.MAX_VALUE, false, 1000); }
        public static Config fast(double horizon) { return new Config(horizon, 120, 32, true, 400); }
    }

    public record Step(Action action, double start, double finish) {}

    /** {@code best} is the search winner; {@code end} is the last state of the full plan (winner plus greedy tail). */
    public record Result(List<Step> steps, double value, double millis, long expanded, State best, State end, boolean aborted) {}

    public static Result plan(Model m, State start, Config cfg) {
        long t0 = System.nanoTime();
        int[] buf = new int[Res.N];
        Map<State.Key, List<State>> seen = new HashMap<>();
        List<State> layer = new ArrayList<>();
        State work = new State(m.sites.length, m.plants.length);
        start.score = score(m, start, cfg, work);
        layer.add(start);
        seen.computeIfAbsent(start.key(), k -> new ArrayList<>()).add(start);
        State best = start;
        long expanded = 0;
        boolean aborted = false;

        for (int depth = 0; depth < cfg.maxDepth() && !layer.isEmpty() && !aborted; depth++) {
            Map<State.Key, List<State>> groups = new HashMap<>();
            for (State s : layer) {
                if (cfg.over()) { aborted = true; break; }
                for (Action a : m.actions) {
                    if (!m.legal(s, a)) continue;
                    State c = m.step(s, a, cfg.horizon(), buf);
                    expanded++;
                    if (c == null) continue;
                    if (dominatedBy(seen.get(c.key()), c, m.capOf(c))) continue;
                    groups.computeIfAbsent(c.key(), key -> new ArrayList<>()).add(c);
                }
            }
            if (aborted) break;                              // a half-expanded layer says nothing reliable
            List<State> cands = new ArrayList<>();
            for (List<State> g : groups.values()) pareto(g, m.capOf(g.get(0)), cands);
            if (cfg.rollout() && cands.size() > cfg.rolloutPool()) {
                for (State c : cands) c.score = m.idleValue(c, cfg.horizon(), cfg.tail());
                cands.sort((a, b) -> Double.compare(b.score, a.score));
                cands = new ArrayList<>(cands.subList(0, cfg.rolloutPool()));
            }
            for (State c : cands) {
                if (cfg.over()) { aborted = true; break; }
                c.score = score(m, c, cfg, work);
            }
            if (aborted) break;                              // some candidates are unscored: keep the last complete layer's best
            if (cands.size() > cfg.beam()) {
                cands.sort((a, b) -> Double.compare(b.score, a.score));
                cands = new ArrayList<>(cands.subList(0, cfg.beam()));
            }
            for (State c : cands) {
                seen.computeIfAbsent(c.key(), key -> new ArrayList<>()).add(c);
                if (c.score > best.score) best = c;
            }
            layer = cands;
        }
        List<Step> steps = extract(best);
        State tail = best;
        if (cfg.rollout()) {                               // the score of `best` assumed this continuation
            State played = Policies.greedyRoi(m, best, cfg.horizon());
            if (m.idleValue(played, cfg.horizon(), cfg.tail()) >= m.idleValue(best, cfg.horizon(), cfg.tail())) {
                tail = played;                             // otherwise the best plan is to stop investing here
                steps = extract(tail);
            }
        }
        double value = m.idleValue(tail, cfg.horizon(), 0);
        return new Result(steps, value, (System.nanoTime() - t0) / 1e6, expanded, best, tail, aborted);
    }

    private static double score(Model m, State s, Config cfg, State work) {
        if (!cfg.rollout()) return m.idleValue(s, cfg.horizon(), cfg.tail());
        // a state can always stop investing, so it is worth at least its idle value; the greedy continuation
        // only counts when it actually beats stopping (it can overspend relative to the objective)
        double idle = m.idleValue(s, cfg.horizon(), cfg.tail());
        work.copyFrom(s);
        Policies.greedyRoi(m, work, cfg.horizon(), false);
        return Math.max(idle, m.idleValue(work, cfg.horizon(), cfg.tail()));
    }

    private static boolean dominatedBy(List<State> frontier, State c, double cap) {
        if (frontier == null) return false;
        for (State f : frontier) if (f.dominates(c, cap)) return true;
        return false;
    }

    /** Keeps the non-dominated members of {@code g} (all share one structure). */
    private static void pareto(List<State> g, double cap, List<State> out) {
        for (int i = 0; i < g.size(); i++) {
            State a = g.get(i);
            boolean dead = false;
            for (int j = 0; j < g.size() && !dead; j++) {
                if (i == j) continue;
                State b = g.get(j);
                if (b.dominates(a, cap) && (!a.dominates(b, cap) || j < i)) dead = true;
            }
            if (!dead) out.add(a);
        }
    }

    public static List<Step> extract(State end) {
        List<Step> out = new ArrayList<>();
        for (State s = end; s != null && s.action != null; s = s.parent) out.add(new Step(s.action, s.startedAt, s.t));
        Collections.reverse(out);
        return out;
    }
}
