package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.model.*;

/** Prints the catalog and the derived prices for a map. */
public final class Inspect{
    static Zone around(CoreBuild core, int radius){
        Zone z = Zone.ofWorld();
        z.rect(core.tile.x - radius, core.tile.y - radius, core.tile.x + radius, core.tile.y + radius, true);
        return z;
    }

    static int[] oreTiles(Grid g, Catalog cat){
        int[] out = new int[cat.itemCount()];
        for(int y = 0; y < g.h; y++) for(int x = 0; x < g.w; x++) if(g.usable(x, y) && g.ore[g.idx(x, y)] >= 0) out[g.ore[g.idx(x, y)]]++;
        return out;
    }

    public static void main(String[] args){
        Headless.run(() -> {
            for(String map : args){
                Headless.loadMap(map, 1);
                CoreBuild core = Team.sharded.core();
                Catalog cat = CatalogReader.read(Team.sharded, Vars.state.rules);
                Grid g = WorldScanner.scan(Team.sharded, around(core, 40), core, null, null);
                int[] ore = oreTiles(g, cat);
                double[] p = Prices.derive(cat, ore, null);
                System.out.println("== " + map + " core " + core.block.name + " grid " + g.w + "x" + g.h);
                if(map.equals(args[0])){
                    System.out.println("drills:");
                    for(var d : cat.drills) System.out.printf("  %-18s size %d tier %d power %.2f water %.3f x%.2f  build %.2fs copper %.3f/s titanium %.3f/s cost %s%n", d.name, d.size, d.tier, d.power, d.water, d.waterBoost, d.buildSeconds, d.rate(cat.item("copper"), d.size*d.size), d.rate(cat.item("titanium"), d.size*d.size), cost(cat, d));
                    for(var d : cat.belts) System.out.printf("  %-18s cap %.2f nominal %.2f speed %.2f tiles/s cost %s%n", d.name, d.capacity, d.nominal, d.tilesPerSecond, cost(cat, d));
                    for(var d : cat.crafters) System.out.printf("  %-18s size %d power %.2f in %s out %s cost %s build %.1f%n", d.name, d.size, d.power, vec(cat, d.in), vec(cat, d.out), cost(cat, d), d.buildSeconds);
                    for(var d : cat.generators) System.out.printf("  %-18s size %d power %.2f burn %.2f cost %s%n", d.name, d.size, d.power, d.burn, cost(cat, d));
                    for(var d : cat.nodes) System.out.printf("  %-18s size %d range %.1f links %d cost %s%n", d.name, d.size, d.range, d.maxLinks, cost(cat, d));
                    for(var d : cat.storages) System.out.printf("  %-18s size %d cap %d cost %s%n", d.name, d.size, d.capacity, cost(cat, d));
                    for(var d : cat.cores) System.out.printf("  %-18s size %d cap %d unit %s build %.2f mine copper %.2f/s speed %.1f tiles/s cost %s%n", d.name, d.size, d.capacity, d.unit.name, d.unit.buildSpeed, d.unit.mineRate[cat.item("copper")], d.unit.speed, cost(cat, d));
                    for(var d : new Catalog.Block[]{cat.junction, cat.bridge, cat.router, cat.sorter, cat.underflow, cat.unloader, cat.conduit, cat.liquidRouter, cat.pump}) if(d != null) System.out.printf("  %-18s size %d cost %s build %.2f%n", d.name, d.size, cost(cat, d), d.buildSeconds);
                }
                StringBuilder sb = new StringBuilder("prices:");
                for(var i : cat.items) if(i.id < 16) sb.append(String.format(" %s=%.2f(%d)", i.name, p[i.id], ore[i.id]));
                System.out.println(sb);
            }
        });
    }

    static String cost(Catalog cat, Catalog.Block b){
        return vec(cat, b.cost);
    }

    static String vec(Catalog cat, double[] v){
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < v.length; i++) if(v[i] != 0) sb.append(sb.length() == 0 ? "" : "+").append(v[i] == Math.rint(v[i]) ? String.valueOf((int)v[i]) : String.format("%.2f", v[i])).append(cat.items[i].name);
        return sb.toString();
    }
}
