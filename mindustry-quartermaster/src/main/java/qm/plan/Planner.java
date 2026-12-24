package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;
import java.util.concurrent.*;

/** Turns a problem into a plan. Independent of the game. */
public final class Planner{
    /** Value of an item that arrives when the core is full, relative to one that can be stored. */
    static final double SURPLUS = 0.2;

    private final ExecutorService pool;
    private final int threads;
    public long seed = 1;
    /** Prints how the variants compare. */
    public boolean verbose;
    /** Limits the amount of work instead of the time, which makes plans repeatable. */
    public boolean repeatable;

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

    /** A question to the planner. */
    public static final class Request{
        public Problem problem;
        /** Plan in progress, or null. */
        public Plan current;
        /** State of the current plan at the time for which the problem is posed, and the steps that are left by then. */
        public Economy.Start from;
        public int[] rest;
        /** Whether the ground plan may be changed as well. */
        public boolean rebuild;
        public long millis;
        /** Counts the requests, so that different designs get their turn. */
        public int round;
    }

    private static double[] prices(Problem p){
        return Prices.stockValue(p.cat, Prices.derive(p.cat, p.oreTiles(), p.fixedPrices), p.fixedPrices);
    }

    /** Improves the plan in progress or, if that is clearly better, replaces it by a new one that builds on what stands. */
    public Plan answer(Request q) throws InterruptedException{
        if(q.current == null) return plan(q.problem, q.millis, null, null, q.round);
        double[] price = prices(q.problem);
        Plan refined = polish(q.current.rebase(q.problem, price), q.from, q.rest, q.rebuild ? q.millis / 4 : q.millis);
        if(!q.rebuild) return refined;
        Plan fresh = plan(q.problem, q.millis - q.millis / 4, refined.economy(q.from), refined.seq, q.round);
        if(verbose) System.out.printf("refined %.0f, rebuilt %.0f%n", refined.value, fresh == null ? Double.NaN : fresh.value);
        return fresh != null && fresh.value > refined.value + Math.abs(refined.value) * ADVANTAGE ? fresh : refined;
    }

    /** By how much a new ground plan has to be better than the current one, to make up for errors of the model. */
    private static final double ADVANTAGE = 0.01;

    public Plan plan(Problem p, long millis) throws InterruptedException{
        return plan(p, millis, null, null, 0);
    }

    /** Computation time in milliseconds that a layout should get at least. */
    private static final double LAYOUT_TIME = 350;

