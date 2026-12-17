package econ.mod;

import arc.math.geom.Point2;
import econ.layout.Grid;
import econ.layout.Grid.Kind;
import econ.layout.SiteLayout;
import econ.model.Res;
import econ.route.Router;
import mindustry.content.Blocks;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.util.ArrayList;
import java.util.List;

import static mindustry.Vars.*;

/** Translates between the engine's world and the engine-independent {@link Grid} / {@link BuildPlan}s. */
public final class MindustryAdapter {
    private MindustryAdapter() {}

    /** Snapshot of terrain, ores and the core. Buildability uses the engine's own placement rules. */
    public static Grid readGrid(Team team) {
        Grid g = new Grid(world.width(), world.height());
        for (int y = 0; y < g.h; y++)
            for (int x = 0; x < g.w; x++) {
                Tile t = world.tile(x, y);
                int i = g.idx(x, y);
                Item d = t.solid() ? null : t.drop();
                Res r = d == null ? null : Res.byId(d.name);
                if (r != null) g.drop[i] = (byte) (r.ordinal() + 1);
                g.buildable[i] = Build.validPlace(Blocks.conveyor, team, x, y, 0);
                if (t.build != null && t.team() == team && !(t.build instanceof CoreBuild)) g.kind[i] = Kind.BLOCKED;
            }
        CoreBuild core = team.core();
        int size = core.block.size;
        int x0 = core.tileX() - (size - 1) / 2, y0 = core.tileY() - (size - 1) / 2;
        g.setCore(x0, y0, size);
        return g;
    }

    /** Block origin tile for a footprint whose bottom-left tile is (bx,by). */
    public static int originOffset(Block b) { return -b.sizeOffset; }

    public static BuildPlan drillPlan(int bx, int by, boolean pneumatic) {
        Block b = pneumatic ? Blocks.pneumaticDrill : Blocks.mechanicalDrill;
        return new BuildPlan(bx + originOffset(b), by + originOffset(b), 0, b);
    }

    public static BuildPlan pressPlan(int bx, int by) {
        Block b = Blocks.graphitePress;
        return new BuildPlan(bx + originOffset(b), by + originOffset(b), 0, b);
    }

    /** Plan for one belt cell of a site; bridge inputs carry the relative link to their output end. */
    public static BuildPlan beltPlan(Router.Cell c) {
        return switch (c.kind()) {
            case JUNCTION -> new BuildPlan(c.x(), c.y(), 0, Blocks.junction);
            case BRIDGE -> {
                BuildPlan p = new BuildPlan(c.x(), c.y(), c.rot(), Blocks.itemBridge);
                if (c.link() > 0) p.config = new Point2(Grid.DX[c.rot()] * c.link(), Grid.DY[c.rot()] * c.link());
                yield p;
            }
            default -> new BuildPlan(c.x(), c.y(), c.rot(), Blocks.conveyor);
        };
    }

    /**
     * True when {@code team} already has a finished block of this kind standing there, facing the planned way for
     * rotating blocks. A derelict block left on the map (facility maps are full of them) does not count: it is
     * not ours and may point anywhere, so the plan must still be carried out over it.
     */
    public static boolean built(BuildPlan p, Team team) {
        Tile t = world.tile(p.x, p.y);
        return t != null && t.block() == p.block && t.build != null && t.team() == team
                && !(t.build instanceof mindustry.world.blocks.ConstructBlock.ConstructBuild)
                && (!p.block.rotate || t.build.rotation == p.rotation);
    }

    public static boolean built(BuildPlan p) { return built(p, Team.sharded); }

    /** All belt plans of {@code layout} from index {@code from} (inclusive) to {@code to} (exclusive), skipping what exists. */
    public static List<BuildPlan> beltPlans(SiteLayout layout, int from, int to) { return beltPlans(layout, from, to, Team.sharded); }

    public static List<BuildPlan> beltPlans(SiteLayout layout, int from, int to, Team team) {
        List<BuildPlan> out = new ArrayList<>();
        for (int i = from; i < to; i++) {
            BuildPlan p = beltPlan(layout.belts.get(i));
            Tile t = world.tile(p.x, p.y);
            if (t != null && t.team() == team && t.block() instanceof mindustry.world.blocks.storage.CoreBlock) continue;   // the Foundation grew over this cell
            if (!built(p, team)) out.add(p);
        }
        return out;
    }

    /** Places a plan instantly (no builder, no cost): used by calibration scaffolding only. */
    public static void placeNow(BuildPlan p, Team team) {
        Tile t = world.tile(p.x, p.y);
        if (t.block() != Blocks.air && t.team() == team && !(t.block() instanceof mindustry.world.blocks.storage.CoreBlock)) t.removeNet();
        t.setBlock(p.block, team, p.rotation);
        if (p.config != null && t.build != null) t.build.configureAny(p.config);
    }
}
