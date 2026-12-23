package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;
import java.util.concurrent.*;

/** Turns a problem into a plan. Independent of the game, deterministic apart from its time limits. */
public final class Planner{
    /** Value of an item that arrives when the core is full, relative to one that can be stored. */
    static final double SURPLUS = 0.2;

    private final ExecutorService pool;
    private final int threads;
    public long seed = 1;
    /** Prints how the variants compare. */
    public boolean verbose;

    public Planner(ExecutorService pool, int threads){
        this.pool = pool;
        this.threads = threads;
    }

    /** Design decisions that are made before the search starts; several combinations compete. */
    private static final class Variant{
        double capacity;
        int sides;
        double beltCost = 0.006;
        long seed;

        @Override
        public String toString(){
            return String.format("cap %.1f sides %d belt %.3f", capacity, sides, beltCost);
        }
    }

    /** Plans from scratch: ground plan and schedule. */
    public Plan plan(Problem p, long millis) throws InterruptedException{
        long begin = System.currentTimeMillis();
        Catalog cat = p.cat;
        int[] ore = p.oreTiles();
        double[] price = Prices.stockValue(cat, Prices.derive(cat, ore, p.fixedPrices), p.fixedPrices);
        Tech tech = new Tech(cat, ore, p.stock, null, p.core.unit);

        List<Catalog.Drill> allowed = new ArrayList<>();
        for(Catalog.Drill d : cat.drills) if(d.size == 2 && tech.affordable(d, p.stock)) allowed.add(d);
        if(allowed.isEmpty()) return null;
        Sites sites = new Sites(p.grid, cat, allowed);

        List<BlueprintBuilder.Side> free = new ArrayList<>();
        if(cat.unloader != null && tech.affordable(cat.unloader, p.stock)){
            for(int dir : new int[]{2, 3, 0, 1}){
                BlueprintBuilder.Side s = new BlueprintBuilder.Side(dir, 1, 2);
                if(BlueprintBuilder.sideUsable(p.grid, s)) free.add(s);
            }
        }

        List<Variant> variants = new ArrayList<>();
        double small = cat.belts.get(0).capacity;
        boolean wide = false;
        for(Catalog.Belt b : cat.belts) if(b.capacity > small && tech.affordable(b, p.stock)) wide = true;
        double[] caps = wide ? new double[]{small, small * 1.4, small * 2} : new double[]{small, small * 1.4};
        for(double c : caps){
            for(int k = 0; k <= Math.min(2, free.size()); k++){
                if(!free.isEmpty() && k == 0) continue;
                Variant v = new Variant();
                v.capacity = c;
                v.sides = k;
                v.seed = seed * 31 + variants.size();
                variants.add(v);
            }
        }

        while(variants.size() > limitVariants) variants.remove(0);
        long layoutTime = Math.max(150, (long)(millis * 0.5 * threads / variants.size()));
        long roughTime = Math.max(60, (long)(millis * 0.2 * threads / variants.size()));
        List<Future<Plan>> futures = new ArrayList<>();
        for(Variant v : variants) futures.add(pool.submit(() -> variant(p, tech, sites, free, price, v, layoutTime, roughTime)));
        Plan best = null;
        for(Future<Plan> f : futures){
            Plan q = get(f);
            if(verbose && q != null) System.out.printf("variant %-28s value %.0f drills %d line slots %d core slots %d%n", q.bp.variant, q.value, q.bp.drills.size(), q.bp.lineSlots.size(), q.bp.coreSlots.size());
            if(q != null && (best == null || q.value > best.value)) best = q;
        }
        if(best == null) return null;
        long left = Math.max(100, begin + millis - System.currentTimeMillis());
        return polish(best, best.start, best.seq, left);
    }

    /** Number of competing variants to actually try, and fixed effort of the layout search; for repeatable experiments. */
    public int limitVariants = Integer.MAX_VALUE, layoutIterations = 0;

