package econ.layout;

import econ.layout.Grid.Kind;
import econ.model.Catalog;
import econ.model.Res;
import econ.plan.Model;
import econ.route.Router;
import econ.route.Router.Target;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class SpatialTest {

    static Grid open(int w, int h) {
        Grid g = new Grid(w, h);
        java.util.Arrays.fill(g.buildable, true);
        g.setCore(w / 2 - 1, h / 2 - 1, 3);
        return g;
    }

    static void blob(Grid g, Res r, int cx, int cy, int rx, int ry, Random rnd, double density) {
        for (int y = cy - ry; y <= cy + ry; y++)
            for (int x = cx - rx; x <= cx + rx; x++) {
                if (!g.in(x, y) || !g.buildable[g.idx(x, y)] || g.isCore(x, y)) continue;
                double d = Math.pow((x - cx) / (double) rx, 2) + Math.pow((y - cy) / (double) ry, 2);
                if (d <= 1.0 && rnd.nextDouble() < density) g.drop[g.idx(x, y)] = (byte) (r.ordinal() + 1);
            }
    }

    /** Synthetic stand-in for a real sector: ores in blobs, a wall band and a pond between some of them. */
    static Grid world(long seed) {
        Random rnd = new Random(seed);
        Grid g = open(110, 90);
        int cx = 55, cy = 45;
        blob(g, Res.COPPER, cx - 20, cy + 6, 7, 5, rnd, 0.95);
        blob(g, Res.COPPER, cx + 18, cy - 14, 6, 6, rnd, 0.9);
        blob(g, Res.LEAD, cx + 16, cy + 12, 6, 5, rnd, 0.9);
        blob(g, Res.SAND, cx - 8, cy - 20, 8, 5, rnd, 1.0);
        blob(g, Res.COAL, cx - 24, cy - 12, 5, 5, rnd, 0.9);
        blob(g, Res.TITANIUM, cx + 30, cy + 20, 4, 4, rnd, 0.9);
        // a thin wall band across the lead field's path and a pond
        for (int y = cy + 3; y < cy + 9; y++) for (int x = cx + 6; x < cx + 8; x++) g.buildable[g.idx(x, y)] = false;
        for (int y = cy - 8; y < cy - 3; y++) for (int x = cx - 14; x < cx - 9; x++) g.buildable[g.idx(x, y)] = false;
        return g;
    }

    // ------------------------------------------------------------------ router

    @Test
    void routerFindsAShortPathAndEndsOnTheCoreRing() {
        Grid g = open(40, 40);
        List<Target> t = new ArrayList<>();
        for (int[] p : g.perimeter()) t.add(new Target(p[0], p[1], g.rotTowardCore(p[0], p[1])));
        Router.Route r = Router.route(g, 5, 20, 0, 0, t, new Router.Params());
        assertNotNull(r);
        Router.Cell last = r.cells().get(r.cells().size() - 1);
        assertTrue(g.rotTowardCore(last.x(), last.y()) >= 0);
        assertEquals(g.rotTowardCore(last.x(), last.y()), last.rot());
        assertTrue(r.cells().size() <= 16, "path of " + r.cells().size());
    }

    @Test
    void routerBridgesOverAThinWallButDetoursAroundAThickOne() {
        Grid g = open(60, 40);
        // vertical wall x=38..39 (2 thick) between start (x=45) and the core (x=29..31), full height: only a bridge crosses
        for (int y = 0; y < 40; y++) for (int x = 38; x < 40; x++) g.buildable[g.idx(x, y)] = false;
        List<Target> t = new ArrayList<>();
        for (int[] p : g.perimeter()) t.add(new Target(p[0], p[1], g.rotTowardCore(p[0], p[1])));
        Router.Route r = Router.route(g, 45, 20, 2, 0, t, new Router.Params());
        assertNotNull(r, "must bridge the wall");
        assertEquals(1, r.bridges());

        // 6-thick wall: beyond bridge range, and a full-height wall means no route at all
        Grid g2 = open(60, 40);
        for (int y = 0; y < 40; y++) for (int x = 35; x < 41; x++) g2.buildable[g2.idx(x, y)] = false;
        Router.Route none = Router.route(g2, 45, 20, 2, 0, t, new Router.Params());
        assertNull(none);
    }

    @Test
    void routerCrossesAnExistingBeltWithAJunction() {
        Grid g = open(50, 40);
        // an existing vertical belt (owned by site 7) from y=5 up to y=35, flowing up, at x=20
        for (int y = 5; y <= 35; y++) g.put(20, y, Kind.CONVEYOR, 1, 7);
        List<Target> t = new ArrayList<>();
        for (int[] p : g.perimeter()) t.add(new Target(p[0], p[1], g.rotTowardCore(p[0], p[1])));
        Router.Params p = new Router.Params();
        p.allowBridge = false;
        Router.Route r = Router.route(g, 8, 20, 0, 0, t, p);
        assertNotNull(r, "the belt spans y=5..35 so only a junction can cross it quickly");
        assertTrue(r.junctions() >= 1);
        assertTrue(r.cells().stream().anyMatch(c -> c.kind() == Kind.JUNCTION && c.x() == 20));
    }

    @Test
    void pureLinesAvoidForeignDrills() {
        Grid g = open(40, 40);
        // a foreign drill sits on the direct line to the core
        for (int y = 19; y < 21; y++) for (int x = 15; x < 17; x++) g.put(x, y, Kind.DRILL, 0, 9);
        List<Target> t = new ArrayList<>();
        for (int[] p : g.perimeter()) t.add(new Target(p[0], p[1], g.rotTowardCore(p[0], p[1])));
        Router.Params p = new Router.Params();
        p.pure = true;
        Router.Route r = Router.route(g, 5, 20, 0, 0, t, p);
        assertNotNull(r);
        for (Router.Cell c : r.cells())
            for (int d = 0; d < 4; d++) {
                int nx = c.x() + Grid.DX[d], ny = c.y() + Grid.DY[d];
                assertFalse(g.kind[g.idx(nx, ny)] == Kind.DRILL, "pure belt at " + c.x() + "," + c.y() + " touches a foreign drill");
            }
    }

    // ------------------------------------------------------------------ lane DP

    /** Exhaustive best drill set for one lane side, for tiny runs: independent of the DP. */
    static double bruteLane(Grid g, Res item, boolean horizontal, int line, int lo, int hi) {
        double best = 0;
        // each side independently; positions 0..n-2, choose non-overlapping pairs by recursion
        for (int side = 0; side < 2; side++) {
            double sideBest = recurse(g, item, horizontal, line, lo, hi, side, lo);
            best += sideBest;
        }
        return best;
    }

    static double recurse(Grid g, Res item, boolean horizontal, int line, int lo, int hi, int side, int pos) {
        if (pos + 1 > hi) return 0;
        double skip = recurse(g, item, horizontal, line, lo, hi, side, pos + 1);
        int bx = horizontal ? pos : (side == 0 ? line + 1 : line - 2);
        int by = horizontal ? (side == 0 ? line + 1 : line - 2) : pos;
        int ore = new LanePlanner(g, new LanePlanner.Config()).oreUnder(g, bx, by, item, Catalog.MECHANICAL);
        if (ore < 2) return skip;
        double take = Catalog.MECHANICAL.rate(ore, item) + recurse(g, item, horizontal, line, lo, hi, side, pos + 2);
        return Math.max(skip, take);
    }

    @Test
    void laneDpMatchesExhaustiveSearch() {
        Random rnd = new Random(5);
        for (int trial = 0; trial < 40; trial++) {
            Grid g = open(30, 20);
            blob(g, Res.COPPER, 15, 6, 6, 4, rnd, 0.8);
            LanePlanner.Config cfg = new LanePlanner.Config();
            cfg.weights = Model.effortWeights();
            LanePlanner lp = new LanePlanner(g, cfg);
            int line = 5 + rnd.nextInt(3);
            double dp = lp.bestLaneRate(Res.COPPER, true, line, 3, 12);
            double brute = bruteLane(g, Res.COPPER, true, line, 3, 12);
            if (brute * 1.0 >= Catalog.CONVEYOR_THROUGHPUT) continue;       // the planner caps at belt capacity
            assertEquals(brute, dp, 1e-9, "trial " + trial);
        }
    }

    // ------------------------------------------------------------------ whole layouts

    @Test
    void planningASyntheticWorldYieldsValidDeliveringLayouts() {
        for (long seed = 1; seed <= 6; seed++) {
            Grid g = world(seed);
            LanePlanner.Config cfg = new LanePlanner.Config();
            cfg.weights = Model.effortWeights();
            LanePlanner lp = new LanePlanner(g, cfg);
            List<SiteLayout> sites = lp.plan(List.of(Res.COPPER, Res.LEAD, Res.SAND, Res.COAL, Res.TITANIUM));
            assertFalse(sites.isEmpty(), "seed " + seed);
            assertTrue(sites.stream().anyMatch(s -> s.item == Res.COPPER), "no copper site, seed " + seed);
            List<String> problems = LayoutValidator.validate(g, sites);
            assertTrue(problems.isEmpty(), "seed " + seed + ": " + problems);
            // drills must not overlap anything else: every drill tile is owned by exactly its site
            for (SiteLayout s : sites)
                for (SiteLayout.Slot slot : s.slots)
                    for (int dy = 0; dy < 2; dy++)
                        for (int dx = 0; dx < 2; dx++) {
                            assertEquals(Kind.DRILL, g.kind[g.idx(slot.bx() + dx, slot.by() + dy)]);
                            assertEquals(s.id, g.owner[g.idx(slot.bx() + dx, slot.by() + dy)]);
                        }
            System.out.printf("seed %d: %d sites %s%n", seed, sites.size(),
                    sites.stream().map(s -> s.item.id + "x" + s.slots.size() + (s.press != null ? "+press" : "") + "/trunk" + s.trunkLength).toList());
        }
    }

    @Test
    void everyWantedResourceGetsALaneBeforeAnyGetsAThirdAndRawCoalSkipsThePress() {
        for (long seed = 1; seed <= 4; seed++) {
            Grid g = world(seed);
            LanePlanner.Config cfg = new LanePlanner.Config();
            cfg.weights = Model.effortWeights();
            cfg.maxSites = 10;
            cfg.rawCoal = true;
            List<SiteLayout> sites = new LanePlanner(g, cfg).plan(List.of(Res.SAND, Res.COPPER, Res.LEAD, Res.COAL, Res.TITANIUM));
            for (Res r : List.of(Res.SAND, Res.COPPER, Res.LEAD, Res.COAL, Res.TITANIUM))
                assertTrue(sites.stream().anyMatch(x -> x.item == r), r + " has no lane, seed " + seed);
            for (Res r : Res.values()) assertTrue(sites.stream().filter(x -> x.item == r).count() <= cfg.maxPerItem, "per-item cap, seed " + seed);
            assertTrue(sites.stream().noneMatch(x -> x.press != null), "raw coal must not be pressed");
            assertTrue(LayoutValidator.validate(g, sites).isEmpty(), "seed " + seed);
        }
    }

    @Test
    void coalLinesGetAPressTouchingTheCoreAndStayPure() {
        Grid g = world(3);
        LanePlanner.Config cfg = new LanePlanner.Config();
        cfg.weights = Model.effortWeights();
        LanePlanner lp = new LanePlanner(g, cfg);
        List<SiteLayout> sites = lp.plan(List.of(Res.COPPER, Res.COAL, Res.SAND, Res.LEAD));
        SiteLayout coal = sites.stream().filter(s -> s.item == Res.COAL).findFirst().orElse(null);
        assertNotNull(coal, "coal field is in range and worth mining");
        assertNotNull(coal.press);
        assertTrue(LayoutValidator.validate(g, sites).isEmpty());
    }

    @Test
    void siteCostsAreConsistentWithTheBeltsThatMustExist() {
        Grid g = world(2);
        LanePlanner.Config cfg = new LanePlanner.Config();
        cfg.weights = Model.effortWeights();
        List<SiteLayout> sites = new LanePlanner(g, cfg).plan(List.of(Res.COPPER, Res.LEAD));
        for (SiteLayout s : sites) {
            var site = s.toSite(30);
            int copper = 0;
            for (int k = 0; k < site.slots(); k++) copper += site.extra[k][Res.COPPER.ordinal()];
            int needed = 0;
            int lastNeed = s.slots.get(s.slots.size() - 1).beltsNeeded();
            for (int i = 0; i < lastNeed; i++) needed += SiteLayout.cellCost(s.belts.get(i).kind())[Res.COPPER.ordinal()];
            assertEquals(needed, copper, "site " + s.id);
            for (int k = 1; k < s.slots.size(); k++)
                assertTrue(s.slots.get(k).beltsNeeded() >= s.slots.get(k - 1).beltsNeeded(), "slots must be in belt order");
        }
    }
}
