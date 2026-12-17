package econ.mod;

import econ.layout.SiteLayout;
import econ.model.Catalog;
import econ.model.Res;
import econ.plan.Model;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.UnitTypes;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static mindustry.Vars.*;

/**
 * Calibration E6-E8 for the full economy: does a core-fed smelter module produce what the model says, do
 * titanium belts cut the delivery latency by the predicted factor, and what does the Foundation upgrade cost
 * and give. Each experiment prints the engine's number next to the model's.
 */
public final class Plants {
    static final Team T = Team.sharded;

    public static void main(String[] args) {
        EngineBoot.loadMap("serpulo/groundZero");
        hubSmelter();
        titaniumLatency();
        foundation();
    }

    // ---- E6: hub smelter module ------------------------------------------------------------------

    /** Cells of a block footprint with bottom-left (bx,by). */
    static int[][] cells(int bx, int by, int size) {
        int[][] c = new int[size * size][];
        for (int i = 0; i < size; i++) for (int j = 0; j < size; j++) c[i * size + j] = new int[]{bx + i, by + j};
        return c;
    }

    /** Rotates the east-side template by {@code rot} quarter turns around the core centre; returns bottom-left of the rotated footprint. */
    static int[] place(int cx, int cy, int dx, int dy, int size, int rot) {
        int minx = Integer.MAX_VALUE, miny = Integer.MAX_VALUE;
        for (int[] c : cells(dx, dy, size)) {
            int x = c[0], y = c[1];
            for (int r = 0; r < rot; r++) { int nx = -y, ny = x; x = nx; y = ny; }
            minx = Math.min(minx, x);
            miny = Math.min(miny, y);
        }
        return new int[]{cx + minx, cy + miny};
    }

    /** Build plan for block {@code b} whose bottom-left footprint tile is {@code bl}. */
    static BuildPlan plan(Block b, int[] bl, Item config) {
        BuildPlan p = new BuildPlan(bl[0] + (b.size == 1 ? 0 : -b.sizeOffset), bl[1] + (b.size == 1 ? 0 : -b.sizeOffset), 0, b);
        if (config != null) p.config = config;
        return p;
    }

    static void put(Block b, int[] bl, Item config) { MindustryAdapter.placeNow(plan(b, bl, config), T); }

    static void hubSmelter() {
        CoreBuild core = T.core();
        int cx = core.tileX(), cy = core.tileY();
        for (int rot = 0; rot < 4; rot++) {
            EngineBoot.loadMap("serpulo/groundZero");
            core = T.core();
            // east-side template, core centre at (0,0): smelter 2x2 at (2,1); coal unloader (2,0); sand unloader (1,2); generator (3,0)
            int[] smelter = place(cx, cy, 2, 1, 2, rot), coal = place(cx, cy, 2, 0, 1, rot), sand = place(cx, cy, 1, 2, 1, rot), gen = place(cx, cy, 3, 0, 1, rot);
            boolean ok = Build.validPlace(Blocks.siliconSmelter, T, smelter[0], smelter[1], 0)
                    && Build.validPlace(Blocks.combustionGenerator, T, gen[0], gen[1], 0);
            if (!ok) { System.out.println("E6 side " + rot + ": not placeable, trying the next side"); continue; }
            core.items.clear();
            core.items.add(Items.coal, 3000);
            core.items.add(Items.sand, 3000);
            put(Blocks.siliconSmelter, smelter, null);
            put(Blocks.combustionGenerator, gen, null);
            put(Blocks.unloader, coal, Items.coal);
            put(Blocks.unloader, sand, Items.sand);
            EngineBoot.step(60 * 10);                               // warm-up
            int si0 = core.items.get(Items.silicon), coal0 = core.items.get(Items.coal), sand0 = core.items.get(Items.sand);
            int secs = 60;
            EngineBoot.step(60 * secs);
            double si = (core.items.get(Items.silicon) - si0) / (double) secs;
            double dc = (coal0 - core.items.get(Items.coal)) / (double) secs, ds = (sand0 - core.items.get(Items.sand)) / (double) secs;
            var sb = world.tile(smelter[0], smelter[1]).build;
            System.out.printf(Locale.ROOT, "E6 hub smelter module (side %d): silicon %.3f/s (model %.2f), coal draw %.3f/s (model %.2f), sand draw %.3f/s (model %.2f); power status %.2f, efficiency %.2f%n",
                    rot, si, Catalog.SMELTER_HUB.out()[Res.SILICON.ordinal()], dc, Catalog.SMELTER_HUB.in()[Res.COAL.ordinal()], ds, Catalog.SMELTER_HUB.in()[Res.SAND.ordinal()],
                    sb == null ? -1 : sb.power.status, sb == null ? -1 : sb.efficiency);
            return;
        }
        System.out.println("E6: no side of the core could take the template");
    }

