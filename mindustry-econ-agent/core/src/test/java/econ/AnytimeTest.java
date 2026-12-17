package econ;

import econ.model.Res;
import econ.plan.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AnytimeTest {
    static State rich(Model m) {
        double[] stock = new double[Res.N];
        stock[Res.COPPER.ordinal()] = 400; stock[Res.LEAD.ordinal()] = 200; stock[Res.TITANIUM.ordinal()] = 120;
        stock[Res.SILICON.ordinal()] = 130; stock[Res.GRAPHITE.ordinal()] = 50;
        return m.initial(stock, null, null, null, null, 0, 0);
    }

    @Test
    void neverWorseThanGreedyAndMonotoneInBudget() {
        Model m = FullModelTest.full(6);
        State s = rich(m);
        double horizon = 900;
        double greedy = Anytime.plan(m, s, horizon, 0, new Anytime.Budget(0, 400, 256, false), null).plan().value();
        double prev = greedy;
        for (double ms : new double[]{20, 200, 1500}) {
            Anytime.Result r = Anytime.plan(m, s, horizon, 0, Anytime.Budget.millis(ms), null);
            assertTrue(r.plan().value() >= greedy - 1e-9, "budget " + ms + " ms lost to the incumbent");
            assertTrue(r.plan().value() >= prev - 1e-6 * Math.abs(prev) - 1e-6, "more compute must not give a worse plan (" + ms + " ms)");
            prev = r.plan().value();
        }
    }

    @Test
    void respectsTheDeadline() {
        Model m = FullModelTest.full(10);
        State s = rich(m);
        Anytime.plan(m, s, 1800, 0, Anytime.Budget.millis(50), null);            // warm the JIT
        long t0 = System.nanoTime();
        Anytime.Result r = Anytime.plan(m, s, 1800, 0, Anytime.Budget.millis(100), null);
        double used = (System.nanoTime() - t0) / 1e6;
        assertTrue(used < 600, "a 100 ms budget took " + used + " ms");
        assertFalse(r.plan().steps().isEmpty());
    }

    @Test
    void finishesAndProvesOptimalityOnASmallInstance() {
        Model m = FullModelTest.full(1);
        double[] stock = new double[Res.N];
        stock[Res.COPPER.ordinal()] = 150;
        State s = m.initial(stock, null, null, null, null, 0, 0);
        double horizon = 200;
        Anytime.Result r = Anytime.plan(m, s, horizon, 0, new Anytime.Budget(20_000, 400, 64, true), null);
        double exact = Planner.plan(m, s, Planner.Config.exact(horizon)).value();
        assertEquals(exact, r.plan().value(), 1e-6);
        assertTrue(r.optimal(), "an exact pass that completes must be reported as optimal");
    }

    @Test
    void warmStartNeverReturnsWorseThanTheOldPlan() {
        Model m = FullModelTest.full(6);
        State s = rich(m);
        double horizon = 900;
        Anytime.Result first = Anytime.plan(m, s, horizon, 0, Anytime.Budget.millis(300), null);
        List<Action> plan = Anytime.actions(first.plan());
        assertFalse(plan.isEmpty());
        // execute the first step, then re-plan from the resulting state with a tiny budget and the old plan as warm start
        State s1 = first.plan().steps().isEmpty() ? s : m.step(s, plan.get(0), horizon, new int[Res.N]);
        double carryOn = Anytime.replay(m, s1, plan.subList(1, plan.size()), horizon, System.nanoTime()).value();
        Anytime.Result second = Anytime.plan(m, s1, horizon, 0, new Anytime.Budget(0, 400, 256, false), plan.subList(1, plan.size()));
        assertTrue(second.plan().value() >= carryOn - 1e-9, "warm start must at least carry on as planned");
    }
}
