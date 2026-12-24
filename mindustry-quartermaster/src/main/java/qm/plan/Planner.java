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
    static final class Variant{
        /** Items per second that one line may carry. */
        final double capacity;
        /** Number of sides of the core that are reserved for factories, in addition to those where some stand. */
        final int sides;

        Variant(double capacity, int sides){
            this.capacity = capacity;
            this.sides = sides;
        }

        @Override
        public String toString(){
            return String.format("cap %.1f sides %d", capacity, sides);
        }
    }

    /** What the ground plans of one round have in common. */
    private static final class Setting{
        final Problem p;
        final Tech tech;
        /** What stands already. */
        final Layout inherited;
        /** Core that can replace the present one, or null. */
        final Catalog.Core next;
        /** Sides of the core where factories stand, and others that could be used for some. */
        final List<BlueprintBuilder.Side> old, free = new ArrayList<>();
        final double[] price, target;
        /** What has to be taken down for the demands, and what can be if it is in the way. */
        final List<Placement> vacated, leftovers;

        Setting(Problem p){
            this.p = p;
            Catalog cat = p.cat;
            int[] ore = p.oreTiles();
            price = prices(p);
            tech = new Tech(cat, ore, p.stock, null, p.core.unit);

            if(p.standing == null) p.standing = new Standing(p.grid);
            vacated = vacate(p, tech);
            leftovers = withdraw(p);
            //without drills or belts there is still the unit, which mines and carries by hand
            List<Catalog.Drill> allowed = cat.belts.isEmpty() ? List.of() : drills(p, tech, ore);
            Sites sites = new Sites(p.grid, cat, allowed, (x, y, size) -> {
                Placement q = p.standing.at(x, y);
                return q != null && q.block instanceof Catalog.Drill && q.block.size == size;
            });
            next = nextCore(p, tech);
            inherited = inherit(p, next, sites);
            target = targets(p, tech, sites);

            old = BlueprintBuilder.standingSides(p.grid, cat, p.standing, SIDE_DEPTH);
            BlueprintBuilder.reserve(inherited, old);
            if(cat.unloader == null || !tech.affordable(cat.unloader, p.stock)) return;
            for(int dir : new int[]{2, 3, 0, 1}){
                boolean taken = false;
                for(BlueprintBuilder.Side o : old) taken |= o.dir == dir;
                BlueprintBuilder.Side s = new BlueprintBuilder.Side(dir, 1, SIDE_DEPTH);
                if(!taken && BlueprintBuilder.sideUsable(p.grid, s) && BlueprintBuilder.sideFree(inherited, s)) free.add(s);
            }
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
        /** Counts the questions about the ground plan, so that different designs get their turn. */
        public int round;
    }

    private static double[] prices(Problem p){
        return Prices.stockValue(p.cat, Prices.derive(p.cat, p.oreTiles(), p.fixedPrices), p.fixedPrices);
    }

    /** Improves the plan in progress or, if that is clearly better, replaces it by a new one that builds on what stands. */
    public Plan answer(Request q) throws InterruptedException{
        if(q.current == null) return plan(q.problem, q.millis, null, q.round);
        Plan now = q.current.rebase(q.problem, prices(q.problem));
        now.start = q.from;
        now.seq = q.rest;
        now.value = now.economy(now.start).simulate(now.seq, now.seq.length, now.steps);
        return q.rebuild ? plan(q.problem, q.millis, now, q.round) : polish(now, now.start, now.seq, q.millis);
    }

    /** By how much a new ground plan has to be better than the current one, to make up for errors of the model. */
    private static final double ADVANTAGE = 0.003;

    public Plan plan(Problem p, long millis) throws InterruptedException{
        return plan(p, millis, null, 0);
    }

    /** Shares of the time for the first ground plans, for the first schedule of each, and for the schedule of the best one in the end. */
    private static final double DESIGN = 0.3, ROUGH = 0.12, POLISH = 0.2;
    /** Computation time in milliseconds that is enough for a new layout, and for its first schedule. */
    private static final long LAYOUT_TIME = 350, SCHEDULE_TIME = 150;
    /** Milliseconds after which the threads compare what they have found, and those for the schedule of a changed ground plan. */
    private static final long SLICE = 150, REPAIR = 50;
    /** Typical nanoseconds that it takes to work out the details of a layout. */
    private static final long BUILD = 10_000_000;

    /**
     * Makes a new ground plan and a schedule. Several designs are drawn up first, with a rough idea of what ore, belts and factories
     * are worth. After that the best one is changed in small steps, and the simulation decides which of them to keep.
     *
     * @param current the plan in progress, which stays if nothing better is found; may be null
     */
    private Plan plan(Problem p, long millis, Plan current, int round) throws InterruptedException{
        long begin = System.currentTimeMillis();
        Setting s = new Setting(p);
        Catalog cat = p.cat;

        List<Variant> variants = new ArrayList<>();
        double small = cat.belt().capacity;
        boolean wide = false;
        for(Catalog.Belt b : cat.belts) if(b.capacity > small && s.tech.affordable(b, p.stock)) wide = true;
        double[] caps = wide ? new double[]{2, 1.4, 1} : new double[]{1.4, 1};
        int most = Math.min(2, s.free.size());
        for(int k = 0; k <= most; k++){
            for(int c = 0; c < caps.length; c++){
                //every combination of belt capacity and number of core sides, in an order that varies both early on
                int sides = k == 0 ? Math.min(1, most) : k == 1 ? most : 0;
                if(k > 0 && sides == 1 && most == 1 || k == 2 && s.old.isEmpty() && !s.free.isEmpty()) continue;
                variants.add(new Variant(small * caps[(c + k) % caps.length], sides));
            }
        }
        //only as many designs as there is time for; the others get their turn in later rounds
        int count = current != null ? Math.max(1, threads - 1) : (int)Math.max(1, Math.round(millis * 0.5 * threads / LAYOUT_TIME));
        count = Math.min(Math.min(count, variants.size()), limitVariants);
        double share = Math.min(1, threads / (double)count);
        long layoutTime = Math.min(LAYOUT_TIME, Math.max(150, (long)(millis * DESIGN * share)));
        long roughTime = Math.min(SCHEDULE_TIME, Math.max(60, (long)(millis * ROUGH * share)));
        long number = seed * 31 + round * 101L;
        List<Future<Plan>> futures = new ArrayList<>();
        //a design that has proved its worth already is a better start than most new ones
        if(current != null) futures.add(pool.submit(() -> keep(s, current)));
        for(int k = 0; k < count; k++){
            Variant v = variants.get((round * count + k) % variants.size());
            long sd = number + k;
            futures.add(pool.submit(() -> design(s, v, sd, layoutTime, roughTime, current)));
        }
        Plan best = null;
        for(Future<Plan> f : futures){
            Plan q = get(f);
            if(verbose) System.out.printf("variant %-16s value %.0f drills %d line slots %d core slots %d%n", q.bp.variant, q.value, q.bp.drills.size(), q.bp.lineSlots.size(), q.bp.coreSlots.size());
            if(best == null || q.value > best.value) best = q;
        }

        double first = best.value, least = current == null ? Double.NEGATIVE_INFINITY : Math.max(current.value, get(futures.get(0)).value);
        long nominal = (layoutTime + roughTime) * ((count + threads - 1) / threads) + (current == null ? 0 : REPAIR);
        for(int k = 1; ; k++){
            long passed = repeatable ? nominal : System.currentTimeMillis() - begin, slice = Math.min(Math.max(SLICE, millis / 20), (long)(millis * (1 - POLISH)) - passed);
            if(slice < REPAIR || s.inherited.sites.n == 0 || limitLayouts == 0) break;
            nominal += slice;
            futures.clear();
            Plan from = best;
            for(int t = 0; t < threads; t++){
                long sd = number * 1009 + k * 64L + t;
                futures.add(pool.submit(() -> climb(s, from, sd, slice)));
            }
            for(Future<Plan> f : futures){
                Plan q = get(f);
                if(q.value > best.value) best = q;
            }
        }
        if(verbose) System.out.printf("changes of the ground plan: value %.0f -> %.0f, present one %.0f%n", first, best.value, least);
        long left = Math.max(100, millis - (repeatable ? nominal : System.currentTimeMillis() - begin));
        if(current != null && best.value < least + Math.abs(least) * ADVANTAGE) return polish(current, current.start, current.seq, left);
        //where the new plan uses a tile it replaces what is there anyway
        List<Placement> clears = new ArrayList<>(s.vacated);
        for(Placement q : s.leftovers) if(best.bp.layout.occ[p.grid.idx(q.x, q.y)] <= Layout.FREE) clears.add(q);
        clears.addAll(best.bp.clears);
        best.bp.clears = clears;
        return polish(best, best.start, best.seq, left);
    }

    /** Makes a ground plan from nothing but what stands, and a first schedule for it. */
    private Plan design(Setting s, Variant v, long seed, long layoutTime, long roughTime, Plan current){
        Clock clock = new Clock(!repeatable);
        Draft d = new Draft(s, v, s.price, seed, clock);
        d.prm.iterations = limitLayouts;
        d.prm.millis = layoutTime;
        Plan r = d.finish(d.search.run(d.base, s.p.plannedLines, d.planned()));
        Economy eco = r.economy(r.start);
        int[] hint = current == null ? null : eco.translate(current.economy(current.start), current.seq);
        return scheduled(r, new Scheduler(eco, seed, clock).optimize(hint, Integer.MAX_VALUE, roughTime));
    }

    /** A plan made anew on the basis of what stands by now. Nothing must get lost, or else no other ground plan could compete with it. */
    public Plan again(Problem p, Plan current){
        return keep(new Setting(p), current);
    }

    /** The ground plan that is being carried out, on the basis of what stands by now. */
    private Plan keep(Setting s, Plan current){
        int sides = Math.max(0, Math.min(s.free.size(), current.sides - s.old.size()));
        Clock clock = new Clock(!repeatable);
        Draft d = new Draft(s, new Variant(current.variant.capacity, sides), s.price, seed, clock);
        Plan r = d.finish(d.search.assemble(d.base, s.p.plannedLines, d.planned()));
        return scheduled(r, adapt(r, current, seed, Double.NEGATIVE_INFINITY, clock));
    }

    /** Changes a plan in small steps for some time, and keeps those that make it better. */
    private Plan climb(Setting s, Plan from, long seed, long millis){
        Clock clock = new Clock(!repeatable);
        long end = clock.now() + millis * 1000000L;
        Rng rng = new Rng(seed);
        Plan best = from;
        double[] weight = weights(from);
        while(clock.now() < end){
            //somewhat different values lead to other ideas
            double[] price = s.price.clone();
            for(int i = 0; i < price.length; i++) price[i] *= Math.exp(rng.range(-0.4, 0.4));
            Draft d = new Draft(s, best.variant, price, rng.nextLong(), clock);
            Layout l = d.search.assemble(d.base, best.lines, best.drills);
            Plan q = d.finish(d.search.vary(l, d.base.lines.size(), Arrays.copyOf(weight, l.lines.size())));
            scheduled(q, adapt(q, best, rng.nextLong(), best.value - Math.abs(best.value) * PROMISING, clock));
            if(q.value <= best.value) continue;
            best = q;
            weight = weights(best);
        }
        return best;
    }

    /**
     * How promising it is to replace each line of a plan. It rarely works out for lines that others depend on, and most often for
     * those that the schedule makes little use of.
     */
    private static double[] weights(Plan p){
        Blueprint bp = p.bp;
        double[] w = new double[bp.lineCount];
        int[] drills = new int[w.length];
        Set<Integer> used = new HashSet<>();
        List<Economy.Step> steps = new ArrayList<>();
        p.economy(p.start).simulate(p.seq, p.seq.length, steps);
        for(Economy.Step t : steps) if(t.type == Economy.NEW) used.add(t.object);
        for(int i = 0; i < bp.drills.size(); i++){
            int l = bp.drills.get(i).line;
            if(l != -1 && !bp.drills.get(i).ghost) drills[l] += used.contains(i) || p.start.drillLevel[i] >= 0 ? 1 : -1;
        }
        for(int l = 0; l < w.length; l++) w[l] = drills[l] < 0 ? 12 : 4;
        for(int o : bp.parent) if(o != -1 && w[o] >= 4) w[o] /= 4;
        return w;
    }

    /** How much worse than the original a changed plan may be to begin with, so that it is worth improving its schedule. */
    private static final double PROMISING = 0.01;

    private Scheduler.Result adapt(Plan plan, Plan old, long seed, double floor, Clock clock){
        Economy eco = plan.economy(plan.start), before = old.economy(old.start);
        return new Scheduler(eco, seed, clock).adapt(eco.translate(before, old.seq), eco.additions(before), floor, REPAIR);
    }

    private static Plan scheduled(Plan plan, Scheduler.Result r){
        plan.seq = r.seq;
        plan.value = r.value;
        plan.evaluations = r.evaluations;
        return plan;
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

    /** A ground plan in the making. */
    private final class Draft{
        final Setting s;
        final Variant v;
        final Clock clock;
        final LayoutSearch.Params prm = new LayoutSearch.Params();
        final List<BlueprintBuilder.Side> sides;
        final Layout base;
        final LayoutSearch search;
        final SupplyPlanner supply;

        /** @param price what the search for a layout takes the items to be worth */
        Draft(Setting s, Variant v, double[] price, long seed, Clock clock){
            this.s = s;
            this.v = v;
            this.clock = clock;
            Problem p = s.p;
            Catalog cat = p.cat;
            prm.price = price;
            prm.target = s.target;
            prm.capacity = v.capacity;
            Catalog.Generator panel = BlueprintBuilder.panel(cat, s.tech, p.stock);
            if(panel != null) prm.powerCost = Prices.worth(panel.cost, price) / panel.power;
            prm.clock = clock;
            prm.seed = seed;
            List<Catalog.Crafter> recipes = new ArrayList<>();
            for(Catalog.Crafter c : cat.crafters) if(s.tech.affordable(c, p.stock) && s.tech.fed(c)) recipes.add(c);
            List<Catalog.Crafter> beside = new ArrayList<>(recipes);
            beside.removeIf(c -> !BlueprintBuilder.fitsBeside(cat, c));
            prm.beside = new Refinery(cat, beside, price, prm.costRate);
            List<BlueprintBuilder.Side> fresh = s.free.subList(0, v.sides);
            sides = new ArrayList<>(s.old);
            sides.addAll(fresh);
            if(!sides.isEmpty()){
                prm.atCore = new Refinery(cat, recipes, price, prm.costRate);
                prm.coreShare = 0.6;
                prm.supply = supply(p);
            }
            prm.need = cat.zero();
            prm.needWorth = cat.zero();
            for(Demand d : p.demands){
                prm.need[d.item] += d.rate;
                prm.needWorth[d.item] = Math.max(prm.needWorth[d.item], price[d.item] * NEEDED * d.weight);
            }
            base = s.inherited.duplicate();
            BlueprintBuilder.reserve(base, fresh);
            search = new LayoutSearch(p.grid, cat, base.sites, prm);
            supply = new SupplyPlanner(p, s.tech, search.tileCosts());
            prm.direct = supply.onlyDrills();
            for(BlueprintBuilder.Side q : sides) for(int o = 1; o <= q.depth; o++) for(int a = q.at - q.depth; a <= q.at + q.depth; a++){
                int[] t = BlueprintBuilder.sideTile(p.grid, q.dir, a, o);
                supply.avoid(t[0], t[1], 1);
            }
            supply.corridors(base);
        }

        /** The drills that are planned already: site and belt tile. */
        List<int[]> planned(){
            List<int[]> r = new ArrayList<>();
            for(Placement q : s.p.plannedDrills){
                int k = base.sites.siteAt(q.x, q.y, q.block.size);
                if(k != -1) r.add(new int[]{k, s.p.feeds.getOrDefault(s.p.grid.idx(q.x, q.y), -1)});
            }
            return r;
        }

        /** Works out the details of a layout. */
        Plan finish(Layout l){
            Plan r = new Plan();
            r.problem = s.p;
            r.price = s.price;
            r.variant = v;
            r.sides = sides.size();
            r.lines = new ArrayList<>(l.lines.subList(base.lines.size(), l.lines.size()));
            r.drills = new ArrayList<>();
            Set<Integer> old = new HashSet<>();
            for(int[] d : base.drills) old.add(d[0]);
            for(int[] d : l.drills) if(!old.contains(d[0])) r.drills.add(new int[]{d[0], d[1] < 0 ? -1 : d[1] % (s.p.grid.w * s.p.grid.h)});
            supply.sources(l);
            r.bp = new BlueprintBuilder(s.p.grid, s.p.cat, s.tech, s.p.stock).build(l, sides, true, s.p.standing, supply, s.price);
            if(s.next != null) r.bp.coreUpgrades.add(s.next);
            r.bp.variant = v.toString();
            r.start = start(s.p, r.bp);
            clock.spend(BUILD);
            return r;
        }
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
            if(s != -1) l.addStanding(s, p.feeds.getOrDefault(g.idx(q.x, q.y), -1));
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
        Plan r = plan.rebase(plan.problem, plan.price);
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
