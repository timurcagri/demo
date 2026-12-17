package econ.mod;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.UnitTypes;
import mindustry.game.Team;
import mindustry.maps.Map;
import mindustry.type.Item;
import mindustry.world.Tile;
import mindustry.world.blocks.production.Drill;

import java.util.TreeMap;

import static mindustry.Vars.*;

/** Prints what the real engine says about the constants the planner relies on. */
public final class Probe {
    public static void main(String[] args) {
        String mapName = args.length > 0 ? args[0] : "serpulo/groundZero";
        Map map = EngineBoot.loadMap(mapName);
        System.out.println("map " + map.name() + " " + world.width() + "x" + world.height());
        var core = Team.sharded.core();
        System.out.println("core " + core.block.name + " at " + core.tileX() + "," + core.tileY() + " size " + core.block.size
                + " cap " + core.storageCapacity + " items " + core.items);
        TreeMap<String, Integer> ores = new TreeMap<>();
        for (Tile t : world.tiles) {
            Item d = t.drop();
            if (d != null && !t.solid()) ores.merge(d.name, 1, Integer::sum);
        }
        System.out.println("drillable tiles " + ores);
        System.out.println("conveyor displayedSpeed " + ((mindustry.world.blocks.distribution.Conveyor) Blocks.conveyor).displayedSpeed + " titanium " + ((mindustry.world.blocks.distribution.Conveyor) Blocks.titaniumConveyor).displayedSpeed);
        Drill md = (Drill) Blocks.mechanicalDrill;
        System.out.println("mech drill time copper " + md.getDrillTime(Items.copper) + " -> rate(4 ore) " + 60f * 4 / md.getDrillTime(Items.copper));
        System.out.println("alpha buildSpeed " + UnitTypes.alpha.buildSpeed + " speed " + UnitTypes.alpha.speed);
        System.out.println("mech drill buildTime " + Blocks.mechanicalDrill.buildTime + " conveyor " + Blocks.conveyor.buildTime
                + " press " + Blocks.graphitePress.buildTime + " junction " + Blocks.junction.buildTime + " bridge " + Blocks.itemBridge.buildTime);
        System.out.println("rules buildSpeed " + state.rules.buildSpeed(Team.sharded) + " refund " + state.rules.deconstructRefundMultiplier
                + " buildCostMult " + state.rules.buildCostMultiplier);
    }
}