    // ---- E7: titanium belts -----------------------------------------------------------------------

    static void titaniumLatency() {
        System.out.printf("%-8s %6s | %9s %9s | %9s %9s%n", "site", "belts", "plain lat", "model", "ti lat", "model");
        for (int site : new int[]{1, 4}) {
            double[] lat = new double[2];
            int belts = 0;
            double[] model = new double[2];
            for (int ti = 0; ti < 2; ti++) {
                EngineBoot.loadMap("serpulo/groundZero");
                EngineAgent a = EngineAgent.create(LiveAgent.DEFAULT_WANTED, 8, Model.effortWeights());
                SiteLayout l = a.layouts.get(site);
                CoreBuild core = T.core();
                core.items.clear();
                belts = l.slots.get(0).beltsNeeded();
                for (BuildPlan p : MindustryAdapter.beltPlans(l, 0, belts)) {
                    if (ti == 1 && p.block == Blocks.conveyor) p = new BuildPlan(p.x, p.y, p.rotation, Blocks.titaniumConveyor);
                    MindustryAdapter.placeNow(p, T);
                }
                MindustryAdapter.placeNow(MindustryAdapter.drillPlan(l.slots.get(0).bx(), l.slots.get(0).by(), !a.model.sites[site].mechOk), T);
                Item item = content.item(a.model.sites[site].delivers().id);
                int at60 = 0, total = 0;
                int ticks = 60 * 150;
                for (int t = 0; t < ticks; t++) { logic.update(); total = core.items.get(item); if (t == 3600) at60 = total; }
                double steady = (total - at60) / 90.0;
                lat[ti] = steady > 0 ? 150 - total / steady : Double.NaN;
                model[ti] = a.model.sites[site].latency(0, ti);
            }
            System.out.printf(Locale.ROOT, "site %-3d %6d | %8.1fs %8.1fs | %8.1fs %8.1fs%n", site, belts, lat[0], model[0], lat[1], model[1]);
        }
    }

    // ---- E8: Foundation ---------------------------------------------------------------------------

    static void foundation() {
        EngineBoot.loadMap("serpulo/groundZero");
        CoreBuild core = T.core();
        int cx = core.tileX(), cy = core.tileY();
        core.items.clear();                                   // the engine only allows the upgrade once the core holds the full cost
        core.items.add(Items.copper, 3500);
        core.items.add(Items.lead, 3500);
        core.items.add(Items.silicon, 2500);
        boolean valid = Build.validPlace(Blocks.coreFoundation, T, cx, cy, 0);
        System.out.println("E8 Foundation over the shard: validPlace = " + valid + " (shard cap " + core.storageCapacity + ")");
        if (!valid) return;
        var builder = UnitTypes.alpha.spawn(T, core.x, core.y);
        builder.controller(new mindustry.ai.types.BuilderAI());
        BuildPlan plan = new BuildPlan(cx, cy, 0, Blocks.coreFoundation);
        System.out.println("E8 before addBuild: block " + world.tile(cx, cy).block().name + ", copper " + core.items.get(Items.copper));
        builder.addBuild(plan);
        EngineBoot.step(1);
        System.out.println("E8 after one tick: block " + world.tile(cx, cy).block().name + ", build " + world.tile(cx, cy).build.getClass().getSimpleName()
                + ", copper " + T.core().items.get(Items.copper));
        int ticks = 1;
        while (ticks < 60 * 600 && !(world.tile(cx, cy).block() == Blocks.coreFoundation && world.tile(cx, cy).build != null
                && !(world.tile(cx, cy).build instanceof mindustry.world.blocks.ConstructBlock.ConstructBuild))) { logic.update(); ticks++; }
        CoreBuild now = T.core();
        double modelSecs = Catalog.buildTicks(Catalog.CORE_TIERS[1].upgradeCost(), 1.0) / (60.0 * 0.5);
        System.out.printf(Locale.ROOT, "E8 Foundation built in %.1f s (model %.1f s); core is now %s, capacity %d, copper %d lead %d silicon %d%n",
                ticks / 60.0, modelSecs, now.block.name, now.storageCapacity, now.items.get(Items.copper), now.items.get(Items.lead), now.items.get(Items.silicon));
    }
}
