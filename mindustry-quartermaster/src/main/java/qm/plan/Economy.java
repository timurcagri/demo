package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;
import java.util.stream.*;

/**
 * Fast forward model of the economy. Given a blueprint and an order in which to realize its parts, it computes when each part can
 * be paid for and what the player owns over time.
 *
 * <p>The model is a fluid simulation: production, transport and consumption are constant rates between events, an event being the
 * completion of something, a stock running empty or a stock reaching the core's capacity. The only builder is the agent's unit; it
 * mines by hand whenever it does not build. One simulation takes a few dozen microseconds, which is what makes it possible to
 * search over schedules instead of following rules of thumb.
 *
 * <p>Schedules are sequences of <em>tokens</em>. A token names a kind of step ("another copper drill on tree 2", "another silicon
 * smelter at the core"); its k-th occurrence stands for the k-th concrete object of that kind. Tokens that cannot be realized are
 * skipped, so every sequence is a valid schedule.
 */
public final class Economy{
    public static final int NEW = 0, UPGRADE = 1, FAST_BELT = 2, LINE_FACTORY = 3, CORE_FACTORY = 4, CORE_UPGRADE = 5, DEMAND = 6, CARRY = 7, WATER = 8;
    /** Seconds from completion of a drill until it reaches full speed. */
    private static final double WARMUP = 2.5;
    /** Seconds lost per step for flying and aiming. */
    private static final double STEP_OVERHEAD = 0.12;
    /** How much less the last unit that fits into the core is worth than the first one. */
    public static final double SATIATION = 0.6;
    /** How many later steps may be pulled forward while the next one is not affordable. */
    private static final int BACKFILL = 10;
    /** Value of an item that reaches a demand of the player, relative to one in the core. */
    public static final double DELIVERED = 12;
    /** Value per second of having a demand supplied by a belt, which keeps working whatever the unit does. */
    private static final double CONNECTED = 1;
    /** Largest share of the unit's time that may go into carrying items to demands. */
    private static final double MOST_CARRYING = 0.6;

    /** State from which the simulation starts. */
    public static final class Start{
        public double[] stock;
        /** Items per second from buildings that are not part of the plan. */
        public double[] otherIncome;
        /** Stock that must not be spent. */
        public double[] reserve;
        public Catalog.Core core;
        public int capacity;
        /** Items that the unit can reach for hand mining. */
        public boolean[] byHand;
        /** Current level per drill of the blueprint, -1 where nothing stands. */
        public int[] drillLevel;
        /** Index per line from which all further tiles are built; the line's length when nothing is. */
        public int[] lineBuilt;
        /** Which of the {@link Blueprint#wide} tiles of each tree have the faster belt, and how many tiles of either kind had it to begin with. */
        public int[] treeBelts;
        public int[][] fastBelts;
        /** Recipe per slot, -1 where nothing stands. */
        public int[] lineSlot, coreSlot;
        /** Power mode per core slot. */
        public boolean[] coreSlotPanels;
        /** Whether a way to feed the demands exists. */
        public boolean[] linkDone;
        /** Per demand of the blueprint: items per second that it takes, and seconds per item that is carried by hand (0: impossible). */
        public double[] demandRate, demandCarry;
        /** Per demand: whether the unit brings items there. */
        public boolean[] carrying;
        /** Per net of pipes: number of extensions that work, and what is missing for the next one; null if that is everything. */
        public int[] waterDone;
        public List<Placement>[] waterRest;

        @SuppressWarnings("unchecked")
        public static Start fresh(Blueprint bp, double[] stock, Catalog.Core core){
            Start s = new Start();
            s.stock = stock.clone();
            s.otherIncome = new double[stock.length];
            s.reserve = new double[stock.length];
            s.core = core;
            s.capacity = core.capacity;
            s.byHand = new boolean[stock.length];
            s.drillLevel = new int[bp.drills.size()];
            Arrays.fill(s.drillLevel, -1);
            s.lineBuilt = new int[bp.lineCount];
            for(int i = 0; i < bp.lineCount; i++) s.lineBuilt[i] = bp.layout.lines.get(i).length();
            s.treeBelts = new int[bp.treeCount];
            s.fastBelts = new int[3][bp.treeCount];
            s.lineSlot = new int[bp.lineSlots.size()];
            Arrays.fill(s.lineSlot, -1);
            s.coreSlot = new int[bp.coreSlots.size()];
            Arrays.fill(s.coreSlot, -1);
            s.coreSlotPanels = new boolean[bp.coreSlots.size()];
            s.linkDone = new boolean[bp.links.size()];
            s.demandRate = bp.demands.stream().mapToDouble(d -> d.rate).toArray();
            s.demandCarry = bp.demands.stream().mapToDouble(d -> d.carry).toArray();
            s.carrying = new boolean[bp.demands.size()];
            s.waterDone = new int[bp.waterNets];
            s.waterRest = new List[bp.waterNets];
            return s;
        }
    }

    /** A concrete step of a simulated schedule. */
    public static final class Step{
        public int type, token;
        /** Drill, tree, line slot, core slot, core index, link to a demand, demand, or extension of a net of pipes. */
        public int object;
        /** Drill level, belt level or recipe. */
        public int variant;
        /** Core factories: supplied by panels instead of the shared generator. */
        public boolean panels;
        /** Core upgrades: the new core. */
        public Catalog.Core core;
        public double start, finish;
        public double[] cost;
    }

    public final Blueprint bp;
    private final Catalog cat;
    /** Number of items in the compressed index and mapping to catalog ids. */
    public final int m;
    public final int[] item;
    private final int[] local;
    public final double[] price;
    public final double surplus;
    public double horizon, discount;

    //token table
    public int tokens;
    public int[] tType, tA, tB, tMax;

    //drill groups: tree, item and possible levels are equal within a group
    private int groups;
    private int[][] gDrills;
    private int[] gTree, gItem;
    /** Group of each drill. */
    private int[] groupOf;
    private int[] dLine, dPos, dTree, dItem;
    private double[] dLatency;
    /** Items per second for each level, without and with water. */
    private double[][] dRate, dWet, dBuild;
    private double[][][] dCost;

    //belts
    private final int lines;
    private int[] len, par, parPos;
    /** Per belt level: cumulative cost and build time of tiles, and number of tiles that have to be replaced to get there. */
    private double[][][] preCost, preTime;
    private int[][][] preWide;
    /** Whether a tree has tiles that need a certain level. */
    private boolean[][] widens;
    private double[] fastCost;
    private double fastTime;

    //factories
    private final int recipes;
    private double[][] rIn, rOut;
    private double[][][] slotCost;
    private double[][] slotTime;
    private double[][] coreCost;
    private double[] coreTime;
    private double[] unloaderCost, generatorCost;
    private double unloaderTime, generatorTime, generatorPower;
    /** Per core slot and recipe: cost and build time of the panels, null where there is no space for them. */
    private double[][][] panelCost;
    private double[][] panelTime;
    private boolean[] fuel;
    /** The present core and those that can follow it. */
    private final List<Catalog.Core> cores = new ArrayList<>();
    private double[][] upCost;
    private double[][] mineRate;
    private double[] buildSpeed;
    private int[] coreCap;

    //demands: a net is a set of demands for one item whose belts are connected with each other
    private final int nets, wishes;
    private int[] netItem, netTree, outNet, outLink, linkNet, linkTree;
    private double[] linkTime, linkLatency;
    private double[][] linkCost;
    private boolean[] demandTree;

    //water: indices of the extensions of each net, their costs, and the drills that have water at the start
    private int[][] nWater;
    private double[][] waterCost;
    private double[] waterTime;
    private boolean[] wetStart;

    //places where something takes items off a belt: the gate of line slot i is number i, the gate of link j number lineSlots + j
    /** What can happen to the items on a belt: a drill adds some, a gate takes some, another line begins or joins, see {@link #walk}. */
    private static final int DRILL = 0, GATE = 1, BEGIN = 2, BEHIND = 3, SIDE = 4, EVEN = 5;
    /** Added to the kind where the belt becomes faster only with the second level. */
    private static final int LATE = 8;
    /** Per tree: everything that happens from the far ends of the belts to the sink, as pairs of the kind and its object. */
    private int[][] course;
    /** Drill and share of its output per entry, an entry being a belt tile on which a drill puts items. */
    private int[] entryDrill;
    private double[] entryShare;
    /** Per demand: item, outlet or -1, rate, value per item, value per second of a belt, and seconds per item by hand. */
    private int[] wItem, wOutlet;
    private double[] wRate, wWorth, wBonus, wCarry;

    private final Start start;

    //simulation state
    private final double[] s, net, mine, inflow, reserve;
    /** Per tree and item: what arrives at the sink. */
    private double[] treeOut;
    /** Items per second on lines whose end has not been reached yet, and their totals. */
    private double[][] flows;
    private double[] totals;
    private final int[] level, lineBuilt, treeBelts;
    private final int[] waterDone;
    /** Drills that have water, and whether there are any. */
    private final boolean[] wet;
    private boolean flooded;
    private final int[] lineSlot, coreSlot;
    private boolean[] pairShared, pairGenerator, slotPanels;
    private double[] pairPower;
    private final int[] factories;
    private final double[] run;
    private double burn;
    private int coreIndex;
    private double cap;
    private final boolean[] linkOn, carry;
    /** Per net: what is asked for and what that is worth; the part that could be carried by hand and the time for it. */
    private double[] netNeed, netValue, netBonus, netHand, netTime;
    /** Per net: what belts bring, what has to come out of the core, and the part of that which is available. */
    private double[] onBelts, rest, netRun;
    /** Per tree: links that divert something from it. */
    private int[] tapped;
    private boolean[] netCore;
    /** Per item: demands without a belt, their value, the time to carry it all, and the available part. */
    private double[] handNeed, handWorth, handTime, handRun;
    /** Share of the unit's time that goes into carrying, and what it mines per second in the rest of the time. */
    private double busy;
    /** Fraction of what is to be carried for which there is time. */
    private double handed;
    private double[] hand;
    private final double[] handLeft;
    private double t, wealth, integral, credit;
    /** Whether anything takes items out of the core, so that stocks can run empty. */
    private boolean drains;

    //scratch for the step being prepared
    private final double[] cost;
    private double build;
    private int object, variant;
    /** Object that the next step must use, or -1 to take the first one available. */
    private int forced = -1;