    /**
     * Makes a new ground plan and a schedule.
     *
     * @param old a plan in progress whose schedule serves as a hint, may be null
     */
    private Plan plan(Problem p, long millis, Economy old, int[] hint, int round) throws InterruptedException{
        long begin = System.currentTimeMillis();
        Catalog cat = p.cat;
        int[] ore = p.oreTiles();
        double[] price = prices(p);
        Tech tech = new Tech(cat, ore, p.stock, null, p.core.unit);

        if(p.standing == null) p.standing = new Standing(p.grid);
        List<Placement> clears = vacate(p, tech), leftovers = withdraw(p);
        //without drills or belts there is still the unit, which mines and carries by hand
        List<Catalog.Drill> allowed = cat.belts.isEmpty() ? List.of() : drills(p, tech, ore);
        Sites sites = new Sites(p.grid, cat, allowed, (x, y, size) -> {
            Placement q = p.standing.at(x, y);
            return q != null && q.block instanceof Catalog.Drill && q.block.size == size;
        });
        Catalog.Core next = nextCore(p, tech);
        Layout base = inherit(p, next, sites);

        List<BlueprintBuilder.Side> used = BlueprintBuilder.standingSides(p.grid, cat, p.standing, SIDE_DEPTH), free = new ArrayList<>();
        BlueprintBuilder.reserve(base, used);
        if(cat.unloader != null && tech.affordable(cat.unloader, p.stock)){
            for(int dir : new int[]{2, 3, 0, 1}){
                boolean taken = false;
                for(BlueprintBuilder.Side o : used) taken |= o.dir == dir;
                BlueprintBuilder.Side s = new BlueprintBuilder.Side(dir, 1, SIDE_DEPTH);
                if(!taken && BlueprintBuilder.sideUsable(p.grid, s) && BlueprintBuilder.sideFree(base, s)) free.add(s);
            }
        }

        List<Variant> variants = new ArrayList<>();
        double small = cat.belt().capacity;
        boolean wide = false;
        for(Catalog.Belt b : cat.belts) if(b.capacity > small && tech.affordable(b, p.stock)) wide = true;
        double[] caps = wide ? new double[]{2, 1.4, 1} : new double[]{1.4, 1};
        int most = Math.min(2, free.size());
        for(int k = 0; k <= most; k++){
            for(int c = 0; c < caps.length; c++){
                //every combination of belt capacity and number of core sides, in an order that varies both early on
                Variant v = new Variant();
                v.capacity = small * caps[(c + k) % caps.length];
                v.sides = k == 0 ? Math.min(1, most) : k == 1 ? most : 0;
                if(k > 0 && v.sides == 1 && most == 1 || k == 2 && used.isEmpty() && !free.isEmpty()) continue;
                variants.add(v);
            }
        }
        //only as many designs as there is time for; the others get their turn in later rounds
        int count = (int)Math.max(1, Math.min(variants.size(), Math.round(millis * 0.5 * threads / LAYOUT_TIME)));
        count = Math.min(count, limitVariants);
        Collections.rotate(variants, -(round * count) % variants.size());
        variants = variants.subList(0, count);
        for(int k = 0; k < count; k++) variants.get(k).seed = seed * 31 + round * 101L + k;

        long layoutTime = Math.max(150, (long)(millis * 0.5 * threads / count));
        long roughTime = Math.max(60, (long)(millis * 0.2 * threads / count));
        List<Future<Plan>> futures = new ArrayList<>();
        for(Variant v : variants) futures.add(pool.submit(() -> variant(p, tech, base, next, used, free, price, v, layoutTime, roughTime, old, hint)));
        Plan best = null;
        for(Future<Plan> f : futures){
            Plan q = get(f);
            if(verbose && q != null) System.out.printf("variant %-28s value %.0f drills %d line slots %d core slots %d%n", q.bp.variant, q.value, q.bp.drills.size(), q.bp.lineSlots.size(), q.bp.coreSlots.size());
            if(q != null && (best == null || q.value > best.value)) best = q;
        }
        if(best == null) return null;
        //where the new plan uses a tile it replaces what is there anyway
        for(Placement q : leftovers) if(best.bp.layout.occ[p.grid.idx(q.x, q.y)] <= Layout.FREE) clears.add(q);
        clears.addAll(best.bp.clears);
        best.bp.clears = clears;
        long passed = repeatable ? (layoutTime + roughTime) * count / threads : System.currentTimeMillis() - begin;
        long left = Math.max(100, millis - passed);
        return polish(best, best.start, best.seq, left);
    }

    /**
     * Drills to plan with. Small ones cover the ore best and need no power; larger ones are for ore that is too hard for them, and
     * for places where such a drill stands already.
     */
    private static List<Catalog.Drill> drills(Problem p, Tech tech, int[] ore){
        Set<Integer> sizes = new TreeSet<>(Set.of(2));
        for(Placement q : p.standing.all()) if(q.block instanceof Catalog.Drill) sizes.add(q.block.size);
        List<Catalog.Drill> bySize = new ArrayList<>(p.cat.drills);
        bySize.sort(Comparator.comparingInt(d -> d.size));
        boolean[] minable = new boolean[ore.length];
        for(Catalog.Drill d : bySize){
            if(!tech.affordable(d, p.stock)) continue;
            boolean more = false;
            for(int i = 0; i < ore.length; i++) more |= ore[i] > 0 && d.canMine(i) && !minable[i];
            if(more && d.power > 0 && BlueprintBuilder.panel(p.cat, tech, p.stock) == null) more = false;
            if(!more && !sizes.contains(d.size)) continue;
            sizes.add(d.size);
            for(int i = 0; i < ore.length; i++) minable[i] |= d.canMine(i);
        }
        List<Catalog.Drill> out = new ArrayList<>();
        for(Catalog.Drill d : p.cat.drills) if(sizes.contains(d.size) && tech.affordable(d, p.stock)) out.add(d);
        return out;
    }

