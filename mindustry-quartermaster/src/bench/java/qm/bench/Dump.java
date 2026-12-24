package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.model.*;
import qm.plan.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Writes what limits any plan on a map as JSON, for tools/bound.py. Arguments: map, radius, seconds, file. */
public final class Dump{
    public static void main(String[] args){
        String map = args[0];
        int radius = Integer.parseInt(args[1]);
        double seconds = Double.parseDouble(args[2]);
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            CoreBuild core = Team.sharded.core();
            Problem[] out = {null};
            Agent agent = new Agent(Team.sharded, Inspect.around(core, radius), new Play.ChargedBrain(), q -> {
                out[0] = q.problem;
                return null;
            });
            agent.horizon = seconds;
            agent.update();
            try{
                Files.writeString(Path.of(args[3]), json(out[0]));
            }catch(IOException e){
                throw new UncheckedIOException(e);
            }
        });
    }

    private static String json(Problem p){
        Catalog cat = p.cat;
        Grid g = p.grid;
        double[] price = Prices.stockValue(cat, Prices.derive(cat, p.oreTiles(), p.fixedPrices), p.fixedPrices);
        //ore tiles by item and by the number of tiles that lie between them and the core
        Map<List<Integer>, Integer> ore = new TreeMap<>(Comparator.<List<Integer>>comparingInt(k -> k.get(0)).thenComparingInt(k -> k.get(1)));
        for(int y = 0; y < g.h; y++){
            for(int x = 0; x < g.w; x++){
                int i = g.ore[g.idx(x, y)];
                if(!g.usable(x, y) || i < 0) continue;
                int dx = Math.max(0, Math.max(g.coreX - x, x - g.coreX - g.coreSize + 1)), dy = Math.max(0, Math.max(g.coreY - y, y - g.coreY - g.coreSize + 1));
                ore.merge(List.of(i, Math.max(0, dx + dy - 1)), 1, Integer::sum);
            }
        }
        boolean[] hand = p.byHand();
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"horizon\":").append(p.horizon).append(",\"impatience\":").append(p.impatience).append(",\"satiation\":").append(Economy.SATIATION).append(",\"capacity\":").append(p.capacity);
        sb.append(",\"items\":[").append(Arrays.stream(cat.items).map(i -> "\"" + i.name + "\"").collect(Collectors.joining(","))).append("]");
        sb.append(",\"price\":").append(Arrays.toString(price)).append(",\"stock\":").append(Arrays.toString(p.stock));
        sb.append(',').append(unit(p.core.unit, hand));
        sb.append(",\"ore\":[").append(ore.entrySet().stream().map(e -> "[" + e.getKey().get(0) + "," + e.getKey().get(1) + "," + e.getValue() + "]").collect(Collectors.joining(","))).append("]");
        sb.append(",\"drills\":[").append(cat.drills.stream().map(d -> block(d) + ",\"power\":" + d.power + ",\"water\":" + d.water + ",\"boost\":" + d.waterBoost + ",\"rate\":[" + IntStream.range(0, price.length).mapToObj(i -> String.valueOf(d.rate(i, 1))).collect(Collectors.joining(",")) + "]}").collect(Collectors.joining(","))).append("]");
        sb.append(",\"belts\":[").append(cat.belts.stream().map(b -> block(b) + ",\"capacity\":" + Math.max(b.capacity, b.nominal) + "}").collect(Collectors.joining(","))).append("]");
        sb.append(",\"crafters\":[").append(cat.crafters.stream().map(c -> block(c) + ",\"holds\":" + Vars.content.block(c.id).itemCapacity + ",\"power\":" + c.power + ",\"in\":" + Arrays.toString(c.in) + ",\"out\":" + Arrays.toString(c.out) + "}").collect(Collectors.joining(","))).append("]");
        sb.append(",\"generators\":[").append(cat.generators.stream().map(b -> block(b) + ",\"power\":" + b.power + ",\"burn\":" + b.burn + ",\"fuel\":" + Arrays.toString(b.fuel) + "}").collect(Collectors.joining(","))).append("]");
        int water = 0;
        for(int i = 0; i < g.w * g.h; i++) if(g.water[i] > 0 && g.zone[i]) water++;
        if(cat.pump != null) sb.append(",\"pump\":").append(block(cat.pump)).append(",\"perTile\":").append(cat.pump.perTile).append(",\"tiles\":").append(water).append("}");
        if(cat.unloader != null) sb.append(",\"unloader\":").append(block(cat.unloader)).append(",\"rate\":").append(cat.unloaderRate).append("}");
        sb.append(",\"cores\":[").append(cat.cores.stream().filter(c -> c.size > p.core.size).map(c -> block(c) + ",\"capacity\":" + c.capacity + "," + unit(c.unit, hand) + "}").collect(Collectors.joining(","))).append("]");
        return sb.append("}").toString();
    }

    /** What the unit of a core can do. */
    private static String unit(Catalog.Builder u, boolean[] hand){
        return "\"hand\":[" + IntStream.range(0, hand.length).mapToObj(i -> String.valueOf(hand[i] && u.mineRate[i] > 0 ? u.mineRate[i] : 0)).collect(Collectors.joining(",")) + "],\"build\":" + u.buildSpeed
            + ",\"carry\":{\"load\":" + u.itemCapacity + ",\"cooldown\":" + Vars.state.rules.itemDepositCooldown + "}";
    }

    private static String block(Catalog.Block b){
        return "{\"name\":\"" + b.name + "\",\"size\":" + b.size + ",\"seconds\":" + b.buildSeconds + ",\"cost\":" + Arrays.toString(b.cost);
    }
}