    public Economy(Blueprint bp, Start start, double[] price, double surplus, double horizon, double discount){
        this.bp = bp;
        this.cat = bp.cat;
        this.start = start;
        this.surplus = surplus;
        this.horizon = horizon;
        this.discount = discount;

        //compress the item index to what the plan can touch
        int n = cat.itemCount();
        boolean[] used = new boolean[n];
        for(int i = 0; i < n; i++) used[i] = start.stock[i] > 0 || start.otherIncome[i] != 0 || start.byHand[i];
        for(Catalog.Block b : new Catalog.Block[]{bp.basic, bp.fast, cat.junction, cat.bridge}) if(b != null) mark(used, b.cost);
        for(Blueprint.Drill d : bp.drills){
            used[d.item] = true;
            for(Catalog.Drill l : d.levels) mark(used, l.cost);
        }
        for(Catalog.Crafter c : cat.crafters){
            mark(used, c.cost);
            mark(used, c.in);
            mark(used, c.out);
        }
        for(Catalog.Generator g : cat.generators) if(g.size == 1) mark(used, g.cost);
        if(cat.unloader != null) mark(used, cat.unloader.cost);
        for(Catalog.Core c : bp.coreUpgrades) mark(used, c.cost);
        for(SupplyPlanner.Link k : bp.links) for(Placement q : k.parts) mark(used, q.block.cost);
        for(Blueprint.Water w : bp.waters) for(Placement q : w.parts) mark(used, q.block.cost);
        for(Demand d : bp.demands) used[d.item] = true;
        int c = 0;
        local = new int[n];
        for(int i = 0; i < n; i++) local[i] = used[i] ? c++ : -1;
        m = c;
        item = new int[m];
        for(int i = 0; i < n; i++) if(used[i]) item[local[i]] = i;
        this.price = pack(price);

        lines = bp.lineCount;
        recipes = cat.crafters.size();
        s = new double[m];
        net = new double[m];
        mine = new double[m];
        arriving = new double[m];
        handLeft = new double[m];
        inflow = new double[m];
        cost = new double[m];
        reserve = pack(start.reserve);
        level = new int[bp.drills.size()];
        lineBuilt = new int[lines];
        treeBelts = new int[bp.treeCount];
        waterDone = new int[bp.waterNets];
        wet = new boolean[bp.drills.size()];
        lineSlot = new int[bp.lineSlots.size()];
        coreSlot = new int[bp.coreSlots.size()];
        factories = new int[recipes];
        run = new double[recipes];
        nets = bp.nets;
        wishes = bp.demands.size();
        linkOn = new boolean[bp.links.size()];
        carry = new boolean[wishes];
        treeOut = new double[bp.treeCount * m];

        compileBelts();
        compileDrills();
        compileWater();
        compileFactories();
        compileTokens();
    }

    private static void mark(boolean[] used, double[] v){
        for(int i = 0; i < v.length; i++) if(v[i] != 0) used[i] = true;
    }

    private double[] pack(double[] v){
        double[] r = new double[m];
        for(int i = 0; i < m; i++) r[i] = v[item[i]];
        return r;
    }

    public double[] unpack(double[] v){
        double[] r = cat.zero();
        for(int i = 0; i < m; i++) r[item[i]] = v[i];
        return r;
    }

    //region compilation

    private void compileBelts(){
        len = new int[lines];
        par = bp.parent;
        parPos = bp.parentPos;
        preCost = new double[3][lines][];
        preTime = new double[3][lines][];
        preWide = new int[3][lines][];
        widens = new boolean[3][bp.treeCount];
        for(int l = 0; l < lines; l++){
            int k = len[l] = bp.layout.lines.get(l).length();
            for(int v = 0; v < 3; v++){
                double[] c = preCost[v][l] = new double[(k + 1) * m], time = preTime[v][l] = new double[k + 1];
                int[] w = preWide[v][l] = new int[k + 1];
                for(int p = 0; p < k; p++){
                    Catalog.Block b = bp.belt(l, p, v).block;
                    for(int i = 0; i < m; i++) c[(p + 1) * m + i] = c[p * m + i] + b.cost[item[i]];
                    time[p + 1] = time[p] + b.buildSeconds;
                    boolean here = v > 0 && bp.wide[l][p] == v && b == bp.fast;
                    w[p + 1] = w[p] + (here ? 1 : 0);
                    widens[v][bp.treeOf[l]] |= here;
                }
            }
        }
        fastCost = bp.fast == null ? new double[m] : pack(bp.fast.cost);
        fastTime = bp.fast == null ? 0 : bp.fast.buildSeconds;
    }

    private void compileDrills(){
        int n = bp.drills.size();
        dLine = new int[n];
        dPos = new int[n];
        dTree = new int[n];
        dItem = new int[n];
        dLatency = new double[n];
        dRate = new double[n][];
        dWet = new double[n][];
        dBuild = new double[n][];
        dCost = new double[n][][];
        Map<String, List<Integer>> by = new LinkedHashMap<>();
        for(int i = 0; i < n; i++){
            Blueprint.Drill d = bp.drills.get(i);
            dLine[i] = d.line;
            dPos[i] = d.pos;
            dTree[i] = d.line == -1 ? -1 : bp.treeOf[d.line];
            dItem[i] = local[d.item];
            dRate[i] = d.rates;
            dWet[i] = d.rates.clone();
            for(int l = 0; l < d.levels.length; l++) dWet[i][l] *= d.levels[l].waterBoost;
            dLatency[i] = (d.line == -1 ? 0 : bp.distance(d.line, d.pos) / bp.basic.tilesPerSecond) + WARMUP;
            dBuild[i] = new double[d.levels.length];
            dCost[i] = new double[d.levels.length][];
            StringBuilder key = new StringBuilder().append(dTree[i]).append('/').append(d.item);
            for(int l = 0; l < d.levels.length; l++){
                dBuild[i][l] = d.levels[l].buildSeconds;
                dCost[i][l] = pack(d.levels[l].cost);
                if(d.power != null && d.power[l] != null){
                    double[] c = pack(Slot.cost(cat, d.power[l]));
                    for(int q = 0; q < m; q++) dCost[i][l][q] += c[q];
                    dBuild[i][l] += Slot.seconds(d.power[l]);
                }
                key.append('/').append(d.levels[l].id);
            }
            if(!d.ghost) by.computeIfAbsent(key.toString(), k -> new ArrayList<>()).add(i);
        }
        groups = by.size();
        gDrills = new int[groups][];
        groupOf = new int[bp.drills.size()];
        gTree = new int[groups];
        gItem = new int[groups];
        int g = 0;
        for(List<Integer> list : by.values()){
            gDrills[g] = order(list);
            for(int d : list) groupOf[d] = g;
            gTree[g] = dTree[list.get(0)];
            gItem[g] = dItem[list.get(0)];
            g++;
        }
    }

    /** Orders drills of a group by what each costs per unit of output, counting the belts that are still missing. */
    private int[] order(List<Integer> list){
        int[] built = new int[lines];
        for(int l = 0; l < lines; l++) built[l] = start.lineBuilt[l];
        List<Integer> rest = new ArrayList<>(list);
        int[] out = new int[list.size()];
        for(int k = 0; k < out.length; k++){
            int best = -1;
            double bestKey = 0;
            for(int d : rest){
                double c = Prices.worth(dCost[d][0], price);
                for(int l = dLine[d], p = dPos[d]; l != -1; p = parPos[l], l = par[l]) c += Math.max(0, built[l] - p);
                double key = (c + (start.drillLevel[d] >= 0 ? -1e6 : 0)) / dRate[d][dRate[d].length - 1];
                if(best == -1 || key < bestKey){
                    best = d;
                    bestKey = key;
                }
            }
            out[k] = best;
            rest.remove((Integer)best);
            for(int l = dLine[best], p = dPos[best]; l != -1; p = parPos[l], l = par[l]) built[l] = Math.min(built[l], p);
        }
        return out;
    }

    private void compileWater(){
        int n = bp.waters.size();
        nWater = new int[bp.waterNets][];
        waterCost = new double[n][];
        waterTime = new double[n];
        wetStart = new boolean[wet.length];
        for(int k = 0; k < nWater.length; k++){
            int net = k;
            nWater[k] = java.util.stream.IntStream.range(0, n).filter(i -> bp.waters.get(i).net == net).toArray();
            for(int q = 0; q < nWater[k].length; q++){
                int i = nWater[k][q];
                List<Placement> parts = q == start.waterDone[k] && start.waterRest[k] != null ? start.waterRest[k] : bp.waters.get(i).parts;
                waterCost[i] = pack(Slot.cost(cat, parts));
                waterTime[i] = Slot.seconds(parts);
                if(q < start.waterDone[k]) for(int d : bp.waters.get(i).drills) wetStart[d] = true;
            }
        }
    }

    private void compileFactories(){
        rIn = new double[recipes][];
        rOut = new double[recipes][];
        coreCost = new double[recipes][];
        coreTime = new double[recipes];
        rPower = new double[recipes];
        for(int r = 0; r < recipes; r++){
            Catalog.Crafter c = cat.crafters.get(r);
            rIn[r] = pack(c.in);
            rOut[r] = pack(c.out);
            rPower[r] = c.power;
            coreCost[r] = pack(c.cost);
            coreTime[r] = c.buildSeconds;
        }
        int ls = bp.lineSlots.size();
        slotCost = new double[ls][recipes][];
        slotTime = new double[ls][recipes];
        for(int i = 0; i < ls; i++){
            Slot slot = bp.lineSlots.get(i);
            for(int r = 0; r < recipes; r++){
                if(slot.parts[r] == null) continue;
                slotCost[i][r] = pack(Slot.cost(cat, slot.parts[r]));
                slotTime[i][r] = Slot.seconds(slot.parts[r]);
            }
        }
        compilePlaces();
        int pairs = 0;
        for(Slot slot : bp.coreSlots) pairs = Math.max(pairs, slot.pair + 1);
        pairShared = new boolean[pairs];
        pairGenerator = new boolean[pairs];
        pairPower = new double[pairs];
        slotPanels = new boolean[bp.coreSlots.size()];
        fuel = new boolean[m];
        beltFuel = new boolean[m];
        for(Catalog.Generator g : cat.generators) if(g.burn > 0 && g.size == 1) for(int i = 0; i < m; i++) beltFuel[i] |= g.fuel[item[i]];
        if(cat.unloader != null){
            unloaderCost = pack(cat.unloader.cost);
            unloaderTime = cat.unloader.buildSeconds;
        }
        panelCost = new double[bp.coreSlots.size()][recipes][];
        panelTime = new double[bp.coreSlots.size()][recipes];
        for(int i = 0; i < panelCost.length; i++){
            for(int r = 0; r < recipes; r++){
                List<Placement> p = bp.coreSlots.get(i).panels[r];
                if(p == null) continue;
                panelCost[i][r] = pack(Slot.cost(cat, p));
                panelTime[i][r] = Slot.seconds(p);
            }
        }
        for(Slot slot : bp.coreSlots){
            if(slot.generator == null) continue;
            Catalog.Generator g = (Catalog.Generator)slot.generator.block;
            generatorCost = pack(g.cost);
            generatorTime = g.buildSeconds;
            generatorPower = g.power;
            for(int i = 0; i < m; i++) fuel[i] = g.fuel[item[i]];
        }
        cores.add(start.core);
        for(Catalog.Core c : bp.coreUpgrades) if(c.size > start.core.size) cores.add(c);
        upCost = new double[cores.size()][];
        mineRate = new double[cores.size()][m];
        buildSpeed = new double[cores.size()];
        coreCap = new int[cores.size()];
        for(int i = 0; i < cores.size(); i++){
            Catalog.Core c = cores.get(i);
            upCost[i] = pack(c.cost);
            buildSpeed[i] = c.unit.buildSpeed;
            coreCap[i] = i == 0 ? start.capacity : c.capacity + Math.max(0, start.capacity - start.core.capacity);
            for(int q = 0; q < m; q++){
                double r = c.unit.mineRate[item[q]];
                mineRate[i][q] = start.byHand[item[q]] && !Double.isNaN(r) ? r * 0.92 : 0;
            }
        }
        compileDepth();
        compileDemands();
    }

