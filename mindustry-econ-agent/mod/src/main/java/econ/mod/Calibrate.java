package econ.mod;

import econ.layout.Grid;
import econ.route.Router;
import arc.math.geom.Point2;
import arc.struct.Seq;
import mindustry.ai.types.BuilderAI;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.UnitTypes;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import static mindustry.Vars.*;

/**
 * Measures, in the real engine, the quantities the planner's model takes from the source code:
 * drill output, belt throughput, build time and upgrade behaviour. Disagreements here are model bugs.
 */
public final class Calibrate {
    static final Team T = Team.sharded;

    public static void main(String[] args) {
        EngineBoot.loadMap("serpulo/groundZero");
        drillRate();
        beltThroughput();
        buildTimes();
        upgradeInPlace();
    }

    static CoreBuild core() { return T.core(); }

    /** finds a 2x2 spot with `want` ore tiles of copper, free, near the core. */
    static Tile findDrillSpot(Item item, int ore, int minDist) {
        CoreBuild c = core();
        Tile best = null;
        int bestD = Integer.MAX_VALUE;
        for (int y = 2; y < world.height() - 3; y++)
            for (int x = 2; x < world.width() - 3; x++) {
                int n = 0;
                boolean ok = true;
                for (int dy = 0; dy < 2; dy++)
                    for (int dx = 0; dx < 2; dx++) {
                        Tile t = world.tile(x + dx, y + dy);
                        if (t.drop() == item && !t.solid()) n++;
                        if (!Build.validPlace(Blocks.conveyor, T, x + dx, y + dy, 0)) ok = false;
                    }
                int d = Math.abs(x - c.tileX()) + Math.abs(y - c.tileY());
                if (ok && n == ore && d >= minDist && d < bestD) { bestD = d; best = world.tile(x, y); }
            }
        return best;
    }

    static void clear() {
        EngineBoot.loadMap("serpulo/groundZero");
        core().items.clear();
    }

    /** Routes a belt from (sx,sy) to the core with the project's router and places it instantly. */
    static void connect(Grid g, int sx, int sy, int startDir) {
        java.util.List<Router.Target> targets = new java.util.ArrayList<>();
        for (int[] p : g.perimeter()) if (g.free(p[0], p[1])) targets.add(new Router.Target(p[0], p[1], g.rotTowardCore(p[0], p[1])));
        Router.Route r = Router.route(g, sx, sy, startDir, 0, targets, new Router.Params());
        if (r == null) throw new IllegalStateException("no route from " + sx + "," + sy);
        Router.Cell first = r.cells().get(0);
        int dir = first.x() > sx ? 0 : first.y() > sy ? 1 : first.x() < sx ? 2 : 3;
        MindustryAdapter.placeNow(new BuildPlan(sx, sy, dir, Blocks.conveyor), T);
        for (Router.Cell c : r.cells()) MindustryAdapter.placeNow(MindustryAdapter.beltPlan(c), T);
        // bridges link on construction; set configs explicitly for placed ones
        System.out.println("   routed " + r.cells().size() + " cells, bridges " + r.bridges() + ", junctions " + r.junctions());
    }

