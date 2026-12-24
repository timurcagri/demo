package qm.bench;

import mindustry.game.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;
import qm.plan.*;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Properties of single plans, made at the start of a game on maps of the original game. */
class PlannerTest{
    private interface Check{
        void run(Planner planner, Problem p) throws Throwable;
    }

    private static void on(String map, Check check) throws Throwable{
        Engine.run(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try{
                Headless.loadMap(map, 1);
                check.run(planner(pool), Stress.problem(Team.sharded.core(), 25));
            }finally{
                pool.shutdownNow();
            }
        });
    }

    private static Planner planner(ExecutorService pool){
        Planner planner = new Planner(pool, 2);
        planner.repeatable = true;
        planner.limitVariants = 2;
        return planner;
    }

    private static Economy economy(Plan plan){
        return plan.economy(plan.start);
    }

    private static double spent(Plan plan){
        double sum = 0;
        for(Economy.Step s : plan.steps) for(double c : s.cost) sum += c;
        return sum;
    }

    @ParameterizedTest
    @ValueSource(strings = {"serpulo/frozenForest", "default/veins", "default/archipelago"})
    void neverSpendsWhatThereIsNot(String map) throws Throwable{
        on(map, (planner, p) -> {
            Plan plan = planner.plan(p, 1000);
            assertFalse(plan.steps.isEmpty());
            Economy eco = plan.economy(plan.start);
            for(Economy.Step s : plan.steps){
                double[] left = eco.stockAt(plan.seq, s.start + 1e-6);
                for(int i = 0; i < left.length; i++) if(s.cost[i] > 0) assertTrue(left[i] > -0.01, left[i] + " of item " + i + " left after paying for a step at " + s.start);
            }
            eco.simulate(plan.seq, plan.seq.length, null);
            assertEquals(0, eco.imbalance(), 1e-3, "items out of nothing");
        });
    }

    /** Factories that are built early run out of everything while others are waited for: the value has to be what the stock over time adds up to. */
    @ParameterizedTest
    @ValueSource(strings = {"default/archipelago", "default/triad", "serpulo/taintedWoods"})
    void countsEverythingOnce(String map) throws Throwable{
        on(map, (planner, p) -> {
            p.horizon = 150;
            Arrays.fill(p.stock, 300);
            Economy eco = economy(planner.plan(p, 600));
            Random r = new Random(1);
            double d = p.impatience / p.horizon, step = 1;
            List<Integer> all = new ArrayList<>();
            for(int t = 0; t < eco.tMax.length; t++) for(int k = 0; k < eco.tMax[t]; k++) all.add(t);
            for(int k = 0; k < 300; k++){
                Collections.shuffle(all, r);
                Set<Integer> late = new HashSet<>();
                for(int t = 0; t < eco.tMax.length; t++) if(eco.tType[t] != Economy.CORE_FACTORY || r.nextInt(3) == 0) late.add(t);
                all.sort(Comparator.comparing(late::contains));
                int[] seq = all.stream().mapToInt(i -> i).toArray();
                double sum = eco.value(eco.stockAt(seq, p.horizon - 1e-3)) * Math.exp(-p.impatience);
                for(double t = step / 2; t < p.horizon; t += step) sum += eco.value(eco.stockAt(seq, t)) * step * Math.exp(-d * t) * d;
                double value = eco.simulate(seq, seq.length, null) - eco.surplus();
                assertEquals(sum, value, 0.01 * sum + 20, "schedule " + k);
            }
        });
    }

    /** Looking ahead has to pay off compared with always taking the step that looks best on its own. */
    @ParameterizedTest
    @ValueSource(strings = {"serpulo/frozenForest", "serpulo/ruinousShores", "default/veins", "default/fortress", "serpulo/taintedWoods"})
    void beatsRulesOfThumb(String map) throws Throwable{
        on(map, (planner, p) -> {
            Plan plan = planner.plan(p, 1500);
            for(Baseline rule : Baseline.values()){
                Planner.Request q = new Planner.Request();
                q.problem = p;
                q.current = plan;
                q.from = plan.start;
                double other = rule.answer(planner, q).value;
                assertTrue(plan.value > other, plan.value + " is not better than " + other + " of " + rule);
            }
        });
    }

    /** Nothing tells the planner when to invest and when to save. It follows from how long there is something to gain. */
    @Test
    void investsMoreWhenThereIsMoreTime() throws Throwable{
        on("default/veins", (planner, p) -> {
            List<Double> spent = new ArrayList<>();
            for(double horizon : new double[]{15, 90, 600}){
                p.horizon = horizon;
                spent.add(spent(planner.plan(p, 1000)));
            }
            assertTrue(spent.get(0) < spent.get(1) * 0.7 && spent.get(1) < spent.get(2) * 0.7, "spends " + spent);
        });
    }

    @Test
    void goesForWhatIsExpensive() throws Throwable{
        on("serpulo/frozenForest", (planner, p) -> {
            double[] lead = new double[2];
            int item = mindustry.content.Items.lead.id;
            for(int k = 0; k < 2; k++){
                p.fixedPrices = p.cat.zero();
                Arrays.fill(p.fixedPrices, Double.NaN);
                p.fixedPrices[item] = k == 0 ? 0.2 : 5;
                Plan plan = planner.plan(p, 1000);
                Economy eco = plan.economy(plan.start);
                eco.simulate(plan.seq, plan.seq.length, null);
                lead[k] = eco.income()[item];
            }
            assertTrue(lead[1] > lead[0] * 1.5, "lead per second " + Arrays.toString(lead));
        });
    }

    @Test
    void isReproducible() throws Throwable{
        on("serpulo/frozenForest", (planner, p) -> {
            int[] a = planner.plan(p, 500).seq;
            assertArrayEquals(a, planner.plan(p, 500).seq);
            planner.seed = 2;
            assertNotNull(planner.plan(p, 500));
        });
    }
}