    private void compileDemands(){
        demandTree = new boolean[bp.treeCount];
        netItem = new int[nets];
        netTree = new int[nets];
        netNeed = new double[nets];
        netValue = new double[nets];
        netBonus = new double[nets];
        netHand = new double[nets];
        netTime = new double[nets];
        netRun = new double[nets];
        onBelts = new double[nets];
        rest = new double[nets];
        netCore = new boolean[nets];
        handNeed = new double[m];
        handWorth = new double[m];
        handTime = new double[m];
        handRun = new double[m];
        wItem = new int[wishes];
        wOutlet = new int[wishes];
        wWorth = new double[wishes];
        wBonus = new double[wishes];
        wRate = start.demandRate;
        wCarry = start.demandCarry;
        Arrays.fill(wOutlet, -1);
        for(int i = 0; i < wishes; i++){
            Demand d = bp.demands.get(i);
            wItem[i] = local[d.item];
            wWorth[i] = DELIVERED * price[local[d.item]] * d.weight;
            wBonus[i] = CONNECTED * d.weight;
        }
        int outs = bp.outlets.size(), n = bp.links.size();
        outNet = new int[outs];
        outLink = new int[outs];
        Arrays.fill(outLink, -1);
        for(int i = 0; i < outs; i++){
            SupplyPlanner.Outlet o = bp.outlets.get(i);
            wOutlet[o.demand] = i;
            outNet[i] = o.net;
            demandTree[bp.treeOf[o.line]] = true;
            if(o.parent != -1) continue;
            netItem[o.net] = local[o.item];
            netTree[o.net] = bp.treeOf[o.line];
        }
        linkNet = new int[n];
        linkTree = new int[n];
        linkCost = new double[n][];
        linkTime = new double[n];
        linkLatency = new double[n];
        tapped = new int[bp.treeCount];
        for(int i = 0; i < n; i++){
            SupplyPlanner.Link k = bp.links.get(i);
            linkNet[i] = k.net;
            linkCost[i] = pack(Slot.cost(cat, k.parts));
            linkTime[i] = Slot.seconds(k.parts);
            linkLatency[i] = bp.distance(k.line, k.pos) / bp.basic.tilesPerSecond;
            linkTree[i] = k.trunk == -1 ? -1 : bp.treeOf[k.trunk];
            if(k.trunk != -1) tapped[linkTree[i]]++;
            if(k.outlet != -1) outLink[k.outlet] = i;
        }
    }

    /** Lists what happens to the items on their way along the belts of each tree. */
    private void compilePlaces(){
        int slots = bp.lineSlots.size(), n = slots + bp.links.size();
        List<List<int[]>> gates = new ArrayList<>(), feeds = new ArrayList<>(), joins = new ArrayList<>();
        for(int l = 0; l < lines; l++){
            gates.add(new ArrayList<>());
            feeds.add(new ArrayList<>());
            joins.add(new ArrayList<>());
        }
        for(int i = 0; i < n; i++){
            int l = i < slots ? bp.lineSlots.get(i).line : bp.links.get(i - slots).trunk;
            if(l != -1) gates.get(l).add(new int[]{i < slots ? bp.lineSlots.get(i).pos : bp.links.get(i - slots).trunkPos, i});
        }
        for(int l = 0; l < lines; l++) if(par[l] != -1) joins.get(par[l]).add(new int[]{parPos[l], l});
        List<Integer> of = new ArrayList<>();
        List<Double> share = new ArrayList<>();
        for(int d = 0; d < dLine.length; d++){
            if(dTree[d] == -1) continue;
            int[] e = bp.drills.get(d).entries;
            List<int[]> own = new ArrayList<>();
            for(int k = 0; k < e.length; k += 2) if(bp.treeOf[e[k]] == dTree[d]) own.add(new int[]{e[k], e[k + 1]});
            if(own.isEmpty()) own.add(new int[]{dLine[d], dPos[d]});
            for(int[] o : own){
                feeds.get(o[0]).add(new int[]{o[1], of.size()});
                of.add(d);
                share.add(1.0 / own.size());
            }
        }
        entryDrill = of.stream().mapToInt(i -> i).toArray();
        entryShare = share.stream().mapToDouble(v -> v).toArray();
        course = new int[bp.treeCount][];
        int deepest = 0;
        for(int k = 0; k < bp.treeCount; k++){
            List<Integer> out = new ArrayList<>();
            deepest = Math.max(deepest, walk(bp.rootLine[k], gates, feeds, joins, out));
            course[k] = out.stream().mapToInt(i -> i).toArray();
        }
        flows = new double[deepest + 1][m];
        totals = new double[deepest + 1];
    }

    /**
     * Appends what happens along a line, from its first tile to its end, including the lines that join it. On a full belt it matters
     * who comes first: what arrives from behind keeps moving, what comes from the side has to wait for a gap.
     *
     * @return how many lines begin within each other
     */
    private int walk(int l, List<List<int[]>> gates, List<List<int[]>> feeds, List<List<int[]>> joins, List<Integer> out){
        Line line = bp.layout.lines.get(l);
        int depth = 0;
        for(int k = 0; k < line.length(); k++){
            boolean straight = k == 0 || line.dirs[k] == line.dirs[k - 1];
            int late = bp.wide[l][k] == 2 ? LATE : 0;
            for(int pass = 0; pass < 2; pass++){
                for(int[] j : joins.get(l)){
                    if(j[0] != k) continue;
                    Line o = bp.layout.lines.get(j[1]);
                    boolean behind = o.dirs[o.length() - 1] == line.dirs[k];
                    if(behind != (pass == 0)) continue;
                    out.add(BEGIN);
                    out.add(j[1]);
                    depth = Math.max(depth, 1 + walk(j[1], gates, feeds, joins, out));
                    out.add((k == 0 ? EVEN : behind ? BEHIND : straight ? SIDE : EVEN) + late);
                    out.add(j[1]);
                }
                if(pass == 1) break;
                //a gate does not divert what comes from its sides
                for(int[] p : gates.get(l)) if(p[0] == k){
                    out.add(GATE + late);
                    out.add(p[1]);
                }
            }
            for(int[] e : feeds.get(l)) if(e[0] == k){
                out.add(DRILL + late);
                out.add(e[1]);
            }
        }
        return depth;
    }

    private void compileTokens(){
        List<int[]> list = new ArrayList<>();
        for(int g = 0; g < groups; g++){
            int levels = dRate[gDrills[g][0]].length;
            for(int l = 0; l < levels; l++){
                list.add(new int[]{NEW, g, l, gDrills[g].length});
                if(l > 0) list.add(new int[]{UPGRADE, g, l, gDrills[g].length});
            }
        }
        if(bp.fast != null){
            for(int k = 0; k < bp.treeCount; k++){
                int count = (widens[1][k] ? 1 : 0) + (widens[2][k] ? 1 : 0);
                if(count > 0) list.add(new int[]{FAST_BELT, k, 0, count});
            }
        }
        for(int k = 0; k < bp.sectionTree.length; k++){
            for(int r = 0; r < recipes; r++){
                int count = 0;
                for(Slot slot : bp.lineSlots) if(slot.section == k && slot.parts[r] != null) count++;
                if(count > 0) list.add(new int[]{LINE_FACTORY, k, r, count});
            }
        }
        for(int r = 0; r < recipes; r++){
            int count = 0, powered = 0;
            for(Slot slot : bp.coreSlots){
                if(slot.parts[r] != null) count++;
                if(slot.panels[r] != null) powered++;
            }
            if(count == 0) continue;
            double p = cat.crafters.get(r).power;
            if(p == 0 || generatorCost != null && p <= generatorPower) list.add(new int[]{CORE_FACTORY, 0, r, count});
            if(powered > 0) list.add(new int[]{CORE_FACTORY, 1, r, powered});
        }
        if(!bp.coreUpgrades.isEmpty()) list.add(new int[]{CORE_UPGRADE, 0, 0, cores.size() - 1});
        for(int i = 0; i < bp.links.size(); i++) list.add(new int[]{DEMAND, i, 0, 1});
        carryToken = new int[wishes];
        for(int i = 0; i < wishes; i++){
            carryToken[i] = wCarry[i] > 0 ? list.size() : -1;
            if(wCarry[i] > 0) list.add(new int[]{CARRY, i, 0, 1});
        }
        for(int k = 0; k < nWater.length; k++) list.add(new int[]{WATER, k, 0, nWater[k].length});

        //tokens have to mean the same for every state of a blueprint, so they do not depend on what stands
        tokens = list.size();
        dependencies(list);
        tType = new int[tokens];
        tA = new int[tokens];
        tB = new int[tokens];
        tMax = new int[tokens];
        for(int i = 0; i < tokens; i++){
            tType[i] = list.get(i)[0];
            tA[i] = list.get(i)[1];
            tB[i] = list.get(i)[2];
            tMax[i] = list.get(i)[3];
        }
    }

    /** Per demand: the token for the decision to bring items there by hand from now on, or -1. */
    private int[] carryToken;
    /** Tokens that depend on others: factories, drills with power, links to demands, deliveries by hand and water. */
    int[] factoryTokens;
    /** Per token and item: whether the step yields the item. */
    boolean[][] produces;
    /** Per token: items that it consumes, and as -i - 1 the materials that it is made of and that have no source at the start. */
    int[][] needs;
    private int[][][] producerCache;
    private int[] tokenTree;