    static void drillRate() {
        clear();
        Grid g = MindustryAdapter.readGrid(T);
        Tile spot = findDrillSpot(Items.copper, 4, 8);
        int bx = spot.x, by = spot.y;
        for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++) g.put(bx + dx, by + dy, Grid.Kind.DRILL, 0, 0);
        MindustryAdapter.placeNow(MindustryAdapter.drillPlan(bx, by, false), T);
        connect(g, bx, by - 1, 3);
        updateAll();
        EngineBoot.step(60 * 20);                          // warm-up
        int before = core().items.get(Items.copper);
        EngineBoot.step(60 * 120);
        int got = core().items.get(Items.copper) - before;
        double rate = got / 120.0;
        System.out.printf("E1 drill: mech drill on 4 copper ore delivered %.4f items/s (formula %.4f)%n", rate, 60.0 * 4 / 650);
    }

    static void setConv(int x, int y, int rot) {
        Tile t = world.tile(x, y);
        if (t.block() != Blocks.air) t.removeNet();
        t.setBlock(Blocks.conveyor, T, rot);
    }

    static void updateAll() {
        for (Tile t : world.tiles) if (t.build != null && t.isCenter()) t.build.updateProximity();
    }

    /** A straight clear line of len+1 tiles ending on the core's edge. Returns {x0,y0,rot} of the tile next to the core. */
    static int[] freeLine(int len) {
        int cx = core().tileX(), cy = core().tileY();
        for (int d = 0; d < 4; d++) {
            for (int off = -1; off <= 1; off++) {
                // tile adjacent to the core on side d, shifted sideways by off
                int ax = cx + Grid.DX[d] * 2 + (d % 2 == 1 ? off : 0);
                int ay = cy + Grid.DY[d] * 2 + (d % 2 == 0 ? off : 0);
                boolean ok = true;
                for (int i = 0; i <= len && ok; i++)
                    ok = Build.validPlace(Blocks.conveyor, T, ax + Grid.DX[d] * i, ay + Grid.DY[d] * i, (d + 2) % 4);
                if (ok) return new int[]{ax, ay, d};
            }
        }
        throw new IllegalStateException("no clear line next to the core");
    }

    static void beltLine(Block belt, int len, boolean titanium) {
        clear();
        int[] l = freeLine(len);
        int d = l[2];
        Tile src = world.tile(l[0] + Grid.DX[d] * len, l[1] + Grid.DY[d] * len);
        src.setBlock(Blocks.itemSource, T, 0);
        src.build.configureAny(Items.copper);
        for (int i = 0; i < len; i++) {
            Tile t = world.tile(l[0] + Grid.DX[d] * i, l[1] + Grid.DY[d] * i);
            t.setBlock(belt, T, (d + 2) % 4);
        }
        updateAll();
        EngineBoot.step(60 * 10);
        int before = core().items.get(Items.copper);
        EngineBoot.step(60 * 60);
        double rate = (core().items.get(Items.copper) - before) / 60.0;
        System.out.printf("E2 belt: %s moved %.3f items/s (displayedSpeed %s)%n", belt.name, rate, titanium ? "10.0" : "5.0");
    }

    static void beltThroughput() {
        beltLine(Blocks.conveyor, 24, false);
        beltLine(Blocks.titaniumConveyor, 24, true);
    }

    static Unit spawnBuilder() {
        CoreBuild c = core();
        Unit u = UnitTypes.alpha.spawn(T, c.x, c.y);
        u.controller(new BuilderAI());
        return u;
    }

    static int ticksToBuild(Unit u, BuildPlan plan, int limit) {
        u.addBuild(plan);
        int t0 = 0;
        for (int t = 0; t < limit; t++) {
            EngineBoot.step(1);
            Tile tile = world.tile(plan.x, plan.y);
            if (tile.build != null && !(tile.build instanceof mindustry.world.blocks.ConstructBlock.ConstructBuild) && tile.block() == plan.block) return t + 1;
        }
        return -1;
    }

    static int waitBuilt(java.util.List<BuildPlan> plans, int limit) {
        for (int t = 0; t < limit; t++) {
            EngineBoot.step(1);
            boolean all = true;
            for (BuildPlan p : plans) if (!MindustryAdapter.built(p)) { all = false; break; }
            if (all) return t + 1;
        }
        return -1;
    }

    static void buildTimes() {
        clear();
        core().items.add(Items.copper, 2000);
        core().items.add(Items.lead, 500);
        core().items.add(Items.graphite, 200);
        Unit u = spawnBuilder();
        // near drill (inside build range) and far drill (outside it)
        Tile near = findDrillSpot(Items.copper, 4, 4);
        int dNear = Math.abs(near.x - core().tileX()) + Math.abs(near.y - core().tileY());
        int ticks = ticksToBuild(u, new BuildPlan(near.x, near.y, 0, Blocks.mechanicalDrill), 3000);
        System.out.printf("E3 build: mechanical drill %d tiles from the core took %d ticks (model: %.1f build, no flight inside 27.5 tiles)%n", dNear, ticks, 6.0 / 0.5);
        Tile far = findDrillSpot(Items.copper, 4, 45);
        if (far != null) {
            int dFar = Math.abs(far.x - core().tileX()) + Math.abs(far.y - core().tileY());
            ticks = ticksToBuild(u, new BuildPlan(far.x, far.y, 0, Blocks.mechanicalDrill), 6000);
            System.out.printf("E3 build: mechanical drill %d tiles away took %d ticks (model: %.1f build + %.1f flight)%n", dFar, ticks, 6.0 / 0.5, Math.max(0, dFar - 27.5) / 22.5 * 60);
        }
        int[] l = freeLine(40);
        java.util.List<BuildPlan> belts = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) belts.add(new BuildPlan(l[0] + Grid.DX[l[2]] * i, l[1] + Grid.DY[l[2]] * i, (l[2] + 2) % 4, Blocks.conveyor));
        for (BuildPlan p : belts) u.addBuild(p);
        int t30 = waitBuilt(belts, 6000);
        System.out.printf("E3 build: 30 conveyors took %d ticks (model 30 x %.1f = %.0f)%n", t30, 0.5 / 0.5, 30 * 0.5 / 0.5);
        ticks = ticksToBuild(u, new BuildPlan(core().tileX() - 6, core().tileY() - 8, 0, Blocks.graphitePress), 3000);
        System.out.printf("E3 build: graphite press took %d ticks (model %.1f)%n", ticks, 58.5 / 0.5);
    }

    static void upgradeInPlace() {
        clear();
        core().items.add(Items.copper, 500);
        core().items.add(Items.graphite, 100);
        Unit u = spawnBuilder();
        Tile spot = findDrillSpot(Items.copper, 4, 4);
        ticksToBuild(u, new BuildPlan(spot.x, spot.y, 0, Blocks.mechanicalDrill), 3000);
        System.out.println("E4 upgrade: validPlace(pneumatic over mechanical) = " + Build.validPlace(Blocks.pneumaticDrill, T, spot.x, spot.y, 0));
        int cu = core().items.get(Items.copper), gr = core().items.get(Items.graphite);
        int ticks = ticksToBuild(u, new BuildPlan(spot.x, spot.y, 0, Blocks.pneumaticDrill), 3000);
        System.out.printf("E4 upgrade: replace took %d ticks; copper %d -> %d, graphite %d -> %d (pneumatic cost 18 cu + 10 gr, refund model 6 cu)%n",
                ticks, cu, core().items.get(Items.copper), gr, core().items.get(Items.graphite));
    }
}