    /** Largest number of competing variants to try, and of attempts to improve each ground plan. */
    public int limitVariants = Integer.MAX_VALUE, limitLayouts = Integer.MAX_VALUE;

    private Plan variant(Problem p, Tech tech, Layout inherited, Catalog.Core next, List<BlueprintBuilder.Side> old, List<BlueprintBuilder.Side> free, double[] price, Variant v, long layoutTime, long roughTime, Economy before, int[] hint){
        Catalog cat = p.cat;
        Sites sites = inherited.sites;
        LayoutSearch.Params prm = new LayoutSearch.Params();
        prm.price = price;
        prm.target = targets(p, tech, sites);
        prm.capacity = v.capacity;
        prm.beltCost = v.beltCost;
        Catalog.Generator panel = BlueprintBuilder.panel(cat, tech, p.stock);
        if(panel != null) prm.powerCost = Prices.worth(panel.cost, price) / panel.power;
        prm.iterations = limitLayouts;
        prm.millis = layoutTime;
        prm.clock = new Clock(!repeatable);
        prm.seed = v.seed;
        List<Catalog.Crafter> recipes = new ArrayList<>();
        for(Catalog.Crafter c : cat.crafters) if(tech.affordable(c, p.stock) && tech.fed(c)) recipes.add(c);
        List<Catalog.Crafter> beside = new ArrayList<>(recipes);
        beside.removeIf(c -> !BlueprintBuilder.fitsBeside(cat, c));
        prm.beside = new Refinery(cat, beside, price, prm.costRate);
        List<BlueprintBuilder.Side> fresh = free.subList(0, v.sides), sides = new ArrayList<>(old);
        sides.addAll(fresh);
        if(!sides.isEmpty()){
            prm.atCore = new Refinery(cat, recipes, price, prm.costRate);
            prm.coreShare = 0.6;
            prm.supply = supply(p);
        }
        double[] need = cat.zero();
        prm.need = need;
        prm.needWorth = cat.zero();
        for(Demand d : p.demands){
            need[d.item] += d.rate;
            prm.needWorth[d.item] = Math.max(prm.needWorth[d.item], price[d.item] * NEEDED * d.weight);
        }
        Layout base = inherited.duplicate();
        BlueprintBuilder.reserve(base, fresh);
        LayoutSearch search = new LayoutSearch(p.grid, cat, sites, prm);
        SupplyPlanner supply = new SupplyPlanner(p, tech, search.tileCosts());
        prm.direct = supply.onlyDrills();
        for(BlueprintBuilder.Side s : sides) for(int o = 1; o <= s.depth; o++) for(int a = s.at - s.depth; a <= s.at + s.depth; a++){
            int[] t = BlueprintBuilder.sideTile(p.grid, s.dir, a, o);
            supply.avoid(t[0], t[1], 1);
        }
        supply.corridors(base);
        List<Integer> drills = new ArrayList<>();
        for(Placement q : p.plannedDrills){
            int s = sites.siteAt(q.x, q.y, q.block.size);
            if(s != -1) drills.add(s);
        }
        Layout l = search.run(base, p.plannedLines, drills);
        supply.sources(l);
        Plan plan = new Plan();
        plan.problem = p;
        plan.price = price;
        plan.bp = new BlueprintBuilder(p.grid, cat, tech, p.stock).build(l, sides, true, p.standing, supply, price);
        if(next != null) plan.bp.coreUpgrades.add(next);
        plan.bp.variant = v.toString();
        plan.start = start(p, plan.bp);
        Economy eco = plan.economy(plan.start);
        int[] start = before == null ? null : eco.translate(before, hint);
        Scheduler.Result r = new Scheduler(eco, v.seed, new Clock(!repeatable)).optimize(start, Integer.MAX_VALUE, roughTime);
        plan.seq = r.seq;
        plan.value = r.value;
        plan.evaluations = r.evaluations;
        return plan;
    }

    /** Items per second that the core can spare without any drills: what others bring, and what is there, spread over the time ahead. */
    private static double[] supply(Problem p){
        double[] r = p.cat.zero();
        for(int i = 0; i < r.length; i++){
            r[i] = Math.max(0, p.stock[i] - (p.reserve == null ? 0 : p.reserve[i])) / p.horizon;
            if(p.otherIncome != null) r[i] += Math.max(0, p.otherIncome[i]);
        }
        return r;
    }

