package qm.model;

import java.util.*;

/**
 * Everything the planner knows about the content of the game. Nothing in here is typed in by hand: the game adapter fills
 * it from the running game ({@code Vars.content} and the active rules), so balance patches, mods and custom rules are
 * picked up automatically.
 *
 * <p>Units used throughout the planner: seconds, tiles, items. Power is in units per tick, as displayed by the game / 60.
 */
public final class Catalog{
    public static final class Item{
        public int id;
        public String name;
        public int hardness;
        /** Seconds-per-item weight used by the game for construction time. */
        public double buildWeight;
        /** Whether anything can be constructed from this item. False for pure intermediates such as sand or coal. */
        public boolean buildable;
        /** Low priority items lose against any other ore under the same drill. */
        public boolean lowPriority;
        public double flammability, explosiveness;
        /** Number of blocks that can be built with this item; tells useful materials from curiosities such as scrap. */
        public int uses;

        @Override
        public String toString(){
            return name;
        }
    }

    public static class Block{
        /** Engine block id and name. */
        public int id;
        public String name;
        public int size = 1;
        /** Cost per item id, with rule multipliers already applied. */
        public double[] cost;
        /** Seconds needed by a builder with build speed 1. */
        public double buildSeconds;
        /** Offset from the lower left corner of the footprint to the tile the game uses as the origin. */
        public int origin(){
            return (size - 1) / 2;
        }

        @Override
        public String toString(){
            return name;
        }
    }

    public static final class Drill extends Block{
        public int tier;
        /** Seconds a drill needs per item, divided by the number of ore tiles below it; NaN when it cannot be mined. */
        public double[] secondsPerItem;
        /** Power use per tick; 0 for unpowered drills. */
        public double power;
        /** Optional water boost: consumption per tick and resulting rate multiplier. */
        public double water, waterBoost = 1;

        public boolean canMine(int item){
            return !Double.isNaN(secondsPerItem[item]);
        }

        public double rate(int item, int count){
            return canMine(item) ? count / secondsPerItem[item] : 0;
        }
    }

    public static final class Belt extends Block{
        /** Items per second that a belt reliably carries when it is loaded from the side by drills. */
        public double capacity;
        /** Items per second when fed from behind. */
        public double nominal;
        /** Tiles an item travels per second. */
        public double tilesPerSecond;
    }

    public static final class Crafter extends Block{
        /** Items per second consumed and produced at full speed. */
        public double[] in, out;
        /** Main product. */
        public int product;
        public double power;
        public double craftSeconds;
    }

    public static final class Generator extends Block{
        /** Power per tick. */
        public double power;
        /** Items burned per second; 0 for generators that need nothing (solar). */
        public double burn;
        /** Items accepted as fuel. */
        public boolean[] fuel;
    }

    public static final class Node extends Block{
        /** Laser range in tiles, measured from the centre of the node to the edge of the target. */
        public double range;
        public int maxLinks;
    }

    public static final class Storage extends Block{
        public int capacity;
    }

    public static final class Core extends Block{
        public int capacity;
        public Builder unit;
    }

    /** Stats of the unit that a core type provides. */
    public static final class Builder{
        public String name;
        public double buildSpeed;
        public int mineTier;
        /** Items per second by hand mining, NaN when the unit cannot mine the item. */
        public double[] mineRate;
        /** Tiles per second. */
        public double speed;
        /** Tiles. */
        public double buildRange;
        public int itemCapacity;
    }

    /** Pump standing on one or more liquid tiles; {@code perTile} is the output per tick and tile. */
    public static final class Pump extends Block{
        public double perTile;
    }

    public Item[] items = {};
    /** Ordered by tier, then by speed. */
    public List<Drill> drills = new ArrayList<>();
    /** Ordered by capacity. */
    public List<Belt> belts = new ArrayList<>();
    public List<Crafter> crafters = new ArrayList<>();
    public List<Generator> generators = new ArrayList<>();
    public List<Node> nodes = new ArrayList<>();
    public List<Storage> storages = new ArrayList<>();
    /** Ordered by capacity. */
    public List<Core> cores = new ArrayList<>();
    public Block junction, bridge, router, sorter, invertedSorter, underflow, overflow, unloader;
    public Block conduit, liquidRouter, liquidBridge;
    public Pump pump;
    /** Number of tiles between two bridge ends, plus one. */
    public int bridgeRange = 4, liquidBridgeRange = 4;
    /** Items per second moved by one unloader. */
    public double unloaderRate = 11;
    /** Fraction of the cost returned when something is taken down. */
    public double refund = 0.5;

    public int itemCount(){
        return items.length;
    }

    private volatile Map<Integer, Block> byId;

    private List<Block> all(){
        List<Block> out = new ArrayList<>();
        for(List<? extends Block> l : List.of(drills, belts, crafters, generators, nodes, storages, cores)) out.addAll(l);
        for(Block b : new Block[]{junction, bridge, router, sorter, invertedSorter, underflow, overflow, unloader, conduit, liquidRouter, liquidBridge, pump}) if(b != null) out.add(b);
        return out;
    }

    /** Catalog entry for an engine block id, or null if the planner has no use for the block. */
    public Block block(int id){
        Map<Integer, Block> m = byId;
        if(m == null){
            m = new HashMap<>();
            for(Block b : all()) m.put(b.id, b);
            byId = m;
        }
        return m.get(id);
    }

    /** Whether another catalog offers the same blocks with the same properties. */
    public boolean same(Catalog o){
        return signature().equals(o.signature());
    }

    private String signature(){
        StringBuilder sb = new StringBuilder();
        for(Block b : all()){
            //which smaller cores exist does not matter, and depends on the one that stands
            if(b instanceof Core c && c != cores.get(cores.size() - 1)) continue;
            sb.append(b.id).append(Arrays.toString(b.cost)).append(b.buildSeconds);
            if(b instanceof Drill d) sb.append(Arrays.toString(d.secondsPerItem)).append(d.water).append(d.waterBoost);
            if(b instanceof Generator g) sb.append(g.power);
            if(b instanceof Core c) sb.append(Arrays.toString(c.unit.mineRate));
        }
        return sb.toString();
    }

    public int item(String name){
        for(Item i : items) if(i.name.equals(name)) return i.id;
        return -1;
    }

    public Crafter crafterFor(int product){
        for(Crafter c : crafters) if(c.product == product) return c;
        return null;
    }

    public <T extends Block> T byName(List<T> list, String name){
        for(T b : list) if(b.name.equals(name)) return b;
        return null;
    }

    /** Lowest tier drill able to mine the item, or null. */
    public Drill firstDrill(int item){
        for(Drill d : drills) if(d.canMine(item)) return d;
        return null;
    }

    /** The simplest belt. When there is none yet, no belts are planned, and this one only stands for numbers that nobody uses. */
    public Belt belt(){
        if(!belts.isEmpty()) return belts.get(0);
        Belt b = new Belt();
        b.name = "no belt";
        b.size = 1;
        b.cost = zero();
        b.capacity = b.nominal = b.tilesPerSecond = 1;
        return b;
    }

    public double[] zero(){
        return new double[items.length];
    }
}
