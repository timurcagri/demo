package econ.model;

/**
 * Block catalogue for the part of the Serpulo economy the planner optimises: drills, belts and
 * inline crafters. Every number is taken from Mindustry v8 {@code content/Blocks.java} and
 * {@code world/blocks/production/Drill.java}; the engine harness re-checks them against the running
 * game (see {@code CalibrationTest} in the mod module).
 */
public final class Catalog {
    private Catalog() {}

    /** Seconds per game tick. */
    public static final double TICK = 1.0 / 60.0;

    public static int[] cost(Object... pairs) {
        int[] c = new int[Res.N];
        for (int i = 0; i < pairs.length; i += 2) c[((Res) pairs[i]).ordinal()] = (Integer) pairs[i + 1];
        return c;
    }

    /** Ticks of build time for a cost vector at buildSpeed 1 (Block.init: sum(amount * item.cost)). */
    public static double buildTicks(int[] cost, double blockMultiplier) {
        double t = 0;
        for (Res r : Res.values()) t += cost[r.ordinal()] * r.buildCost;
        return t * blockMultiplier;
    }

    /** A drill block. {@code drillTime} is in ticks per ore; hardness adds {@link #HARDNESS_OFFSET} each. */
    public record DrillType(String block, int size, int tier, double drillTime, int[] cost) {
        public static final double WATER_BOOST = 1.6 * 1.6; // speed and warmup target both scale by 1.6

        /** items/second with {@code ore} ore tiles of {@code item} under the drill (Drill.getDrillTime). */
        public double rate(int ore, Res item) {
            if (item.hardness > tier || ore <= 0) return 0;
            return 60.0 * ore / (drillTime + HARDNESS_OFFSET * item.hardness);
        }

        public boolean canMine(Res item) { return item.hardness <= tier; }
    }

    /** {@code Drill.hardnessDrillMultiplier}. */
    public static final double HARDNESS_OFFSET = 50.0;

    public static final DrillType MECHANICAL = new DrillType("mechanical-drill", 2, 2, 600, cost(Res.COPPER, 12));
    public static final DrillType PNEUMATIC = new DrillType("pneumatic-drill", 2, 3, 400, cost(Res.COPPER, 18, Res.GRAPHITE, 10));

    public static final int[] CONVEYOR_COST = cost(Res.COPPER, 1);
    public static final int[] JUNCTION_COST = cost(Res.COPPER, 3);
    public static final int[] BRIDGE_COST = cost(Res.LEAD, 6, Res.COPPER, 6);
    /** Bridge endpoints may be at most this many tiles apart (ItemBridge.range = 4). */
    public static final int BRIDGE_RANGE = 4;

    /**
     * Items per second a basic conveyor carries. The source says {@code displayedSpeed = 5}; the engine
     * harness measures 4.90 (Calibrate, E2), so the measured value is what the planner uses.
     * Titanium conveyors measure 11.25 against a displayed 10.
     */
    public static final double CONVEYOR_THROUGHPUT = 4.9;

    /** Seconds from a finished drill to its first item in the core, before any belt travel (engine measurement, Latency experiment). */
    public static final double STARTUP_SECONDS = 3.6;
    /** Extra seconds per belt tile between the drill and the core (same measurement: ~2.3 tiles/s). */
    public static final double SECONDS_PER_BELT_TILE = 0.436;

    /** Delay before a drill whose output travels {@code beltTiles} belt cells starts to feed the core. */
    public static double deliveryLatency(int beltTiles) { return STARTUP_SECONDS + SECONDS_PER_BELT_TILE * beltTiles; }
    public static final double TITANIUM_CONVEYOR_THROUGHPUT = 11.25;

    /** Inline crafter: consumes {@code in} items of {@code input} and makes {@code out} items per {@code craftTicks}. */
    public record Crafter(String block, int size, Res input, int in, Res output, int out, double craftTicks, int[] cost) {
        public double maxInputPerSec() { return in * 60.0 / craftTicks; }
        public double maxOutputPerSec() { return out * 60.0 / craftTicks; }
        /** Output rate given an input flow in items/second. */
        public double convert(double inputFlow) {
            return Math.min(inputFlow * out / in, maxOutputPerSec());
        }
    }

    public static final Crafter GRAPHITE_PRESS = new Crafter("graphite-press", 2, Res.COAL, 2, Res.GRAPHITE, 1, 90,
            cost(Res.COPPER, 75, Res.LEAD, 30));

