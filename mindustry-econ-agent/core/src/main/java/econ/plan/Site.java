package econ.plan;

import econ.model.Catalog;
import econ.model.Catalog.Crafter;
import econ.model.Catalog.DrillType;
import econ.model.Res;

import java.util.Arrays;

/**
 * One drill field: a belt "lane" with drills on its sides, a trunk to the core and (optionally) an
 * inline crafter on the line. The spatial layer produces sites from a real map; the planner only sees
 * this abstract description.
 *
 * <p>Slots are listed in <em>build order</em> (closest to the trunk first) because each slot needs the
 * belt in front of it to exist. {@code extra[k]} is the non-drill cost of building slot k (belt tiles,
 * bridges, junctions, and for k == 0 the trunk and the crafter).
 */
public final class Site {
    public final int id;
    public final String name;
    public final Res item;
    /** ore tiles of {@link #item} under the drill in slot k. */
    public final int[] ore;
    /** non-drill cost to build slot k (belts etc.). */
    public final int[][] extra;
    /** distance from the core in tiles, only used for builder travel time. */
    public final double dist;
    /** inline crafter (graphite press) or null. */
    public final Crafter crafter;
    /** items per second the lane/trunk can carry. */
    public final double beltCap;
    /** true when a mechanical drill can mine the item. */
    public final boolean mechOk;
    /**
     * latency[k]: seconds between slot k being finished and its first item reaching the core (drill warm-up
     * plus belt travel). Income is modelled as starting at the finish time with the production it will lose to
     * this delay debited from the stock, which is exact once the delay has elapsed.
     */
    public final double[] latency;
    /** conveyor cells newly needed by slot k (what a titanium upgrade has to replace). */
    public final int[] tiles;

    /** rate[n][p]: lane throughput with n slots built, p of them pneumatic (the p richest), or -1 if illegal. */
    private final double[][] rateTab;

    public Site(int id, String name, Res item, int[] ore, int[][] extra, double dist, Crafter crafter, double beltCap) {
        this(id, name, item, ore, extra, dist, crafter, beltCap, new double[ore.length]);
    }

    public Site(int id, String name, Res item, int[] ore, int[][] extra, double dist, Crafter crafter, double beltCap, double[] latency) {
        this(id, name, item, ore, extra, dist, crafter, beltCap, latency, copperOf(extra));
    }

    private static int[] copperOf(int[][] extra) {
        int[] t = new int[extra.length];
        for (int k = 0; k < t.length; k++) t[k] = extra[k][Res.COPPER.ordinal()];
        return t;
    }

    public Site(int id, String name, Res item, int[] ore, int[][] extra, double dist, Crafter crafter, double beltCap, double[] latency, int[] tiles) {
        if (latency.length != ore.length || tiles.length != ore.length) throw new IllegalArgumentException("per-slot arrays expected");
        this.latency = latency.clone();
        this.tiles = tiles.clone();
        this.id = id;
        this.name = name;
        this.item = item;
        this.ore = ore.clone();
        this.extra = new int[ore.length][];
        for (int k = 0; k < ore.length; k++) this.extra[k] = extra[k].clone();
        this.dist = dist;
        this.crafter = crafter;
        this.beltCap = beltCap;
        this.mechOk = Catalog.MECHANICAL.canMine(item);
        this.rateTab = buildTable();
        if (crafter != null && crafter.input() != item)
            throw new IllegalArgumentException("crafter input " + crafter.input() + " != site item " + item);
    }

    /** Convenience: uniform belt cost per slot, trunk added to slot 0, crafter cost on slot 0. */
    public static Site simple(int id, String name, Res item, int[] ore, int trunkTiles, int tilesPerSlot, double dist, Crafter crafter) {
        int[][] extra = new int[ore.length][];
        double[] latency = new double[ore.length];
        for (int k = 0; k < ore.length; k++) {
            latency[k] = Catalog.deliveryLatency(trunkTiles + tilesPerSlot * (k + 1));
            int tiles = tilesPerSlot + (k == 0 ? trunkTiles : 0);
            int[] c = new int[Res.N];
            c[Res.COPPER.ordinal()] = tiles;
            if (k == 0 && crafter != null) for (int r = 0; r < Res.N; r++) c[r] += crafter.cost()[r];
            extra[k] = c;
        }
        int[] tiles = new int[ore.length];
        for (int k = 0; k < ore.length; k++) tiles[k] = tilesPerSlot + (k == 0 ? trunkTiles : 0);
        return new Site(id, name, item, ore, extra, dist, crafter, Catalog.CONVEYOR_THROUGHPUT, latency, tiles);
    }

    public int slots() { return ore.length; }

    private double[][] buildTable() {
        int s = ore.length;
        double[][] tab = new double[s + 1][s + 1];
        for (double[] row : tab) Arrays.fill(row, -1);
        DrillType mech = Catalog.MECHANICAL, pneu = Catalog.PNEUMATIC;
        for (int n = 0; n <= s; n++) {
            Integer[] idx = new Integer[n];
            for (int i = 0; i < n; i++) idx[i] = i;
            Arrays.sort(idx, (a, b) -> Integer.compare(ore[b], ore[a]));
            for (int p = 0; p <= n; p++) {
                if (!mechOk && p != n) continue;          // tier-3 ore: every drill must be pneumatic
                double total = 0;
                for (int j = 0; j < n; j++) {
                    int o = ore[idx[j]];
                    total += j < p ? pneu.rate(o, item) : mech.rate(o, item);
                }
                tab[n][p] = total;
            }
        }
        return tab;
    }

    /** raw lane output (before the belt cap), items/second. */
    public double laneRate(int n, int p) { return rateTab[n][p]; }

    /** Items/second leaving this site into the core, after belt cap and inline crafter. */
    public double output(int n, int p) { return output(n, p, 0); }

    /** Same with the belt tier: 1 = titanium conveyor (raises the cap from {@code beltCap} to 11.25 items/s). */
    public double output(int n, int p, int belt) {
        double flow = Math.min(belt == 1 ? Math.max(beltCap, Catalog.TITANIUM_CONVEYOR_THROUGHPUT) : beltCap, rateTab[n][p]);
        return crafter == null ? flow : crafter.convert(flow);
    }

    /** Delivery latency of slot k: titanium belts move items {@link Catalog#TITANIUM_SPEEDUP}x faster. */
    public double latency(int k, int belt) {
        return belt == 0 ? latency[k] : Catalog.STARTUP_SECONDS + (latency[k] - Catalog.STARTUP_SECONDS) / Catalog.TITANIUM_SPEEDUP;
    }

    /** The resource the site delivers to the core. */
    public Res delivers() { return crafter == null ? item : crafter.output(); }

    /** Ore count of the richest slot among the first n that is still mechanical (for upgrades), or -1. */
    public int richestMechSlot(int n, int p) {
        if (p >= n) return -1;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> Integer.compare(ore[b], ore[a]));
        return idx[p];
    }

    @Override public String toString() { return name + "[" + item.id + " x" + ore.length + "]"; }
}