    /** How much more the ground plan values items that are in demand, relative to their price. */
    private static final double NEEDED = 3;
    /** Tiles that factories at the core may extend from it. */
    private static final int SIDE_DEPTH = 2;

    /** Core that can replace the present one, or null if there is none or if something is in its way. */
    private static Catalog.Core nextCore(Problem p, Tech tech){
        Grid g = p.grid;
        for(Catalog.Core c : p.cat.cores){
            if(c.size <= g.coreSize || !tech.affordable(c, p.stock)) continue;
            int shift = shift(g, c);
            for(int y = g.coreY - shift; y < g.coreY - shift + c.size; y++){
                for(int x = g.coreX - shift; x < g.coreX - shift + c.size; x++) if(!g.isCore(x, y) && !g.usable(x, y)) return null;
            }
            for(Placement q : p.standing.all()){
                boolean over = q.x < g.coreX - shift + c.size && g.coreX - shift < q.x + q.block.size && q.y < g.coreY - shift + c.size && g.coreY - shift < q.y + q.block.size;
                if(over && !(q.block instanceof Catalog.Belt)) return null;
            }
            return c;
        }
        return null;
    }

    /** How far a larger core extends beyond the lower left corner of the present one. */
    private static int shift(Grid g, Catalog.Core c){
        return (c.size - 1) / 2 - (g.coreSize - 1) / 2;
    }

    /**
     * Makes the player's demands possible: what the agent has built on a demand tile, or beside a tile or consumer that would get
     * other items from it, is given up. Returns what has to be taken down for that.
     */
    private static List<Placement> vacate(Problem p, Tech tech){
        List<Placement> out = new ArrayList<>();
        Grid g = p.grid;
        int[] ground = new int[2];
        for(Demand d : p.demands){
            boolean tile = d.size == 0;
            if(tile && !SupplyPlanner.available(p, tech, d.item)) continue;
            int bx = tile ? d.x : d.bx, by = tile ? d.y : d.by, size = Math.max(1, d.size);
            for(Placement q : new ArrayList<>(p.standing.all())){
                if(q.block instanceof Catalog.Belt || q.block == p.cat.junction) continue;
                //on it, or edge to edge
                boolean x = q.x < bx + size && bx < q.x + q.block.size, y = q.y < by + size && by < q.y + q.block.size;
                boolean touches = x && (q.y + q.block.size == by || by + size == q.y) || y && (q.x + q.block.size == bx || bx + size == q.x);
                if(tile){
                    if(!(x && y) && !(touches && SupplyPlanner.spills(p.cat, q, d.item))) continue;
                }else{
                    if(!touches) continue;
                    if(q.block instanceof Catalog.Drill c && (!Sites.dominant(g, p.cat, c, q.x, q.y, ground) || ground[0] == d.item)) continue;
                    if(q.block instanceof Catalog.Crafter c && c.out[d.item] > 0) continue;
                    if(q.configKind == Placement.ITEM && q.configA == d.item || q.block instanceof Catalog.Generator || q.configKind == Placement.LINK) continue;
                }
                p.standing.remove(q);
                out.add(q);
                if(q.block == p.cat.bridge) cut(p, g.idx(q.x, q.y));
            }
            if(tile && g.in(d.x, d.y)) cut(p, g.idx(d.x, d.y));
        }
        return out;
    }

