package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.model.*;
import qm.plan.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * Lets the agent play on a map in the real engine. Arguments: map, radius of the allowed zone, seconds. With -Dqm.open=true the
 * first plan is carried out without corrections, which shows how good the predictions of the model are.
 */
public final class Play{
    /** Plans on the calling thread and hands the result over after as many ticks as planning took. */
    static final class ChargedBrain implements Agent.Brain{
        private Plan plan;
        private long due;
        long tick;
        /** Wall clock seconds per second that the same work takes with all processors. */
        double slowdown = 1;
        double spent;
        /** Seconds that a job is taken to last, NaN if that is to be measured. */
        double nominal = Double.NaN;

        @Override
        public void submit(Agent.Job job){
            long t0 = System.nanoTime();
            try{
                plan = job.run();
            }catch(InterruptedException e){
                throw new RuntimeException(e);
            }
            double took = Double.isNaN(nominal) ? (System.nanoTime() - t0) / 1e9 / slowdown : nominal;
            spent += took;
            due = tick + (long)(took * 60);
        }

        @Override
        public Plan poll(){
            if(plan == null || tick < due) return null;
            Plan p = plan;
            plan = null;
            return p;
        }

        @Override
        public boolean busy(){
            return plan != null;
        }

        @Override
        public void close(){
            plan = null;
        }
    }