    /** Finds out how steps depend on each other. */
    private void dependencies(List<int[]> list){
        int n = list.size();
        produces = new boolean[n][m];
        needs = new int[n][];
        tokenTree = new int[n];
        List<Integer> f = new ArrayList<>();
        boolean[] open = new boolean[m];
        for(int i = 0; i < m; i++) open[i] = start.stock[item[i]] < 1000 && start.otherIncome[item[i]] <= 0 && !start.byHand[item[i]];
        for(int t = 0; t < n; t++){
            int type = list.get(t)[0], a = list.get(t)[1], b = list.get(t)[2];
            boolean[] uses = new boolean[m];
            double[] made = null;
            tokenTree[t] = -1;
            if(type == NEW || type == UPGRADE){
                produces[t][gItem[a]] = gTree[a] == -1 || !demandTree[gTree[a]];
                tokenTree[t] = gTree[a];
                made = dCost[gDrills[a][0]][b];
                if(type == NEW && bp.drills.get(gDrills[a][0]).levels[b].power > 0) f.add(t);
            }else if(type == LINE_FACTORY || type == CORE_FACTORY){
                f.add(t);
                for(int i = 0; i < m; i++){
                    produces[t][i] = rOut[b][i] > 0;
                    uses[i] = rIn[b][i] > 0 || rPower[b] > 0 && (type == LINE_FACTORY || a == 0) && beltFuel[i];
                }
                if(type == LINE_FACTORY) tokenTree[t] = bp.sectionTree[a];
                made = coreCost[b].clone();
                if(type == CORE_FACTORY){
                    double[] p = null;
                    for(double[][] c : panelCost) if(a == 1 && c[b] != null) p = c[b];
                    for(int i = 0; i < m; i++) made[i] += unloaderCost[i] + (p == null ? 0 : p[i]);
                }
            }else if(type == CORE_UPGRADE){
                made = upCost.length > 1 ? upCost[1] : null;
            }else if(type == FAST_BELT){
                made = fastCost;
            }else if(type == DEMAND){
                f.add(t);
                uses[netItem[linkNet[a]]] = bp.links.get(a).outlet == -1;
                tokenTree[t] = linkTree[a];
                made = linkCost[a];
            }else if(type == CARRY){
                f.add(t);
                uses[wItem[a]] = true;
            }else if(type == WATER){
                //of no use without the drills that it is meant for
                f.add(t);
                int next = nWater[a][Math.min(start.waterDone[a], nWater[a].length - 1)];
                made = waterCost[next];
                if(bp.waters.get(next).drills.length > 0){
                    int d = bp.waters.get(next).drills[0];
                    uses[dItem[d]] = true;
                    tokenTree[t] = dTree[d];
                }
            }
            List<Integer> q = new ArrayList<>();
            for(int i = 0; i < m; i++) if(uses[i]) q.add(i);
            for(int i = 0; i < m; i++) if(made != null && made[i] > 0 && open[i]) q.add(-i - 1);
            needs[t] = q.stream().mapToInt(i -> i).toArray();
        }
        factoryTokens = f.stream().mapToInt(i -> i).toArray();
        producerCache = new int[(bp.treeCount + 1) * m][][];
        for(int k = -1; k < bp.treeCount; k++){
            for(int i = 0; i < m; i++){
                List<Integer> p = new ArrayList<>();
                for(int t = 0; t < n; t++) if(produces[t][i] && list.get(t)[0] != UPGRADE && (k == -1 || tokenTree[t] == k)) p.add(t);
                producerCache[(k + 1) * m + i] = new int[][]{p.stream().mapToInt(x -> x).toArray()};
            }
        }
    }

    /** Tokens that yield an item where a given step can use it: on the same belts if it stands beside a belt. */
    int[] producers(int i, int token, boolean ingredient){
        int k = ingredient && (tType[token] == LINE_FACTORY || tType[token] == DEMAND || tType[token] == WATER) ? tokenTree[token] : -1;
        return producerCache[(k + 1) * m + i][0];
    }

    //endregion
    //region simulation

    private void reset(){
        t = 0;
        integral = credit = wealth = created = 0;
        fade = 1;
        burn = panelShare = 0;
        powered = onPanels = 0;
        drains = false;
        coreIndex = 0;
        for(int i = 0; i < m; i++){
            s[i] = start.stock[item[i]];
            inflow[i] = start.otherIncome[item[i]];
        }
        setCapacity(coreCap[0]);
        System.arraycopy(start.drillLevel, 0, level, 0, level.length);
        System.arraycopy(start.lineBuilt, 0, lineBuilt, 0, lines);
        System.arraycopy(start.treeBelts, 0, treeBelts, 0, treeBelts.length);
        System.arraycopy(start.waterDone, 0, waterDone, 0, waterDone.length);
        System.arraycopy(wetStart, 0, wet, 0, wet.length);
        flooded = false;
        for(boolean b : wet) flooded |= b;
        Arrays.fill(treeOut, 0);
        Arrays.fill(factories, 0);
        Arrays.fill(lineSlot, -1);
        Arrays.fill(coreSlot, -1);
        Arrays.fill(pairShared, false);
        Arrays.fill(pairGenerator, false);
        Arrays.fill(pairPower, 0);
        System.arraycopy(start.linkDone, 0, linkOn, 0, linkOn.length);
        for(int d = 0; d < level.length; d++){
            if(dTree[d] == -1) inflow[dItem[d]] += rate(d);
        }
        System.arraycopy(start.lineSlot, 0, lineSlot, 0, lineSlot.length);
        for(int k = 0; k < bp.treeCount; k++) treeRates(k);
        for(int i = 0; i < coreSlot.length; i++) if(start.coreSlot[i] != -1) occupy(i, start.coreSlot[i], start.coreSlotPanels[i]);
        for(int i = 0; i < linkOn.length; i++) if(linkOn[i] && bp.links.get(i).core) drains = true;
        for(int i = 0; i < wishes; i++){
            carry[i] = start.carrying[i] && wCarry[i] > 0;
            drains |= carry[i];
        }
        connect();
        rates();
    }

    /** Items per second that a drill yields now. */
    private double rate(int d){
        return level[d] < 0 ? 0 : (wet[d] ? dWet : dRate)[d][level[d]];
    }

    /** Recomputes what a tree delivers, by following the items along the belts. */
    private void treeRates(int k){
        int o = k * m, top = 0;
        boolean sink = !demandTree[k];
        if(sink) for(int i = 0; i < m; i++) inflow[i] -= treeOut[o + i];
        double early = treeBelts[k] > 0 ? bp.fast.capacity : bp.basic.capacity, late = treeBelts[k] > 1 ? bp.fast.capacity : bp.basic.capacity, total = 0;
        double[] f = flows[0];
        Arrays.fill(f, 0);
        int[] ops = course[k];
        for(int q = 0; q < ops.length; q += 2){
            int x = ops[q + 1], op = ops[q] % LATE;
            double c = ops[q] < LATE ? early : late;
            switch(op){
                case DRILL -> {
                    int d = entryDrill[x];
                    if(level[d] < 0) continue;
                    double r = Math.min(c - total, rate(d) * entryShare[x]);
                    if(r <= 0) continue;
                    f[dItem[d]] += r;
                    total += r;
                }
                case GATE -> {
                    double sum = 0;
                    if(x < lineSlot.length){
                        if(lineSlot[x] == -1) continue;
                        refine(x, lineSlot[x], f);
                    }else{
                        int j = x - lineSlot.length, w = linkNet[j];
                        if(!linkOn[j]) continue;
                        double take = Math.max(0, Math.min(netNeed[w] - onBelts[w], f[netItem[w]]));
                        onBelts[w] += take;
                        f[netItem[w]] -= take;
                    }
                    for(int i = 0; i < m; i++) sum += f[i];
                    total = Math.min(c, scale(f, sum, c));
                }
                case BEGIN -> {
                    totals[top++] = total;
                    f = flows[top];
                    Arrays.fill(f, 0);
                    total = 0;
                }
                default -> {
                    double[] g = flows[--top];
                    double main = totals[top];
                    if(main + total > c){
                        double least = op == BEHIND ? total : op == SIDE ? 0 : Math.min(total, c / 2);
                        total = scale(f, total, Math.max(least, c - main));
                        main = scale(g, main, c - total);
                    }
                    for(int i = 0; i < m; i++) g[i] += f[i];
                    f = g;
                    total += main;
                }
            }
        }
        System.arraycopy(f, 0, treeOut, o, m);
        if(sink) for(int i = 0; i < m; i++) inflow[i] += f[i];
    }

    /** Reduces a mixture to what there is room for and returns its new total. */
    private double scale(double[] flow, double total, double room){
        if(total <= room) return total;
        double x = Math.max(0, room) / total;
        for(int i = 0; i < m; i++) flow[i] *= x;
        return total * x;
    }

    /** Lets a factory beside a belt work with what comes along. */
    private void refine(int slot, int r, double[] f){
        int fi = -1;
        double b = bp.lineSlots.get(slot).burn[r], x = 1, got = 0;
        if(b > 0){
            for(int i = 0; i < m; i++) if(beltFuel[i] && (fi == -1 || f[i] > f[fi])) fi = i;
            if(fi != -1) got = Math.min(b, f[fi]);
            x = got / b;
        }
        for(int i = 0; i < m; i++) if(rIn[r][i] > 0) x = Math.min(x, (f[i] - (i == fi ? got : 0)) / rIn[r][i]);
        for(int i = 0; i < m; i++) f[i] += x * (rOut[r][i] - rIn[r][i]) - (i == fi ? got : 0);
    }

    private boolean[] beltFuel;

    /** Finds out which demands are connected and what they ask for. */
    private void connect(){
        if(wishes == 0) return;
        Arrays.fill(netNeed, 0);
        Arrays.fill(netValue, 0);
        Arrays.fill(netBonus, 0);
        Arrays.fill(netHand, 0);
        Arrays.fill(netTime, 0);
        Arrays.fill(netCore, false);
        Arrays.fill(handNeed, 0);
        Arrays.fill(handWorth, 0);
        Arrays.fill(handTime, 0);
        for(int j = 0; j < linkOn.length; j++) if(linkOn[j] && bp.links.get(j).core) netCore[linkNet[j]] = true;
        for(int w = 0; w < wishes; w++){
            double rate = wRate[w];
            if(wOutlet[w] != -1 && connected(wOutlet[w])){
                int k = outNet[wOutlet[w]];
                netNeed[k] += rate;
                netValue[k] += rate * wWorth[w];
                netBonus[k] += wBonus[w];
                if(carry[w]){
                    netHand[k] += rate;
                    netTime[k] += rate * wCarry[w];
                }
            }else if(carry[w]){
                int i = wItem[w];
                handNeed[i] += rate;
                handWorth[i] += rate * wWorth[w];
                handTime[i] += rate * wCarry[w];
            }
        }
    }

    private boolean connected(int o){
        while(true){
            SupplyPlanner.Outlet x = bp.outlets.get(o);
            if(x.parent == -1) return lineBuilt[x.line] < len[x.line];
            if(!linkOn[outLink[o]]) return false;
            o = x.parent;
        }
    }

    /** Serves the demands from drills beside their belts and from taps, before anything reaches the core. */
    private void taps(){
        for(int k = 0; k < nets; k++) onBelts[k] = Math.min(netNeed[k], treeOut[netTree[k] * m + netItem[k]]);
        for(int k = 0; k < bp.treeCount; k++) if(tapped[k] > 0) treeRates(k);
        //the core has to provide the rest: on the belt if there is an unloader, otherwise by hand
        for(int k = 0; k < nets; k++) rest[k] = netNeed[k] <= 0 ? 0 : (netNeed[k] - onBelts[k]) * (netCore[k] ? 1 : netHand[k] / netNeed[k]);
    }

