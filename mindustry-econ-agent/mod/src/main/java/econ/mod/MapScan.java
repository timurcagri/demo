package econ.mod;

import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.Tile;

import java.util.TreeMap;

import static mindustry.Vars.*;

/** Lists, per bundled map, the drillable ore within reach of the core: which maps can feed a smelter module and titanium belts. */
public final class MapScan {
    public static void main(String[] args) {
        String[] maps = args.length > 0 ? args : new String[] {"groundZero", "frozenForest", "craters", "biomassFacility", "ruinousShores", "windsweptIslands",
                "stainedMountains", "tarFields", "fungalPass", "overgrowth", "saltFlats", "extractionOutpost", "coastline", "facility32m", "taintedWoods", "frontier", "atolls", "infestedCanyons", "crateredBattleground", "cruxscape", "weatheredChannels", "mycelialBastion", "testingGrounds"};
        for (String m : maps) {
            try {
                EngineBoot.loadMap(m.contains("/") ? m : "serpulo/" + m);
                var core = Team.sharded.core();
                if (core == null) { System.out.printf("%-22s no core for the sharded team%n", m); continue; }
                TreeMap<String, Integer> near = new TreeMap<>();
                for (Tile t : world.tiles) {
                    Item d = t.drop();
                    if (d == null || t.solid()) continue;
                    if (Math.hypot(t.x - core.tileX(), t.y - core.tileY()) <= 70) near.merge(d.name, 1, Integer::sum);
                }
                System.out.printf("%-22s %3dx%-3d core %-14s @%3d,%-3d  ore<=70 tiles: %s%n", m, world.width(), world.height(), core.block.name, core.tileX(), core.tileY(), near);
            } catch (Throwable e) {
                System.out.printf("%-22s unavailable: %s%n", m, String.valueOf(e).split("\n")[0]);
            }
        }
    }
}
