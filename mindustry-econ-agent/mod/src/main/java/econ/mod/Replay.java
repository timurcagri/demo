package econ.mod;

import arc.util.Time;
import econ.layout.Grid;
import econ.layout.SiteLayout;
import econ.model.Res;
import econ.plan.Model;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.io.MapIO;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.io.*;
import java.util.*;

import static mindustry.Vars.*;

/**
 * Records a full-economy engine run as terrain + per-frame building deltas + stocks, for an external renderer
 * (the engine here is headless, so there is nothing to screen-capture). Usage:
 * {@code Replay [map] [recordSeconds] [planHorizon] [outDir] [msPerDecision] [firstMs]}.
 */
public final class Replay {
    public static void main(String[] args) throws IOException {
        String map = args.length > 0 ? args[0] : "serpulo/facility32m";
        double seconds = args.length > 1 ? Double.parseDouble(args[1]) : 1500;
        double horizon = args.length > 2 ? Double.parseDouble(args[2]) : 4200;
        File out = new File(args.length > 3 ? args[3] : "replay");
        double ms = args.length > 4 ? Double.parseDouble(args[4]) : 50, firstMs = args.length > 5 ? Double.parseDouble(args[5]) : 2000;
        out.mkdirs();

        EngineBoot.loadMap(map);
        Team team = Team.sharded;
        double[] w = Model.effortWeights();
        Grid g = MindustryAdapter.readGrid(team);
        EngineAgent.Template tpl = EngineAgent.reserveTemplate(g, team, true);
        List<SiteLayout> layouts = EngineAgent.planLayouts(g, LiveAgent.DEFAULT_WANTED, 10, w, true);
        EngineAgent agent = EngineAgent.create(team, layouts, w, EngineAgent.Options.FULL, tpl);

        // terrain as the in-game minimap colours it
        try (DataOutputStream t = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(new File(out, "terrain.bin"))))) {
            t.writeInt(world.width()); t.writeInt(world.height());
            for (int y = 0; y < world.height(); y++)
                for (int x = 0; x < world.width(); x++) {
                    Tile tile = world.tile(x, y);
                    t.writeInt(MapIO.colorFor(tile.floor(), tile.block(), tile.overlay(), Team.derelict));
                }
        }

        CoreBuild core = team.core();
        core.items.clear();
        int[] start = EngineFull.loadout("mid");
        for (Res r : Res.values()) if (content.item(r.id) != null && start[r.ordinal()] > 0) core.items.add(content.item(r.id), start[r.ordinal()]);

        EngineAgent.AnytimeStrategy strat = new EngineAgent.AnytimeStrategy(ms, firstMs, 0);
        EngineAgent.Driver driver = agent.new Driver(strat, now -> horizon, EngineAgent.Latency.NONE, false);

        try (PrintWriter o = new PrintWriter(new BufferedWriter(new FileWriter(new File(out, "frames.txt"))))) {
            StringBuilder hdr = new StringBuilder("R");
            for (Res r : Res.values()) hdr.append(' ').append(r.id);
            o.println(hdr);
            o.println("M " + map + " " + world.width() + " " + world.height());
            for (int i = 0; i < agent.model.sites.length; i++) o.println("S " + i + " " + agent.model.sites[i].item.id);
            Map<Integer, String> prev = new HashMap<>();
            int total = (int) (seconds * 60), every = 60, seen = 0;
            double[] w2 = w;
            for (int tick = 0; tick <= total; tick++) {
                double now = tick / 60.0;
                driver.tick(now);
                logic.update();
                if (tick % every != 0) continue;
                core = team.core();
                StringBuilder f = new StringBuilder();
                double value = 0;
                f.append(String.format(Locale.ROOT, "F %.1f", now));
                StringBuilder items = new StringBuilder();
                for (Res r : Res.values()) {
                    int n = content.item(r.id) == null ? 0 : core.items.get(content.item(r.id));
                    items.append(' ').append(n);
                    value += w2[r.ordinal()] * n;
                }
                Unit builder = Groups.unit.find(u -> u.team == team);
                f.append(String.format(Locale.ROOT, " %.0f %d %.1f %.1f", value, core.storageCapacity, builder == null ? -1 : builder.x / 8f, builder == null ? -1 : builder.y / 8f));
                o.println(f + " |" + items + " | " + driver.flight());
                while (seen < driver.events.size()) o.println("E " + driver.events.get(seen++).trim());
                // building deltas
                Map<Integer, String> cur = new HashMap<>();
                for (var b : team.data().buildings) {
                    Block blk = b.block;
                    String name = blk.name;
                    String extra = "";
                    if (b instanceof ConstructBuild cb && cb.current != null) { blk = cb.current; name = "construct:" + blk.name; }
                    else if (b instanceof Drill.DrillBuild db && db.dominantItem != null) extra = " " + db.dominantItem.name;
                    int bx = b.tile.x + blk.sizeOffset, by = b.tile.y + blk.sizeOffset;
                    int size = blk.size;
                    int rot = blk.rotate ? b.rotation : 0;
                    cur.put(b.tile.pos(), bx + " " + by + " " + size + " " + name + " " + rot + extra);
                }
                for (var e : cur.entrySet()) if (!e.getValue().equals(prev.get(e.getKey()))) o.println("+ " + e.getValue());
                for (var e : prev.entrySet()) if (!cur.containsKey(e.getKey())) { String[] p = e.getValue().split(" "); o.println("- " + p[0] + " " + p[1] + " " + p[2]); }
                prev = cur;
            }
        }
        driver.close();
        System.out.println("recorded " + seconds + " s of " + map + " to " + out);
        System.exit(0);
    }
}