    /** Hands out what the core provides to demands, as far as it is available. */
    private void deliver(){
        double time = 0;
        for(int k = 0; k < nets; k++) if(!netCore[k] && netHand[k] > 0) time += rest[k] * netRun[k] * netTime[k] / netHand[k];
        for(int i = 0; i < m; i++) time += handTime[i] * handRun[i];
        double f = handed = time > MOST_CARRYING ? MOST_CARRYING / time : 1;
        busy = time * f;
        for(int k = 0; k < nets; k++){
            if(netNeed[k] <= 0) continue;
            double got = rest[k] * netRun[k] * (netCore[k] ? 1 : f), all = Math.min(1, (onBelts[k] + got) / netNeed[k]);
            net[netItem[k]] -= got;
            if(netCore[k]) onBelts[k] += got;
            demandValue += netValue[k] * all + netBonus[k] * Math.min(1, onBelts[k] / netNeed[k]);
        }
        for(int i = 0; i < m; i++){
            if(handNeed[i] <= 0) continue;
            net[i] -= handNeed[i] * handRun[i] * f;
            demandValue += handWorth[i] * handRun[i] * f;
        }
    }

    /**
     * Net change per second of every stock, given which inputs have run out. Items are visited from raw materials to products, so
     * that a shortage has already reduced the output of a factory by the time its products are distributed; every consumer of a
     * scarce item gets the same fraction of what it asks for. That never hands out more than there is.
     */
    private void rates(){
        demandValue = busy = 0;
        if(wishes > 0){
            taps();
            Arrays.fill(netRun, 1);
            Arrays.fill(handRun, 1);
        }
        System.arraycopy(inflow, 0, net, 0, m);
        if(drains) consume();
        if(wishes > 0) deliver();
        handRates();
    }

    /** What the unit mines per second while it does not carry anything. */
    private void handRates(){
        hand = mineRate[coreIndex];
        if(busy == 0) return;
        for(int i = 0; i < m; i++) handLeft[i] = hand[i] * (1 - busy);
        hand = handLeft;
    }

    /** Runs the factories and divides scarce items among everything that needs them. */
    private void consume(){
        System.arraycopy(net, 0, arriving, 0, m);
        Arrays.fill(run, 1);
        double fire = 1;
        int fi = -1;
        if(burn > 0){
            for(int i = 0; i < m; i++) if(fuel[i] && (fi == -1 || s[i] > s[fi] || s[i] == s[fi] && arriving[i] > arriving[fi])) fi = i;
            if(fi == -1) fire = 0;
            else if(s[fi] <= 1e-6){
                double need = burn, have = Math.max(0, arriving[fi]);
                for(int r = 0; r < recipes; r++) need += factories[r] * rIn[r][fi];
                fire = Math.min(1, have / need);
            }
            for(int r = 0; r < recipes; r++) if(rPower[r] > 0) run[r] = Math.min(1, fire + (1 - fire) * panelShare);
        }
        for(int q = 0; q < m; q++){
            int i = depthOrder[q];
            if(s[i] > 1e-6) continue;
            double need = i == fi ? burn * fire : 0, have = arriving[i];
            for(int r = 0; r < recipes; r++){
                if(factories[r] == 0) continue;
                need += factories[r] * run[r] * rIn[r][i];
                have += factories[r] * run[r] * rOut[r][i];
            }
            if(wishes > 0){
                need += handNeed[i];
                for(int k = 0; k < nets; k++) if(netItem[k] == i) need += rest[k];
            }
            if(need <= have + 1e-9) continue;
            double f = Math.max(0, have) / need;
            for(int r = 0; r < recipes; r++) if(rIn[r][i] > 0) run[r] *= f;
            if(i == fi){
                //the generators were already limited to their share; the rest of the shortage hits the furnaces
                for(int r = 0; r < recipes; r++) if(rPower[r] > 0) run[r] *= f;
                fire *= f;
            }
            if(wishes > 0){
                handRun[i] *= f;
                for(int k = 0; k < nets; k++) if(netItem[k] == i) netRun[k] *= f;
            }
        }
        for(int r = 0; r < recipes; r++){
            double x = factories[r] * run[r];
            if(x > 0) for(int i = 0; i < m; i++) net[i] += x * (rOut[r][i] - rIn[r][i]);
        }
        if(fi != -1) net[fi] -= burn * fire;
    }

    /** What reaches the core, after the taps. */
    private final double[] arriving;
    private int[] depthOrder;
    private double[] rPower;

    /** Sorts items so that the ingredients of a product come before it. */
    private void compileDepth(){
        int[] depth = new int[m];
        for(int pass = 0; pass < m; pass++){
            for(int r = 0; r < recipes; r++){
                int d = 0;
                for(int i = 0; i < m; i++) if(rIn[r][i] > 0) d = Math.max(d, depth[i] + 1);
                for(int i = 0; i < m; i++) if(rOut[r][i] > 0) depth[i] = Math.min(m, Math.max(depth[i], d));
            }
        }
        Integer[] order = new Integer[m];
        for(int i = 0; i < m; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingInt(i -> depth[i]));
        depthOrder = new int[m];
        for(int i = 0; i < m; i++) depthOrder[i] = order[i];
    }

    private double demandValue;
    /** Fraction of powered core factories that run on panels. */
    private double panelShare;
    private int powered, onPanels;

    /** Lets time pass at the current rates. {@link #mine} holds what the unit mines meanwhile. */
    private void advance(double dt){
        for(int guard = 0; dt > 1e-9 && guard < 200; guard++){
            //a segment ends when a stock runs empty (then factories slow down) or fills up (then its value stops growing)
            double h = dt;
            boolean event = false;
            for(int i = 0; i < m; i++){
                double r = net[i] + mine[i], a = s[i];
                if(r < 0){
                    if(a > 1e-6 && a < -r * h && drains){
                        h = a / -r;
                        event = true;
                    }
                }else if(a < cap && a + r * h > cap){
                    h = (cap - a) / r;
                    event = false;
                }
            }
            if(probe == null && t + h >= probeTime){
                double[] at = new double[m];
                for(int i = 0; i < m; i++) at[i] = Math.min(cap, s[i] + (net[i] + mine[i]) * (probeTime - t));
                probe = unpack(at);
            }
            //within the segment, wealth is a quadratic function of time: wealth + c1 * t + c2 * t^2
            double c1 = 0, c2 = 0, over = demandValue;
            for(int i = 0; i < m; i++){
                double r = net[i] + mine[i], a = s[i];
                if(r == 0) continue;
                if(r > 0 && a >= cap - 1e-9){
                    over += surplusPrice(i) * r;
                    continue;
                }
                if(r < -1e-6 && a <= 1e-6 && drains) created -= r * h;
                c1 += price[i] * (1 - 2 * bend * a) * r;
                c2 -= price[i] * bend * r * r;
                s[i] = a + r * h;
            }
            //exact integrals of 1, t and t^2 under the discount
            double x = discount * h, e, m0, m1, m2;
            if(x < 0.02){
                e = 1 - x * (1 - x * (0.5 - x / 6));
                m0 = h * (1 - x * (0.5 - x / 6));
                m1 = h * h * (0.5 - x * (1 / 3.0 - x / 8));
                m2 = h * h * h * (1 / 3.0 - x * (0.25 - x / 10));
            }else{
                e = Math.exp(-x);
                m0 = (1 - e) / discount;
                m1 = (1 - e * (1 + x)) / (discount * discount);
                m2 = (2 - e * (2 + x * (2 + x))) / (discount * discount * discount);
            }
            integral += fade * (wealth * m0 + c1 * m1 + c2 * m2);
            credit += fade * over * m0;
            wealth += h * (c1 + h * c2);
            fade *= e;
            t += h;
            dt -= h;
            if(event) rates();
        }
    }

    /** Amount of items that shortages have not been accounted for since the start; stays near zero unless the model is broken. */
    double created;
    /** Discount factor at the current time, and curvature of the value of a stock. */
    private double fade, bend;

    /** Value of a stock. Each further unit is worth a little less, down to {@code 1 - SATIATION} of the price in a full core. */
    private double worth(int i, double amount){
        double a = Math.min(amount, cap);
        return price[i] * a * (1 - bend * a);
    }

    /** Value of everything in a core, by the same measure that the planner optimizes. */
    public static double worth(double[] stock, double[] price, double capacity){
        double w = 0;
        for(int i = 0; i < stock.length; i++){
            double a = Math.min(stock[i], capacity);
            w += price[i] * a * (1 - SATIATION / (2 * capacity) * a);
        }
        return w;
    }

    private void setCapacity(double c){
        cap = c;
        bend = SATIATION / (2 * cap);
        wealth = 0;
        for(int i = 0; i < m; i++) wealth += worth(i, s[i]);
    }

    /** Value of an item that arrives when the core is full: income the player could use, but intermediates are simply lost. */
    private double surplusPrice(int i){
        return cat.items[item[i]].buildable ? price[i] * surplus : 0;
    }

    /** Fills {@link #cost}, {@link #build}, {@link #object} and {@link #variant} for the next object of a token. */
    private boolean prepare(int token){
        Arrays.fill(cost, 0);
        build = 0;
        int a = tA[token], b = tB[token];
        variant = b;
        switch(tType[token]){
            case NEW -> {
                int d = -1;
                if(forced != -1) d = level[forced] == -1 ? forced : -1;
                else d = pick(gDrills[a], -1, -1);
                if(d == -1) return false;
                object = d;
                add(dCost[d][b]);
                build = dBuild[d][b];
                belts(dLine[d], dPos[d]);
            }
            case UPGRADE -> {
                int d = -1;
                if(forced != -1) d = level[forced] >= 0 && level[forced] < b ? forced : -1;
                else d = pick(gDrills[a], 0, b - 1);
                if(d == -1) return false;
                object = d;
                add(dCost[d][b]);
                build = dBuild[d][b];
            }
            case FAST_BELT -> {
                int next = treeBelts[a] + 1;
                if(next == 1 && !widens[1][a]) next++;
                if(next > 2 || !widens[next][a]) return false;
                int count = -start.fastBelts[next][a];
                for(int l = 0; l < lines; l++) if(bp.treeOf[l] == a) count += preWide[next][l][len[l]] - preWide[next][l][Math.min(len[l], lineBuilt[l])];
                if(count == 0) return false;
                object = a;
                variant = next;
                for(int i = 0; i < m; i++) cost[i] = fastCost[i] * count;
                build = fastTime * count;
            }
            case LINE_FACTORY -> {
                object = -1;
                for(int j = 0; j < lineSlot.length; j++){
                    if(lineSlot[j] == -1 && slotCost[j][b] != null && bp.lineSlots.get(j).section == a && (forced == -1 || forced == j)){
                        object = j;
                        break;
                    }
                }
                if(object == -1) return false;
                add(slotCost[object][b]);
                build = slotTime[object][b];
                belts(bp.lineSlots.get(object).line, bp.lineSlots.get(object).pos);
            }
            case CORE_FACTORY -> {
                object = -1;
                double p = cat.crafters.get(b).power;
                for(int j = 0; j < coreSlot.length; j++){
                    Slot slot = bp.coreSlots.get(j);
                    if(coreSlot[j] != -1 || slot.parts[b] == null || forced != -1 && forced != j) continue;
                    if(a == 0 ? p > 0 && pairPower[slot.pair] + p > generatorPower + 1e-6 : panelCost[j][b] == null) continue;
                    object = j;
                    break;
                }
                if(object == -1) return false;
                int pair = bp.coreSlots.get(object).pair;
                add(coreCost[b]);
                build = coreTime[b];
                if(!pairShared[pair]){
                    add(unloaderCost);
                    build += unloaderTime;
                }
                if(p > 0 && a == 0 && !pairGenerator[pair]){
                    add(generatorCost);
                    build += generatorTime;
                }
                if(a == 1){
                    add(panelCost[object][b]);
                    build += panelTime[object][b];
                }
            }
            case CORE_UPGRADE -> {
                if(coreIndex + 1 >= upCost.length) return false;
                object = coreIndex + 1;
                add(upCost[object]);
                build = 0.1;
            }
            case DEMAND -> {
                if(linkOn[a]) return false;
                SupplyPlanner.Link k = bp.links.get(a);
                if(k.outlet != -1 && !connected(bp.outlets.get(k.outlet).parent)) return false;
                object = a;
                add(linkCost[a]);
                build = linkTime[a];
                if(k.trunk != -1) belts(k.trunk, k.trunkPos);
                belts(k.line, k.pos);
            }
            case CARRY -> {
                //costs nothing at once, but time and items from now on
                object = a;
                return !carry[a];
            }
            case WATER -> {
                if(waterDone[a] >= nWater[a].length) return false;
                object = nWater[a][waterDone[a]];
                if(forced != -1 && forced != object) return false;
                add(waterCost[object]);
                build = waterTime[object];
            }
            default -> {
                return false;
            }
        }
        for(int i = 0; i < m; i++) if(cost[i] > cap) return false;
        build = build / buildSpeed[coreIndex] + STEP_OVERHEAD;
        return true;
    }

