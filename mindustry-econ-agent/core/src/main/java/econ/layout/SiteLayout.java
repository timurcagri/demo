package econ.layout;

import econ.model.Catalog;
import econ.model.Res;
import econ.plan.Site;
import econ.route.Router;

import java.util.ArrayList;
import java.util.List;

/**
 * Tile-level realisation of one {@link Site}: the belt (trunk + lane), the drill slots in build order and
 * the optional press. The planner never sees tiles; it only sees the {@link Site} derived here, and the
 * executor turns "build slot k of site s" back into concrete placements through this class.
 */
public final class SiteLayout {

    /** A 2x2 drill position (bottom-left corner of the footprint) and what it will mine. */
    public record Slot(int bx, int by, int ore, int beltsNeeded) {}

    public final int id;
    public final Res item;
    /** downstream-first: index 0 touches the core (or the press), the last cell is the far end of the lane. */
    public final List<Router.Cell> belts;
    public final List<Slot> slots;
    /** bottom-left of the press footprint, or null. */
    public final int[] press;
    public final int trunkLength;
    public final double beltCap;

    public SiteLayout(int id, Res item, List<Router.Cell> belts, List<Slot> slots, int[] press, int trunkLength) {
        this.id = id;
        this.item = item;
        this.belts = belts;
        this.slots = slots;
        this.press = press;
        this.trunkLength = trunkLength;
        this.beltCap = Catalog.CONVEYOR_THROUGHPUT;
    }

    /** A later trunk crossed this one: the tile at (x,y) is now a junction. */
    public void setKind(int x, int y, Grid.Kind kind) {
        for (int i = 0; i < belts.size(); i++) {
            Router.Cell c = belts.get(i);
            if (c.x() == x && c.y() == y) belts.set(i, new Router.Cell(x, y, c.rot(), kind, c.link()));
        }
    }

    /** cost vector of belt cell {@code i}: conveyor 1 cu, junction 3 cu, bridge end 6 cu + 6 lead. */
    public static int[] cellCost(Grid.Kind k) {
        return switch (k) {
            case JUNCTION -> Catalog.JUNCTION_COST;
            case BRIDGE -> Catalog.BRIDGE_COST;
            default -> Catalog.CONVEYOR_COST;
        };
    }

    /** Belt cells that must exist before slot {@code k} works, minus the first {@code alreadyBuilt}. */
    public List<Integer> beltRange(int alreadyBuilt, int k) {
        List<Integer> out = new ArrayList<>();
        for (int i = alreadyBuilt; i < slots.get(k).beltsNeeded(); i++) out.add(i);
        return out;
    }

    /** Converts to the planner's abstract site: per-slot ore counts and incremental belt (+press) cost. */
    public Site toSite(double distToCore) {
        int s = slots.size();
        int[] ore = new int[s];
        int[][] extra = new int[s][Res.N];
        double[] latency = new double[s];
        int[] tiles = new int[s];
        int built = 0;
        for (int k = 0; k < s; k++) {
            ore[k] = slots.get(k).ore();
            int need = Math.max(built, slots.get(k).beltsNeeded());
            latency[k] = Catalog.deliveryLatency(slots.get(k).beltsNeeded());
            for (int i = built; i < need; i++) {
                if (belts.get(i).kind() == Grid.Kind.CONVEYOR) tiles[k]++;     // only plain conveyors can become titanium ones
                int[] c = cellCost(belts.get(i).kind());
                for (int r = 0; r < Res.N; r++) extra[k][r] += c[r];
            }
            built = need;
            if (k == 0 && press != null) for (int r = 0; r < Res.N; r++) extra[k][r] += Catalog.GRAPHITE_PRESS.cost()[r];
        }
        return new Site(id, item.id + "#" + id, item, ore, extra, distToCore,
                press != null ? Catalog.GRAPHITE_PRESS : null, beltCap, latency, tiles);
    }
}