    private Plan variant(Problem p, Tech tech, Sites sites, List<BlueprintBuilder.Side> free, double[] price, Variant v, long layoutTime, long roughTime){
        Catalog cat = p.cat;
        LayoutSearch.Params prm = new LayoutSearch.Params();
        prm.price = price;
        prm.target = targets(p, tech, sites);
        prm.capacity = v.capacity;
        prm.beltCost = v.beltCost;
        prm.iterations = layoutIterations > 0 ? layoutIterations : 100000;
        prm.millis = layoutIterations > 0 ? Long.MAX_VALUE / 4 : layoutTime;
        prm.seed = v.seed;
        List<Catalog.Crafter> recipes = new ArrayList<>();
        for(Catalog.Crafter c : cat.crafters) if(tech.affordable(c, p.stock) && tech.fed(c)) recipes.add(c);
        List<Catalog.Crafter> beside = new ArrayList<>(recipes);
        beside.removeIf(c -> !BlueprintBuilder.fitsBeside(cat, c));
        prm.beside = new Refinery(cat, beside, price, prm.costRate);
        if(v.sides > 0){
            prm.atCore = new Refinery(cat, recipes, price, prm.costRate);
            prm.coreShare = 0.6;
        }
        List<BlueprintBuilder.Side> sides = free.subList(0, v.sides);
        Layout base = new Layout(p.grid, sites);
        for(int t : p.handTile) if(t != -1) base.reserve(t % p.grid.w, t / p.grid.w, 1);
        BlueprintBuilder.reserve(base, sides);
        Layout l = new LayoutSearch(p.grid, cat, sites, prm).run(base);
        Plan plan = new Plan();
        plan.problem = p;
        plan.price = price;
        plan.bp = new BlueprintBuilder(p.grid, cat, tech, p.stock).build(l, sides, true);
        plan.bp.variant = v.toString();
        plan.start = start(p, plan.bp);
        Economy eco = plan.economy(plan.start);
        Scheduler.Result r = new Scheduler(eco, v.seed).optimize(null, Integer.MAX_VALUE, System.currentTimeMillis() + roughTime);
        plan.seq = r.seq;
        plan.value = r.value;
        plan.evaluations = r.evaluations;
        return plan;
    }

    /** Rate per item beyond which further extraction is worth less: what the factories can use of materials that are useless raw. */
    private static double[] targets(Problem p, Tech tech, Sites sites){
        Catalog cat = p.cat;
        double[] t = cat.zero(), potential = cat.zero();
        Arrays.fill(t, 1e9);
        for(int s = 0; s < sites.n; s++) potential[sites.item[s]] += sites.rate[s] / (sites.size[s] * sites.size[s]);
        for(int i = 0; i < t.length; i++){
            if(cat.items[i].buildable) continue;
            //limited by the scarcest other ingredient of each recipe
            double use = 0;
            for(Catalog.Crafter c : cat.crafters){
                if(c.in[i] <= 0 || !tech.affordable(c, p.stock)) continue;
                double runs = Double.POSITIVE_INFINITY;
                boolean fed = true;
                for(int j = 0; j < t.length; j++){
                    if(c.in[j] <= 0 || j == i) continue;
                    fed &= tech.renewable[j];
                    if(potential[j] > 0) runs = Math.min(runs, potential[j] / c.in[j]);
                }
                if(!fed) continue;
                if(Double.isInfinite(runs)) runs = potential[i] / c.in[i];
                use = Math.max(use, runs * c.in[i]);
            }
            //without a use it is only worth filling the core with it over the horizon
            t[i] = Math.max(use, p.capacity / p.horizon * 0.5);
        }
        return t;
    }

    /** State of a blueprint of which nothing has been built. */
    static Economy.Start start(Problem p, Blueprint bp){
        Economy.Start s = Economy.Start.fresh(bp, p.stock, p.core);
        s.capacity = p.capacity;
        s.byHand = p.byHand();
        if(p.otherIncome != null) s.otherIncome = p.otherIncome.clone();
        if(p.reserve != null) s.reserve = p.reserve.clone();
        return s;
    }

    /** Improves the schedule of a plan from a given state, on all threads. */
    public Plan polish(Plan plan, Economy.Start from, int[] hint, long millis) throws InterruptedException{
        long deadline = System.currentTimeMillis() + millis;
        List<Future<Scheduler.Result>> futures = new ArrayList<>();
        for(int k = 0; k < threads; k++){
            long sd = seed * 1000 + k;
            futures.add(pool.submit(() -> new Scheduler(plan.economy(from), sd).optimize(hint, Integer.MAX_VALUE, deadline)));
        }
        Plan r = new Plan();
        r.problem = plan.problem;
        r.bp = plan.bp;
        r.price = plan.price;
        r.start = from;
        r.value = Double.NEGATIVE_INFINITY;
        r.evaluations = plan.evaluations;
        for(Future<Scheduler.Result> f : futures){
            Scheduler.Result s = get(f);
            r.evaluations += s.evaluations;
            if(s.value > r.value){
                r.value = s.value;
                r.seq = s.seq;
            }
        }
        r.economy(from).simulate(r.seq, r.seq.length, r.steps);
        return r;
    }

    private static <T> T get(Future<T> f) throws InterruptedException{
        try{
            return f.get();
        }catch(ExecutionException e){
            throw new RuntimeException(e.getCause());
        }
    }
}