    /** The first drill of a group whose level is within a range; one that has water if possible. */
    private int pick(int[] group, int least, int most){
        int d = -1;
        for(int x : group){
            if(level[x] < least || level[x] > most) continue;
            if(wet[x]) return x;
            if(d == -1) d = x;
            if(!flooded) return d;
        }
        return d;
    }

    private void add(double[] c){
        for(int i = 0; i < m; i++) cost[i] += c[i];
    }

    /** Adds the belts that are missing between a tile and the core. */
    private void belts(int l, int p){
        while(l != -1){
            int b = lineBuilt[l];
            if(p < b){
                int v = treeBelts[bp.treeOf[l]];
                double[] pc = preCost[v][l], pt = preTime[v][l];
                for(int i = 0; i < m; i++) cost[i] += pc[b * m + i] - pc[p * m + i];
                build += pt[b] - pt[p];
            }
            p = parPos[l];
            l = par[l];
        }
    }

    private void lay(int l, int p){
        while(l != -1){
            lineBuilt[l] = Math.min(lineBuilt[l], p);
            p = parPos[l];
            l = par[l];
        }
    }

    /** Puts the prepared step into effect. */
    private void apply(int token){
        int a = tA[token], b = tB[token];
        double before = demandValue;
        switch(tType[token]){
            case NEW, UPGRADE -> {
                int d = object, k = dTree[d], i = dItem[d];
                double gain = -rate(d);
                level[d] = b;
                gain += rate(d);
                if(tType[token] == NEW){
                    lay(dLine[d], dPos[d]);
                    for(int o : bp.drills.get(d).replaces) retire(o);
                }
                if(k == -1){
                    inflow[i] += gain;
                }else{
                    treeRates(k);
                    if(demandTree[k]){
                        connect();
                        break;
                    }
                }
                //items are on their way for a while
                double debt = gain * (tType[token] == NEW ? dLatency[d] : WARMUP);
                wealth -= worth(i, s[i]);
                s[i] -= debt;
                wealth += worth(i, s[i]);
            }
            case FAST_BELT -> {
                treeBelts[a] = variant;
                treeRates(a);
            }
            case LINE_FACTORY -> {
                lineSlot[object] = b;
                lay(bp.lineSlots.get(object).line, bp.lineSlots.get(object).pos);
                treeRates(bp.sectionTree[a]);
            }
            case CORE_FACTORY -> occupy(object, b, a == 1);
            case CORE_UPGRADE -> {
                coreIndex = object;
                setCapacity(coreCap[object]);
            }
            case DEMAND -> {
                SupplyPlanner.Link k = bp.links.get(a);
                linkOn[a] = true;
                if(k.trunk != -1) lay(k.trunk, k.trunkPos);
                lay(k.line, k.pos);
                if(k.core) drains = true;
                for(int o : k.retires) retire(o);
                connect();
            }
            case CARRY -> {
                carry[a] = drains = true;
                connect();
            }
            case WATER -> {
                waterDone[a]++;
                flooded = true;
                int[] drills = bp.waters.get(object).drills;
                for(int d : drills){
                    double gain = -rate(d);
                    wet[d] = true;
                    gain += rate(d);
                    if(gain == 0) continue;
                    int k = dTree[d], i = dItem[d];
                    if(k == -1) inflow[i] += gain;
                    else if(demandTree[k]) continue;
                    double debt = gain * dLatency[d];
                    wealth -= worth(i, s[i]);
                    s[i] -= debt;
                    wealth += worth(i, s[i]);
                }
                for(int q = 0; q < drills.length; q++){
                    int k = dTree[drills[q]];
                    boolean known = k == -1;
                    for(int o = 0; o < q; o++) known |= dTree[drills[o]] == k;
                    if(!known) treeRates(k);
                }
                if(wishes > 0) connect();
            }
        }
        rates();
        //the first items have to travel all the way
        if(tType[token] == DEMAND) credit -= fade * Math.max(0, demandValue - before) * linkLatency[a];
    }

    /** Takes a drill of an earlier plan out of the flows. */
    private void retire(int d){
        if(level[d] < 0) return;
        double r = rate(d);
        level[d] = -2;
        if(dTree[d] == -1){
            inflow[dItem[d]] -= r;
        }else{
            treeRates(dTree[d]);
        }
    }

    private void occupy(int j, int r, boolean panels){
        Slot slot = bp.coreSlots.get(j);
        double p = cat.crafters.get(r).power;
        coreSlot[j] = r;
        slotPanels[j] = panels;
        factories[r]++;
        pairShared[slot.pair] = true;
        if(p > 0){
            powered++;
            if(panels) onPanels++;
            panelShare = onPanels / (double)powered;
        }
        if(p > 0 && !panels){
            pairPower[slot.pair] += p;
            if(!pairGenerator[slot.pair]){
                pairGenerator[slot.pair] = true;
                burn += slot.generatorBurn;
            }
        }
        drains = true;
    }

    /** Seconds until the prepared step can be paid for, infinite if never. Leaves the matching hand mining plan in {@link #mine}. */
    private double wait(double[] c){
        double fixed = 0;
        int open = 0;
        for(int i = 0; i < m; i++){
            mine[i] = 0;
            deficit[i] = c[i] <= 0 ? 0 : c[i] + reserve[i] - s[i];
            if(deficit[i] <= 1e-9){
                deficit[i] = 0;
                continue;
            }
            if(hand[i] > 0) open++;
            else if(net[i] <= 1e-9) return Double.POSITIVE_INFINITY;
            else fixed = Math.max(fixed, deficit[i] / net[i]);
        }
        if(open == 0) return fixed;
        //mining is shared among the missing items so that they are complete at the same time
        double w = fixed;
        boolean[] on = active;
        for(int i = 0; i < m; i++) on[i] = deficit[i] > 0 && hand[i] > 0;
        for(int iter = 0; iter < 6; iter++){
            double work = 0, help = 0;
            for(int i = 0; i < m; i++){
                if(!on[i]) continue;
                work += deficit[i] / hand[i];
                help += net[i] / hand[i];
            }
            if(1 + help <= 1e-9) return Double.POSITIVE_INFINITY;
            double x = Math.max(fixed, work / (1 + help));
            boolean dropped = false;
            for(int i = 0; i < m; i++){
                if(on[i] && deficit[i] - net[i] * x <= 0){
                    on[i] = false;
                    dropped = true;
                    fixed = Math.max(fixed, deficit[i] / net[i]);
                }
            }
            w = x;
            if(!dropped) break;
            w = fixed;
        }
        w = Math.max(w, fixed);
        if(w > 0){
            double used = 0;
            for(int i = 0; i < m; i++){
                if(!on[i]) continue;
                double share = Math.max(0, (deficit[i] - net[i] * w) / hand[i] / w);
                share = Math.min(share, 1 - used);
                used += share;
                mine[i] = share * hand[i];
            }
            if(used < 0.999) mineBest(1 - used);
        }
        return w;
    }

    private final double[] deficit = new double[64];
    private final boolean[] active = new boolean[64];

    /** Value of one more unit of an item. */
    private double marginal(int i){
        return price[i] * (1 - 2 * bend * Math.min(s[i], cap));
    }

    /** Spends a share of the unit's time on the item that is worth most and still fits into the core. */
    private void mineBest(double share){
        int best = -1;
        for(int i = 0; i < m; i++){
            if(hand[i] <= 0 || s[i] >= cap) continue;
            if(best == -1 || hand[i] * marginal(i) > hand[best] * marginal(best)) best = i;
        }
        if(best != -1) mine[best] += share * hand[best];
    }

    private int[] done = new int[256];
    private int stamp;
    private final double[] mainCost = new double[64];

    /**
     * Runs a schedule and returns the value of the result: discounted wealth over the horizon, with a premium for the final state.
     *
     * @param record receives the concrete steps, may be null
     */
    public double simulate(int[] seq, int n, List<Step> record){
        reset();
        if(done.length < n) done = new int[n * 2];
        if(++stamp == Integer.MAX_VALUE){
            Arrays.fill(done, 0);
            stamp = 1;
        }
        int k = 0, reach = 0;
        while(k < n && t < horizon){
            if(done[k] == stamp){
                k++;
                continue;
            }
            int token = seq[k];
            if(!prepare(token)){
                k++;
                continue;
            }
            System.arraycopy(cost, 0, mainCost, 0, m);
            double w = wait(cost), b = build;
            if(t + w + b > horizon){
                k++;
                continue;
            }
            if(w > 1.5){
                //use the time: pull a later step forward if that does not delay this one
                boolean pulled = false;
                for(int j = k + 1, tried = 0; j < n && tried < BACKFILL; j++){
                    if(done[j] == stamp || seq[j] == token || tType[seq[j]] == CARRY) continue;
                    tried++;
                    if(!prepare(seq[j]) || build > w) continue;
                    boolean fits = true;
                    for(int i = 0; i < m && fits; i++){
                        if(cost[i] <= 0) continue;
                        fits = s[i] - reserve[i] >= cost[i] && (mainCost[i] <= 0 || s[i] - reserve[i] + net[i] * w - mainCost[i] >= cost[i]);
                    }
                    if(!fits) continue;
                    done[j] = stamp;
                    execute(seq[j], record);
                    pulled = true;
                    break;
                }
                if(pulled) continue;
            }
            if(w > 0){
                //rates may change on the way (a stock can run empty), so approach the point in time in steps
                double w0 = w;
                for(int iter = 0; iter < 8 && w > 1e-6; iter++){
                    double limit = next();
                    advance(Math.min(w, limit + 1e-6));
                    w = wait(mainCost);
                    //it may take much longer now, perhaps too long
                    if(t + w + b > horizon || w > 4 * w0 + 60) break;
                }
                if(w > 1e-3 || t + b > horizon){
                    k++;
                    continue;
                }
            }
            if(!prepare(token)){
                k++;
                continue;
            }
            execute(token, record);
            k++;
        }
        if(t < horizon){
            Arrays.fill(mine, 0);
            mineBest(1);
            advance(horizon - t);
        }
        return integral * discount + wealth * Math.exp(-discount * horizon) + credit;
    }

