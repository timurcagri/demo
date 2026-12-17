package econ.plan;

import econ.model.Res;

import java.util.ArrayList;
import java.util.List;

/**
 * Finite-compute layer on top of the exact model. The model and the exact solver ({@link Planner.Config#exact})
 * are the full game; this class decides how much of that search a given budget can afford.
 *
 * <p>It is an <em>anytime</em> algorithm built from four heuristics, each of which can only help:
 * <ol>
 *   <li><b>Incumbent.</b> The payback-greedy plan is computed first (microseconds). Everything after must
 *       beat it to be returned, so a budget of zero still gives a sensible plan.</li>
 *   <li><b>Warm start.</b> The unexecuted remainder of the previous plan is replayed from the new state
 *       and completed greedily. A re-plan after an observation therefore never returns something worse
 *       than "carry on as planned".</li>
 *   <li><b>Iterative beam widening.</b> Beam 1, 2, 4, ... with greedy-rollout scoring; each pass is a valid
 *       plan, a pass cut off by the deadline still contributes its last complete layer.</li>
 *   <li><b>Depth cap.</b> Only the first action is executed before re-planning, so the search only needs to
 *       look {@code depthCap} builds ahead and lets the greedy rollout value the rest. This is what makes
 *       a 100-build hour-long plan affordable per decision.</li>
 * </ol>
 * When the widest pass finishes inside the budget and the instance is small, an unbounded exact pass is tried
 * last; if it completes, the result is the model-optimal plan and {@link Result#optimal} says so.
 */
public final class Anytime {
    private Anytime() {}

    /** @param millis wall-clock budget; @param depthCap builds the search looks ahead (rollouts value the rest);
     *  @param maxBeam widest beam to try; @param tryExact attempt an unbounded pass once beams are exhausted */
    public record Budget(double millis, int depthCap, int maxBeam, boolean tryExact) {
        public static Budget millis(double ms) { return new Budget(ms, 400, 256, true); }
    }

    /** {@code tier} names the pass that produced the plan: "greedy", "warm", "beam=N", "exact". */
    public record Result(Planner.Result plan, String tier, int passes, double millisUsed, boolean optimal) {}

    public static Result plan(Model m, State start, double horizon, double tail, Budget b, List<Action> warm) {
        long t0 = System.nanoTime();
        long deadline = t0 + (long) (b.millis() * 1e6);
        int passes = 0;

        // 1. incumbent: greedy
        State g = Policies.greedyRoi(m, start, horizon);
        Planner.Result best = fromEnd(m, g, horizon, t0);
        String tier = "greedy";

        // 2. warm start: replay the old plan's remaining actions, then greedy
        if (warm != null && !warm.isEmpty()) {
            Planner.Result w = replay(m, start, warm, horizon, t0);
            if (w.value() > best.value()) { best = w; tier = "warm"; }
        }

        // 3. beam widening
        boolean exactDone = false;
        for (int beam = 1; beam <= b.maxBeam(); beam *= 2) {
            if (System.nanoTime() >= deadline) break;
            Planner.Config cfg = new Planner.Config(horizon, tail, beam, true, b.depthCap()).withDeadline(deadline);
            Planner.Result r = Planner.plan(m, start, cfg);
            passes++;
            if (r.value() > best.value() + 1e-9) { best = r; tier = "beam=" + beam; }
            if (r.aborted()) break;
        }

        // 4. exact, if the beams all finished in time (so the instance is small enough to try)
        if (b.tryExact() && System.nanoTime() < deadline && passes > 0) {
            Planner.Config cfg = new Planner.Config(horizon, 0, Integer.MAX_VALUE, false, b.depthCap() >= 400 ? 1000 : b.depthCap()).withDeadline(deadline);
            Planner.Result r = Planner.plan(m, start, cfg);
            passes++;
            if (!r.aborted()) {
                exactDone = b.depthCap() >= 400;
                if (r.value() > best.value() + 1e-9) { best = r; tier = "exact"; }
            }
        }
        return new Result(best, tier, passes, (System.nanoTime() - t0) / 1e6, exactDone);
    }

    private static Planner.Result fromEnd(Model m, State end, double horizon, long t0) {
        return new Planner.Result(Planner.extract(end), m.idleValue(end, horizon, 0), (System.nanoTime() - t0) / 1e6, 0, end, end, false);
    }

    /** Re-executes {@code actions} from {@code start} where still legal and affordable in time, then plays greedily. */
    public static Planner.Result replay(Model m, State start, List<Action> actions, double horizon, long t0) {
        int[] buf = new int[Res.N];
        State s = start;
        for (Action a : actions) {
            if (!m.legal(s, a)) continue;
            State c = m.step(s, a, horizon, buf);
            if (c != null) s = c;
        }
        State end = Policies.greedyRoi(m, s, horizon);
        return fromEnd(m, end, horizon, t0);
    }

    /** Plain action list of a plan, for use as the next call's warm start (drop the first step once executed). */
    public static List<Action> actions(Planner.Result r) {
        List<Action> out = new ArrayList<>();
        for (Planner.Step st : r.steps()) out.add(st.action());
        return out;
    }
}