    public static void main(String[] args){
        String map = args[0];
        int radius = Integer.parseInt(args[1]);
        int seconds = Integer.parseInt(args[2]);
        boolean open = Boolean.getBoolean("qm.open");
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            if(Integer.getInteger("qm.research") != null) Stress.research(new Random(Integer.getInteger("qm.research")));
            CoreBuild core = Team.sharded.core();
            //with a slowdown of 4, one thread stands in for four, so that several runs can share the machine
            int threads = Integer.getInteger("qm.threads", 4);
            double slowdown = Double.parseDouble(System.getProperty("qm.slowdown", "1"));
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            Planner planner = new Planner(pool, threads);
            planner.seed = Integer.getInteger("qm.seed", 1);
            planner.verbose = Boolean.getBoolean("qm.verbose");
            planner.limitVariants = Integer.getInteger("qm.variants", 99);
            planner.repeatable = Boolean.parseBoolean(System.getProperty("qm.repeatable", "true"));
            planner.limitLayouts = Integer.getInteger("qm.layouts", Integer.MAX_VALUE);
            Baseline rule = System.getProperty("qm.rule") == null ? null : Baseline.valueOf(System.getProperty("qm.rule").toUpperCase(Locale.ROOT));
            ChargedBrain brain = new ChargedBrain();
            brain.slowdown = slowdown;
            int[] now = {0};
            Agents agents = new Agents(team -> {
                Agent a = new Agent(team, Zone.ofWorld(), brain, q -> {
                    if(planner.repeatable) brain.nominal = q.millis / 1000.0;
                    q.millis = (long)(q.millis * slowdown);
                    return rule == null ? planner.answer(q) : rule.answer(planner, q);
                });
                a.horizon = Double.parseDouble(System.getProperty("qm.horizon", "600"));
                a.firstBudget = Double.parseDouble(System.getProperty("qm.first", open ? "3" : "1"));
                a.pause = open ? 1e9 : Double.parseDouble(System.getProperty("qm.pause", "12"));
                a.finish = Double.parseDouble(System.getProperty("qm.finish", "Infinity")) - now[0] / 60.0;
                if(Boolean.getBoolean("qm.log")) a.log = s -> System.out.printf("%7.1fs %s%n", now[0] / 60.0, s);
                return a;
            });
            Agent agent = agents.get(Team.sharded);
            agent.zone.rect(core.tile.x - radius, core.tile.y - radius, core.tile.x + radius, core.tile.y + radius, true);
            Catalog cat = CatalogReader.read(Team.sharded, Vars.state.rules);
            String prices = System.getProperty("qm.price", "");
            if(!prices.isEmpty()){
                agent.fixedPrices = cat.zero();
                Arrays.fill(agent.fixedPrices, Double.NaN);
                for(String s : prices.split(";")) agent.fixedPrices[Vars.content.item(s.split(":")[0]).id] = Double.parseDouble(s.split(":")[1]);
            }
            int every = Integer.getInteger("qm.every", 60);
            int size = core.block.size;
            Customers customers = new Customers(System.getProperty("qm.demand", ""), core, agent);
            Events events = new Events(System.getProperty("qm.events", ""), agents, customers);
            Plan first = null;
            int from = 0;
            //the planner's objective, measured on what really happens
            double discount = 0.7 / seconds, average = 0, served = 0;
            //time to think before the game begins, as when the player marks the area while the game is paused
            int lead = Integer.getInteger("qm.prepare", 0);
            for(agent.preparation = lead; agent.prepares(); brain.tick++) agent.prepare();
            long offset = brain.tick;
            for(int t = 0; t <= seconds * 60; t++){
                now[0] = t;
                brain.tick = offset + t;
                agent.update();
                Headless.tick();
                customers.update(t);
                events.update(t);
                agent = agents.get(Team.sharded);
                if(agent.log != null) customers.inspect(t);
                if(first == null && agent.plan() != null){
                    from = t;
                    first = agent.plan();
                    System.out.printf("plan after %.1fs: variant %s value %.0f steps %d evaluations %d%n", t / 60.0, first.bp.variant, first.value, first.steps.size(), first.evaluations);
                }
                double[] real = null;
                if(t % 60 == 0){
                    real = cat.zero();
                    core = Team.sharded.core();
                    for(int i = 0; i < real.length; i++) real[i] = core.items.get(i);
                    if(first != null){
                        average += Economy.worth(real, first.price, core.storageCapacity) * Math.exp(-discount * t / 60) * discount;
                        served += customers.credit(first.price) * Math.exp(-discount * t / 60) * discount;
                    }
                    if(t == seconds * 60){
                        double left = Economy.worth(real, first.price, core.storageCapacity), end = Math.exp(-discount * seconds), all = served + customers.credit(first.price) * end;
                        System.out.printf("SCORE %.0f (time average %.0f, final %.0f)%s%n", average + left * end, average, left, customers.isEmpty() ? "" : String.format(" + deliveries %.0f = %.0f", all, average + left * end + all));
                    }
                }
                if(t % (60 * every) == 0 && first != null && agent.plan() != null){
                    if(Boolean.getBoolean("qm.debug")) System.out.println("      " + agent.debug());
                    String more;
                    if(open) more = "predicted " + Inspect.vec(cat, PlanDemo.round(first.economy(first.start).stockAt(first.seq, (t - from) / 60.0)));
                    else more = "income " + Inspect.vec(cat, agent.plan().economy(agent.plan().start).income(agent.state()));
                    if(!open && agent.others() != null && Arrays.stream(agent.others()).anyMatch(v -> v != 0)) more += " | of others " + Inspect.vec(cat, agent.others());
                    System.out.printf("%5ds done %3d open %3d plans %d/%d failed %d worth %.0f | %s%s | %s%n", t / 60, agent.completed, agent.remaining(), agent.adopted, agent.rebuilt, agent.failed, Prices.worth(real, first.price), Inspect.vec(cat, real), core.block.size == size ? "" : " core " + core.block.name, more);
                    if(!customers.isEmpty()) System.out.println("       " + customers.report());
                }
            }
            if(Boolean.getBoolean("qm.check")) check(agent, customers, seconds * 60);
            if(Boolean.getBoolean("qm.maps")) customers.maps();
            if(Boolean.getBoolean("qm.world")) System.out.println(Customers.map(core.tile.x, core.tile.y, radius + 1));
            if(Boolean.getBoolean("qm.show")) PlanDemo.describe(open ? first : agent.plan());
            if(System.getProperty("qm.image") != null) LayoutDemo.render(agent.plan().bp.layout, agent.plan().bp, cat, new java.io.File(System.getProperty("qm.image") + "-" + map.replace('/', '-') + ".png"));
            System.out.printf("unit: building %.1fs mining %.1fs carrying %.1fs flushed %d mined %s | thinking %.1fs%n", agent.drone().building / 60.0, agent.drone().mining / 60.0, agent.drone().carrying / 60.0, agent.flushed, Arrays.toString(Arrays.copyOf(agent.drone().mined, 10)), brain.spent);
            if(events.outside + events.harmed > 0) System.out.println("RULES BROKEN: " + events.outside + " outside of the zone, " + events.harmed + " buildings of the player lost");
            pool.shutdownNow();
        });
    }

    /** Compares the steady state that the model predicts for what stands at the end with what really arrives at the core. */
    private static void check(Agent agent, Customers customers, int t){
        agent.stop();
        agent.preparation = 0;
        for(int k = 0; k < 120 * 60; k++, t++) step(agent, customers, t);
        Economy.Start state = agent.works().survey(agent.state());
        CoreBuild core = Team.sharded.core();
        double[] before = state.stock.clone(), model;
        for(int i = 0; i < before.length; i++) before[i] = state.stock[i] = core.items.get(i);
        Arrays.fill(state.carrying, false);
        model = agent.plan().economy(state).income(state);
        List<qm.plan.Placement> drills = new ArrayList<>();
        List<Integer> full = new ArrayList<>();
        Blueprint bp = agent.plan().bp;
        for(int i = 0; i < bp.drills.size(); i++){
            drills.add(state.drillLevel[i] < 0 ? null : bp.drills.get(i).placement(state.drillLevel[i]));
            full.add(0);
        }
        List<mindustry.world.blocks.production.GenericCrafter.GenericCrafterBuild> works = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for(int i = 0; i < bp.lineSlots.size(); i++){
            int r = state.lineSlot[i];
            if(r == -1) continue;
            Slot slot = bp.lineSlots.get(i);
            for(qm.plan.Placement o : slot.parts[r]) if(agent.works().origin(o).build instanceof mindustry.world.blocks.production.GenericCrafter.GenericCrafterBuild b){
                works.add(b);
                names.add(b.block.name + "@" + b.tile.x + "," + b.tile.y + " tree " + slot.tree + " line " + slot.line + "/" + slot.pos);
            }
        }
        for(int i = 0; i < bp.coreSlots.size(); i++){
            int r = state.coreSlot[i];
            if(r == -1) continue;
            for(qm.plan.Placement o : bp.coreSlots.get(i).parts[r]) if(agent.works().origin(o).build instanceof mindustry.world.blocks.production.GenericCrafter.GenericCrafterBuild b){
                works.add(b);
                names.add(b.block.name + "@" + b.tile.x + "," + b.tile.y + " core pair " + bp.coreSlots.get(i).pair + (state.coreSlotPanels[i] ? " panels" : ""));
            }
        }
        boolean[] wet = new boolean[drills.size()];
        int[] done = state.waterDone.clone();
        for(Blueprint.Water w : bp.waters) if(done[w.net]-- > 0) for(int d : w.drills) wet[d] = true;
        double[] got = customers.got();
        double[] power = new double[works.size()];
        float[] progress = new float[works.size()];
        int[] runs = new int[works.size()], blocked = new int[works.size()], hungry = new int[works.size()];
        for(int k = 0; k < 60 * 60; k++, t++){
            step(agent, customers, t);
            for(int i = 0; i < runs.length; i++){
                var b = works.get(i);
                if(b.progress < progress[i]) runs[i]++;
                progress[i] = b.progress;
                if(b.power != null) power[i] += b.power.status / 3600;
                if(!b.shouldConsume()) blocked[i]++;
                else if(b.efficiency <= 0) hungry[i]++;
            }
            for(int i = 0; i < drills.size(); i++){
                if(drills.get(i) == null) continue;
                var b = agent.works().origin(drills.get(i)).build;
                if(b != null && b.items.total() >= b.block.itemCapacity) full.set(i, full.get(i) + 1);
            }
        }
        for(int tree = -1; tree < bp.treeCount; tree++){
            StringBuilder sb = new StringBuilder();
            double raw = 0;
            for(int i = 0; i < drills.size(); i++){
                Blueprint.Drill d = bp.drills.get(i);
                int own = d.line == -1 ? -1 : bp.treeOf[d.line];
                if(own != tree || drills.get(i) == null) continue;
                double rate = d.rates[state.drillLevel[i]] * (wet[i] ? d.levels[state.drillLevel[i]].waterBoost : 1);
                raw += rate;
                sb.append(String.format(" %s@%d,%d:%.2f line %d/%d%s%s", Vars.content.item(d.item).name, d.x + bp.g.offX, d.y + bp.g.offY, rate, d.line, d.pos, full.get(i) > 60 ? " BLOCKED " + full.get(i) / 36 + "%" : "", wet[i] ? " water" : ""));
            }
            if(raw > 0) System.out.printf("tree %d%s raw %.2f capacity %.2f:%s%n", tree, tree >= 0 ? " root line " + bp.rootLine[tree] : "", raw, tree < 0 ? 0 : (state.treeBelts[tree] > 0 ? bp.fast : bp.basic).capacity, sb);
        }
        for(int i = 0; i < runs.length; i++) System.out.printf("factory %s: %.0f%% busy, output blocked %d%%, without input %d%%%s%n", names.get(i), 100 * runs[i] * ((mindustry.world.blocks.production.GenericCrafter)works.get(i).block).craftTime / 3600, blocked[i] / 36, hungry[i] / 36, works.get(i).power == null ? "" : String.format(", power %.0f%%", 100 * power[i]));
        StringBuilder sb = new StringBuilder("steady state, model/reality per minute:");
        for(int i = 0; i < before.length; i++){
            double real = core.items.get(i) - before[i];
            if(Math.abs(model[i]) > 0.02 || real != 0) sb.append(String.format(" %s %.0f/%.0f", Vars.content.item(i).name, model[i] * 60, real));
        }
        double[][] supply = agent.plan().economy(state).supply(state);
        sb.append(" | demands, asked/on belts in the model/arrived per minute:");
        double[] later = customers.got();
        for(int i = 0; i < got.length; i++){
            for(int k = 0; k < bp.demands.size(); k++) if(bp.demands.get(k).id == i + 1) sb.append(String.format(" %.0f/%.0f/%.0f", 60 * state.demandRate[k], 60 * state.demandRate[k] * supply[0][k], later[i] - got[i]));
        }
        System.out.println(sb);
    }

    private static void step(Agent agent, Customers customers, int t){
        agent.update();
        Headless.tick();
        customers.update(t);
    }
}