    /** Time until a stock runs empty. */
    private double next(){
        double h = Double.POSITIVE_INFINITY;
        if(!drains) return h;
        for(int i = 0; i < m; i++){
            double r = net[i] + mine[i];
            if(r < -1e-9 && s[i] > 1e-6) h = Math.min(h, s[i] / -r);
        }
        return h;
    }

    /** Pays for the prepared step, builds it and puts it into effect. */
    private void execute(int token, List<Step> record){
        double b = build, begin = t;
        for(int i = 0; i < m; i++){
            if(cost[i] == 0) continue;
            wealth -= worth(i, s[i]);
            s[i] -= cost[i];
            wealth += worth(i, s[i]);
        }
        Step st = null;
        if(record != null){
            st = new Step();
            st.type = tType[token];
            st.token = token;
            st.object = object;
            st.variant = variant;
            st.panels = st.type == CORE_FACTORY && tA[token] == 1;
            st.core = st.type == CORE_UPGRADE ? cores.get(object) : null;
            st.start = begin;
            st.cost = unpack(cost);
            record.add(st);
        }
        int o = object, v = variant;
        Arrays.fill(mine, 0);
        advance(b);
        object = o;
        variant = v;
        apply(token);
        if(st != null) st.finish = t;
    }

    /**
     * Builds a schedule step by step. Among all steps that pay for themselves within the horizon it takes the one that wins a
     * pairwise exchange argument: of two investments with cost c and yield r, doing the one with the smaller c * (1 + R / r)
     * first gets both sooner, where R is the income at the time. The result is a decent schedule, not a good one: it cannot see
     * that a step pays off only through later ones. {@link Scheduler} improves on it.
     *
     * @param weight factor on the price of each item, and as the last entry on the value of supplying demands, which steer what
     *               the construction considers useful
     */
    public int[] construct(double[] weight, int limit){
        reset();
        int[] seq = new int[limit];
        int n = 0;
        double[] value = new double[m], net0 = new double[m];
        for(int i = 0; i < m; i++) value[i] = price[i] * weight[i];
        Saved saved = new Saved();
        while(t < horizon && n < limit){
            int best = -1;
            double bestKey = Double.POSITIVE_INFINITY, bestWait = 0;
            double income = valueRate(value) + handValue(value), demand0 = demandValue;
            System.arraycopy(net, 0, net0, 0, m);
            for(int c = 0; c < tokens; c++){
                if(tType[c] == CORE_UPGRADE || !prepare(c)) continue;
                double w = wait(cost), b = build, spend = 0;
                if(t + w + b > horizon) continue;
                for(int i = 0; i < m; i++) spend += value[i] * cost[i];
                saved.save();
                apply(c);
                double gain = valueRate(value) + weight[m] * (demandValue - demand0) + handValue(value) - income;
                saved.restore();
                if(gain <= 1e-9 || gain * (horizon - t - w - b) < spend) continue;
                double effort = spend + income * (b + 0.3 * w);
                double key = effort * (1 + income / gain);
                if(key < bestKey){
                    bestKey = key;
                    best = c;
                    bestWait = w;
                }
            }
            if(best == -1) break;
            prepare(best);
            double w = wait(cost);
            if(w > 0) advance(w);
            if(!prepare(best)) break;
            execute(best, null);
            seq[n++] = best;
        }
        return Arrays.copyOf(seq, n);
    }

    /** Value of the current net income; items that are at capacity count less. */
    private double valueRate(double[] value){
        double v = 0;
        for(int i = 0; i < m; i++) v += value[i] * net[i] * (s[i] >= cap && net[i] > 0 ? surplus : 1 - 2 * bend * s[i]);
        return v;
    }

    private double handValue(double[] value){
        double best = 0;
        for(int i = 0; i < m; i++) best = Math.max(best, hand[i] * value[i]);
        return best;
    }

    /** Copy of everything that {@link #apply} may change. */
    private final class Saved{
        final double[] s = new double[m], net = new double[m], inflow = new double[m], out = new double[treeOut.length];
        final int[] lineBuilt = new int[lines], lineSlot = new int[Economy.this.lineSlot.length], coreSlot = new int[Economy.this.coreSlot.length], factories = new int[recipes];
        final boolean[] wet = new boolean[Economy.this.wet.length], shared = new boolean[pairShared.length], gen = new boolean[pairShared.length], link = new boolean[linkOn.length], carry = new boolean[wishes];
        final double[] power = new double[pairShared.length];
        final int[] level = new int[Economy.this.level.length], belts = new int[treeBelts.length], water = new int[waterDone.length];
        double burn, wealth, cap, bend, demandValue, panelShare, credit, busy;
        int coreIndex, object, powered, onPanels;
        boolean any, flooded;

        void save(){
            System.arraycopy(Economy.this.s, 0, s, 0, m);
            System.arraycopy(Economy.this.net, 0, net, 0, m);
            System.arraycopy(Economy.this.inflow, 0, inflow, 0, m);
            System.arraycopy(treeOut, 0, out, 0, out.length);
            System.arraycopy(Economy.this.lineBuilt, 0, lineBuilt, 0, lines);
            System.arraycopy(Economy.this.lineSlot, 0, lineSlot, 0, lineSlot.length);
            System.arraycopy(Economy.this.coreSlot, 0, coreSlot, 0, coreSlot.length);
            System.arraycopy(Economy.this.factories, 0, factories, 0, recipes);
            System.arraycopy(treeBelts, 0, belts, 0, belts.length);
            System.arraycopy(waterDone, 0, water, 0, water.length);
            System.arraycopy(Economy.this.wet, 0, wet, 0, wet.length);
            flooded = Economy.this.flooded;
            System.arraycopy(pairShared, 0, shared, 0, shared.length);
            System.arraycopy(pairGenerator, 0, gen, 0, gen.length);
            System.arraycopy(pairPower, 0, power, 0, power.length);
            System.arraycopy(linkOn, 0, link, 0, link.length);
            System.arraycopy(Economy.this.carry, 0, carry, 0, wishes);
            credit = Economy.this.credit;
            busy = Economy.this.busy;
            burn = Economy.this.burn;
            panelShare = Economy.this.panelShare;
            powered = Economy.this.powered;
            onPanels = Economy.this.onPanels;
            wealth = Economy.this.wealth;
            cap = Economy.this.cap;
            bend = Economy.this.bend;
            demandValue = Economy.this.demandValue;
            coreIndex = Economy.this.coreIndex;
            any = drains;
            object = Economy.this.object;
            System.arraycopy(Economy.this.level, 0, level, 0, level.length);
        }

        void restore(){
            System.arraycopy(s, 0, Economy.this.s, 0, m);
            System.arraycopy(net, 0, Economy.this.net, 0, m);
            System.arraycopy(inflow, 0, Economy.this.inflow, 0, m);
            System.arraycopy(out, 0, treeOut, 0, out.length);
            System.arraycopy(lineBuilt, 0, Economy.this.lineBuilt, 0, lines);
            System.arraycopy(lineSlot, 0, Economy.this.lineSlot, 0, lineSlot.length);
            System.arraycopy(coreSlot, 0, Economy.this.coreSlot, 0, coreSlot.length);
            System.arraycopy(factories, 0, Economy.this.factories, 0, recipes);
            System.arraycopy(belts, 0, treeBelts, 0, belts.length);
            System.arraycopy(water, 0, waterDone, 0, water.length);
            System.arraycopy(wet, 0, Economy.this.wet, 0, wet.length);
            Economy.this.flooded = flooded;
            System.arraycopy(shared, 0, pairShared, 0, shared.length);
            System.arraycopy(gen, 0, pairGenerator, 0, gen.length);
            System.arraycopy(power, 0, pairPower, 0, power.length);
            System.arraycopy(link, 0, linkOn, 0, link.length);
            System.arraycopy(carry, 0, Economy.this.carry, 0, wishes);
            Economy.this.credit = credit;
            Economy.this.busy = busy;
            Economy.this.burn = burn;
            Economy.this.panelShare = panelShare;
            Economy.this.powered = powered;
            Economy.this.onPanels = onPanels;
            Economy.this.wealth = wealth;
            Economy.this.cap = cap;
            Economy.this.bend = bend;
            Economy.this.demandValue = demandValue;
            Economy.this.coreIndex = coreIndex;
            drains = any;
            Economy.this.object = object;
            System.arraycopy(level, 0, Economy.this.level, 0, level.length);
            connect();
            handRates();
        }
    }

    //endregion
    //region results of the last simulation

    public double time(){
        return t;
    }

    /** Stock per catalog item. */
    public double[] stock(){
        return unpack(s);
    }

    /**
     * How the demands of the blueprint are supplied in a given state: {share that arrives on belts, items per second by hand}. The
     * latter is what there is time for; how much the core has of the item is not considered.
     */
    public double[][] supply(Start at){
        Economy e = at == start ? this : new Economy(bp, at, unpack(price), surplus, horizon, discount);
        e.reset();
        double[][] r = new double[2][wishes];
        for(int w = 0; w < wishes; w++){
            boolean belt = wOutlet[w] != -1 && e.connected(wOutlet[w]);
            if(!belt){
                if(e.carry[w]) r[1][w] = e.wRate[w] * e.handed;
                continue;
            }
            int k = outNet[wOutlet[w]];
            r[0][w] = e.netNeed[k] <= 0 ? 1 : e.onBelts[k] / e.netNeed[k];
            if(e.carry[w] && !e.netCore[k]) r[1][w] = e.rest[k] * e.handed * e.wRate[w] / e.netHand[k];
        }
        return r;
    }

    /** Tokens for the deliveries by hand that are going on in a state. */
    public int[] deliveries(Start at){
        int[] r = new int[wishes];
        int n = 0;
        for(int w = 0; w < wishes; w++) if(at.carrying[w] && carryToken[w] != -1) r[n++] = carryToken[w];
        return Arrays.copyOf(r, n);
    }

    /** Net income per catalog item, without hand mining. */
    public double[] income(){
        return unpack(net);
    }

    /** Situation at a later point in time. */
    public static final class Ahead{
        public Start state;
        /** Number of steps that have been started by then, and the time when the last of them is finished. */
        public int count;
        public double time;
    }