    /** Gives up the belts that led to demands which do not exist any more, and what fed them. Returns what can be taken down. */
    private static List<Placement> withdraw(Problem p){
        List<Placement> out = new ArrayList<>();
        Grid g = p.grid;
        List<Line> old = new ArrayList<>();
        for(Line l : p.lines) if(l.demand != -1 && !SupplyPlanner.valid(p, l)) old.add(l);
        p.lines.removeAll(old);
        Set<Integer> used = new HashSet<>();
        for(Line l : p.lines) for(int t : l.tiles) used.add(t);
        for(Line l : old){
            for(int t : l.tiles){
                Placement q = p.standing.at(t % g.w, t / g.w);
                if(q == null || q.block.size > 1 || used.contains(t)) continue;
                p.standing.remove(q);
                out.add(q);
            }
        }
        for(Placement q : new ArrayList<>(p.standing.all())){
            boolean needed = q.block == p.cat.router && used.contains(g.idx(q.x, q.y));
            if(q.block == p.cat.unloader || q.block == p.cat.sorter){
                if(q.configKind != Placement.ITEM) continue;
                for(Line l : p.lines) if(l.only == q.configA) for(int t : l.tiles) needed |= Math.abs(t % g.w - q.x) + Math.abs(t / g.w - q.y) == 1;
            }else if(q.block != p.cat.router) continue;
            if(needed) continue;
            p.standing.remove(q);
            out.add(q);
        }
        return out;
    }

    /** Gives up the belts from their beginning up to a tile, except for a belt that is meant to end there. */
    private static void cut(Problem p, int tile){
        for(int i = p.lines.size() - 1; i >= 0; i--){
            Line l = p.lines.get(i);
            for(int k = 0; k < l.length(); k++){
                if(l.tiles[k] != tile || l.join == Line.DEMAND && k == l.length() - 1) continue;
                Line rest = l.demand != -1 ? null : l.from(k + 1);
                if(rest == null) p.lines.remove(i);
                else p.lines.set(i, rest);
                break;
            }
        }
    }

    /** Ground plan with everything that stands already and has to be kept. */
    private static Layout inherit(Problem p, Catalog.Core next, Sites sites){
        Grid g = p.grid;
        Layout l = new Layout(g, sites);
        for(int t : p.handTile) if(t != -1) l.reserve(t % g.w, t / g.w, 1);
        for(Placement q : p.standing.all()){
            if(g.usable(q.x, q.y, q.block.size)) continue;
            l.keepOnly(q.x, q.y, q.block.size);
            if(q.block == p.cat.junction) l.fix(q.x, q.y);
        }
        Set<Integer> onLine = new HashSet<>();
        for(Line line : p.lines) for(int t : line.tiles) onLine.add(t);
        for(Placement q : p.standing.all()){
            if(q.block instanceof Catalog.Drill || q.block instanceof Catalog.Belt || onLine.contains(g.idx(q.x, q.y))) continue;
            l.reserve(q.x, q.y, q.block.size);
        }
        //the next larger core covers more ground; belts there are absorbed, anything else would be in the way
        if(next != null) l.beltsOnly(g.coreX - shift(g, next), g.coreY - shift(g, next), next.size);
        for(Line line : p.lines) if((line.demand == -1 || SupplyPlanner.valid(p, line)) && l.fits(line)) l.addLine(line);
        for(Placement q : p.standing.all()){
            if(!(q.block instanceof Catalog.Drill)) continue;
            int s = sites.siteAt(q.x, q.y, q.block.size);
            if(s != -1) l.addStanding(s);
        }
        for(Placement q : p.standing.all()){
            if(q.configKind == Placement.ITEM) l.addHands(q.x, q.y, q.configA);
            else if(q.block == p.cat.underflow || q.block == p.cat.router) l.addHands(q.x, q.y, -1);
        }
        return l;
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

    /** State of a blueprint at the time of the problem. */
    static Economy.Start start(Problem p, Blueprint bp){
        Economy.Start s = Economy.Start.fresh(bp, p.stock, p.core);
        s.capacity = p.capacity;
        s.byHand = p.byHand();
        if(p.otherIncome != null) s.otherIncome = p.otherIncome.clone();
        if(p.reserve != null) s.reserve = p.reserve.clone();
        return bp.survey(p.standing, s);
    }

    /** Improves the schedule of a plan from a given state, on all threads. */
    public Plan polish(Plan plan, Economy.Start from, int[] hint, long millis) throws InterruptedException{
        List<Future<Scheduler.Result>> futures = new ArrayList<>();
        for(int k = 0; k < threads; k++){
            long sd = seed * 1000 + k;
            futures.add(pool.submit(() -> new Scheduler(plan.economy(from), sd, new Clock(!repeatable)).optimize(hint, Integer.MAX_VALUE, millis)));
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