    /** Core: Shard stores 4000 per item, Foundation 9000. */
    public static final int SHARD_CAPACITY = 4000;

    // ------------------------------------------------------------------ full economy

    /** Titanium conveyor: 1 copper + 1 lead + 1 titanium per tile. The plain conveyor's copper is part of that. */
    public static final int[] TITANIUM_CONVEYOR_COST = cost(Res.COPPER, 1, Res.LEAD, 1, Res.TITANIUM, 1);
    /** Items move 0.0801 / 0.035 = 2.29x faster on titanium belts (Blocks.java; throughput measured 11.25 vs 4.9). */
    public static final double TITANIUM_SPEEDUP = 0.0801 / 0.035;

    /**
     * A production module: one crafter plus the combustion generator that powers it, fed either from the core
     * through unloaders ("hub") or by dedicated belts ("inline"). Rates are per second at full speed.
     * Smelter 1.5 coal + 3 sand -> 1.5 silicon needs 0.5 power/tick = half a generator; the generator burns
     * 0.5 coal/s whether or not power is drawn, so a module is charged the full 0.5 coal/s.
     */
    public record Plant(String name, int[] cost, double[] in, double[] out) {
        public Plant {
            if (cost.length != Res.N || in.length != Res.N || out.length != Res.N) throw new IllegalArgumentException("vectors of length Res.N expected");
        }
    }

    private static double[] flow(Object... pairs) {
        double[] f = new double[Res.N];
        for (int i = 0; i < pairs.length; i += 2) f[((Res) pairs[i]).ordinal()] = (Double) pairs[i + 1];
        return f;
    }

    private static final int[] UNLOADERS = cost(Res.TITANIUM, 50, Res.SILICON, 60);      // two unloaders: 25 Ti + 30 Si each

    /** silicon smelter (30 Cu 25 Pb) + combustion generator (25 Cu 15 Pb) + two unloaders; 40 ticks per craft. */
    public static final Plant SMELTER_HUB = new Plant("smelter-hub", cost(Res.COPPER, 55, Res.LEAD, 40, Res.TITANIUM, 50, Res.SILICON, 60),
            flow(Res.COAL, 2.0, Res.SAND, 3.0), flow(Res.SILICON, 1.5));
    /** same module fed by belts that end in it: no unloaders, so it can bootstrap the first silicon. */
    public static final Plant SMELTER_INLINE = new Plant("smelter-inline", cost(Res.COPPER, 55, Res.LEAD, 40),
            flow(Res.COAL, 2.0, Res.SAND, 3.0), flow(Res.SILICON, 1.5));
    /** kiln (60 Cu 30 graphite 30 Pb) + generator + unloaders; 30 ticks per craft, 0.6 power/tick. */
    public static final Plant KILN_HUB = new Plant("kiln-hub", cost(Res.COPPER, 85, Res.LEAD, 45, Res.GRAPHITE, 30, Res.TITANIUM, 50, Res.SILICON, 60),
            flow(Res.LEAD, 2.0, Res.SAND, 2.0, Res.COAL, 0.5), flow(Res.METAGLASS, 2.0));

    /** Core tiers: capacity per item, builder unit build speed, and what the upgrade costs. */
    public record CoreTier(String name, int capacity, double builderSpeed, int[] upgradeCost) {}
    public static final CoreTier[] CORE_TIERS = {
            new CoreTier("shard", SHARD_CAPACITY, 0.5, null),
            new CoreTier("foundation", 9000, 0.75, cost(Res.COPPER, 3000, Res.LEAD, 3000, Res.SILICON, 2000)),
    };

    /**
     * Empirical corrections measured in the real engine. All default to the values derived from the
     * source so the planner works without a calibration run.
     */
    public record Calibration(double beltThroughput, double buildSeconds, double refund, double travelTilesPerSec, double buildRange) {
        /**
         * alpha: buildSpeed 0.5; flies 3 px/tick = 22.5 tiles/s; builds from up to 27.5 tiles away so short
         * hops cost no flight time; replacing a drill in place refunds nothing (measured, Calibrate E4).
         */
        public static final Calibration DEFAULT = new Calibration(CONVEYOR_THROUGHPUT, 1.0, 0.0, 22.5, 27.5);
    }
}