    /**
     * Follows a queue of concrete steps in the given order, like the agent does, until no further step would start before a
     * point in time. Steps refer to the objects that they were planned with.
     */
    public Ahead ahead(List<Step> queue, int least, double until){
        reset();
        Ahead r = new Ahead();
        for(Step st : queue){
            forced = st.type == CORE_UPGRADE || st.type == FAST_BELT || st.type == DEMAND || st.type == CARRY ? -1 : st.object;
            boolean possible = prepare(st.token);
            double w = possible ? wait(cost) : 0;
            if(r.count >= least && (!possible || t + w >= until)) break;
            if(possible && w < 1e6){
                if(w > 0) advance(w);
                execute(st.token, null);
            }
            r.count++;
        }
        forced = -1;
        if(t < until){
            Arrays.fill(mine, 0);
            mineBest(1);
            advance(until - t);
        }
        r.time = t;
        r.state = capture();
        return r;
    }

    /** The simulated situation as a state to start from. */
    private Start capture(){
        Start r = new Start();
        r.stock = unpack(s);
        r.otherIncome = start.otherIncome;
        r.reserve = start.reserve;
        r.core = cores.get(coreIndex);
        r.capacity = (int)cap;
        r.byHand = start.byHand;
        r.drillLevel = level.clone();
        for(int i = 0; i < level.length; i++) if(level[i] < 0) r.drillLevel[i] = -1;
        r.lineBuilt = lineBuilt.clone();
        r.treeBelts = treeBelts.clone();
        r.fastBelts = start.fastBelts;
        r.waterDone = waterDone.clone();
        r.waterRest = start.waterRest.clone();
        for(int k = 0; k < waterDone.length; k++) if(waterDone[k] != start.waterDone[k]) r.waterRest[k] = null;
        r.lineSlot = lineSlot.clone();
        r.coreSlot = coreSlot.clone();
        r.coreSlotPanels = slotPanels.clone();
        r.linkDone = linkOn.clone();
        r.demandRate = start.demandRate;
        r.demandCarry = start.demandCarry;
        r.carrying = carry.clone();
        return r;
    }

    /** Net income per catalog item in a given state. */
    public double[] income(Start at){
        return flows(at)[0];
    }

    /** Value per second of what the core gains and of what the demands get. */
    public double gain(Start at){
        Economy e = at == start ? this : new Economy(bp, at, unpack(price), surplus, horizon, discount);
        e.reset();
        double v = e.demandValue;
        for(int i = 0; i < e.m; i++) v += e.price[i] * e.net[i];
        return v;
    }

    /** Items per second that the core gains, and those that buildings deliver there, of which factories may take some out again. */
    public double[][] flows(Start at){
        Economy e = at == start ? this : new Economy(bp, at, unpack(price), surplus, horizon, discount);
        e.reset();
        double[] in = e.inflow.clone();
        for(int r = 0; r < recipes; r++) if(e.factories[r] > 0) for(int i = 0; i < e.m; i++) in[i] += e.factories[r] * e.run[r] * e.rOut[r][i];
        return new double[][]{e.unpack(e.net), e.unpack(in)};
    }

    public double wealth(){
        return wealth;
    }

    /** Value of a stock in the core that the last simulation ended with. */
    public double value(double[] stock){
        double w = 0;
        for(int i = 0; i < m; i++) w += worth(i, stock[item[i]]);
        return w;
    }

    /** Predicted stock at a point in time when the schedule is followed as planned for the full horizon. */
    public double[] stockAt(int[] seq, double time){
        probeTime = time;
        probe = null;
        simulate(seq, seq.length, null);
        probeTime = Double.POSITIVE_INFINITY;
        return probe == null ? stock() : probe;
    }

    private double probeTime = Double.POSITIVE_INFINITY;
    private double[] probe;

    /** Parts of the objective after the last simulation, and the wealth recomputed from the stock. */
    public String audit(){
        double w = 0;
        for(int i = 0; i < m; i++) w += worth(i, s[i]);
        return String.format("time average %.0f final %.0f surplus %.0f | wealth %.1f recomputed %.1f created %.1f", integral * discount, wealth * Math.exp(-discount * horizon), credit, wealth, w, created);
    }

    /** What the last simulation credited for deliveries and for items that do not fit into the core any more. */
    public double surplus(){
        return credit;
    }

    /** Items that the last simulation created out of nothing; a consistency check. */
    public double imbalance(){
        return created;
    }

    public static String typeName(int type){
        return new String[]{"drill", "upgrade", "fast belts", "factory at belt", "factory at core", "core upgrade", "supply", "delivery", "water"}[type];
    }

    /** What a token stands for, comparable across blueprints; the first part ignores the tree. */
    private long key(int token, boolean tree){
        int a = tA[token], b = tB[token];
        long k = switch(tType[token]){
            case NEW, UPGRADE -> {
                Blueprint.Drill d = bp.drills.get(gDrills[a][0]);
                yield d.item * 4096L + d.levels[b].id;
            }
            case CORE_FACTORY -> b * 2L + a;
            case LINE_FACTORY -> tree ? b * 64L + bp.sectionRank[a] : b;
            case DEMAND -> bp.layout.lines.get(bp.links.get(a).line).demand * 4L + (bp.links.get(a).core ? 1 : bp.links.get(a).outlet == -1 ? 2 : 3);
            case CARRY -> bp.demands.get(a).id;
            case WATER -> tree ? position(a) : 0;
            default -> 0;
        };
        k = k * 16 + tType[token];
        int at = !tree || tType[token] == WATER || tokenTree[token] == -1 && tType[token] != FAST_BELT ? -1 : tType[token] == FAST_BELT ? a : tokenTree[token];
        if(at == -1) return k;
        Line root = bp.layout.lines.get(bp.rootLine[at]);
        int t = root.tiles[root.length() - 1];
        return k * 1000003L + (t % bp.g.w + bp.g.offX) * 4001L + t / bp.g.w + bp.g.offY + 1;
    }

    /** Where the first pump of a net stands. */
    private long position(int net){
        List<Placement> parts = bp.waters.get(nWater[net][0]).parts;
        for(Placement p : parts) if(p.block == cat.pump) return (p.x + bp.g.offX) * 4001L + p.y + bp.g.offY;
        return -1;
    }

    /**
     * Expresses a schedule for another blueprint in the tokens of this one, as far as there are counterparts: the drill in the same
     * place or else the closest one for the same item; for everything else, the same kind of step for the same tree, or for any.
     */
    public int[] translate(Economy from, int[] seq){
        Map<Long, List<Integer>> same = new HashMap<>(), alike = new HashMap<>();
        for(int c = 0; c < tokens; c++){
            same.computeIfAbsent(key(c, true), k -> new ArrayList<>()).add(c);
            alike.computeIfAbsent(key(c, false), k -> new ArrayList<>()).add(c);
        }
        List<Step> steps = new ArrayList<>();
        from.simulate(seq, seq.length, steps);
        int[] partner = partners(from, steps), used = new int[tokens], out = new int[steps.size()];
        int n = 0;
        for(Step st : steps){
            int hit = -1;
            if(st.type == NEW || st.type == UPGRADE){
                int d = partner[st.object], id = from.bp.drills.get(st.object).levels[st.variant].id;
                for(int c = 0; d != -1 && c < tokens && hit == -1; c++){
                    if(tType[c] == st.type && tA[c] == groupOf[d] && bp.drills.get(d).levels[tB[c]].id == id && used[c] < tMax[c]) hit = c;
                }
            }else{
                for(int pass = 0; pass < 2 && hit == -1; pass++){
                    List<Integer> l = pass == 0 ? same.get(from.key(st.token, true)) : alike.get(from.key(st.token, false));
                    if(l != null) for(int q : l) if(hit == -1 && used[q] < tMax[q]) hit = q;
                }
            }
            if(hit == -1) continue;
            used[hit]++;
            out[n++] = hit;
        }
        return Arrays.copyOf(out, n);
    }

    /** Farthest distance, in tiles, to a drill that can take the place of another one. */
    private static final int FAR = 20;

    /** For each drill of another blueprint, the one here that takes its place, or -1. Drills that are built early choose first. */
    private int[] partners(Economy from, List<Step> steps){
        int[] r = new int[from.bp.drills.size()];
        Arrays.fill(r, -1);
        boolean[] taken = new boolean[bp.drills.size()];
        int dx = from.bp.g.offX - bp.g.offX, dy = from.bp.g.offY - bp.g.offY;
        for(int near = 0; near < 2; near++){
            for(Step st : steps){
                if(st.type != NEW && st.type != UPGRADE || r[st.object] != -1) continue;
                Blueprint.Drill o = from.bp.drills.get(st.object);
                int least = near == 0 ? 1 : FAR;
                for(int d = 0; d < taken.length; d++){
                    Blueprint.Drill q = bp.drills.get(d);
                    if(taken[d] || q.ghost || q.item != o.item || q.size != o.size) continue;
                    int away = Math.abs(q.x - o.x - dx) + Math.abs(q.y - o.y - dy);
                    if(away >= least) continue;
                    least = away;
                    r[st.object] = d;
                }
                if(r[st.object] != -1) taken[r[st.object]] = true;
            }
        }
        return r;
    }

    /** How many more steps of each kind there are than in another blueprint. */
    public int[] additions(Economy other){
        Map<Long, Integer> known = new HashMap<>();
        for(int c = 0; c < other.tokens; c++) known.merge(other.key(c, true), other.tMax[c], Integer::sum);
        int[] r = tMax.clone();
        for(int c = 0; c < tokens; c++){
            int k = Math.min(r[c], known.getOrDefault(key(c, true), 0));
            if(k == 0) continue;
            r[c] -= k;
            known.merge(key(c, true), -k, Integer::sum);
        }
        return r;
    }

    public String describe(int token){
        return switch(tType[token]){
            case NEW -> "drill " + cat.items[item[gItem[tA[token]]]].name + " L" + (tB[token] + 1) + " tree " + gTree[tA[token]];
            case UPGRADE -> "upgrade " + cat.items[item[gItem[tA[token]]]].name + " L" + (tB[token] + 1) + " tree " + gTree[tA[token]];
            case FAST_BELT -> "fast belts tree " + tA[token];
            case LINE_FACTORY -> cat.crafters.get(tB[token]).name + " beside tree " + bp.sectionTree[tA[token]] + (bp.sectionRank[tA[token]] == 0 ? "" : " behind tap " + bp.sectionRank[tA[token]]);
            case CORE_FACTORY -> cat.crafters.get(tB[token]).name + " at core" + (tA[token] == 1 ? " (panels)" : "");
            case CORE_UPGRADE -> "core upgrade";
            case CARRY -> "carry " + cat.items[bp.demands.get(tA[token]).item].name + " to demand " + bp.demands.get(tA[token]).id;
            case WATER -> "water net " + tA[token];
            default -> {
                SupplyPlanner.Link k = bp.links.get(tA[token]);
                String of = cat.items[item[netItem[k.net]]].name + " to demand " + bp.layout.lines.get(k.line).demand;
                yield (k.core ? "unload " : k.outlet == -1 ? "divert " : "branch ") + of;
            }
        };
    }

    //endregion
}
