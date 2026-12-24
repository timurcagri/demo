package qm.game;

import arc.struct.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.blocks.liquid.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.consumers.*;
import qm.model.*;

import java.util.*;

/** Translates the content of the running game, under the active rules, into the planner's catalog. */
public final class CatalogReader{
    private final Team team;
    private final Rules rules;
    private final int n;
    /** Items that some floor or ore overlay yields. */
    private final boolean[] ground;

    private CatalogReader(Team team, Rules rules){
        this.team = team;
        this.rules = rules;
        n = Vars.content.items().size;
        ground = new boolean[n];
        for(Block b : Vars.content.blocks()){
            if(b instanceof Floor f && f.itemDrop != null && !f.wallOre) ground[f.itemDrop.id] = true;
        }
    }

    public static Catalog read(Team team, Rules rules){
        return new CatalogReader(team, rules).read();
    }

    /** Whether the team could construct this block right now, resources aside. */
    private boolean available(Block b){
        return b != null && b.requirements.length > 0 && b.isPlaceable() && b.environmentBuildable() && b.isOnPlanet(rules.planet)
            && b.unlockedNowHost() && !rules.isBanned(b);
    }

    private Catalog read(){
        Catalog c = new Catalog();
        c.items = new Catalog.Item[n];
        for(Item i : Vars.content.items()){
            Catalog.Item o = new Catalog.Item();
            o.id = i.id;
            o.name = i.name;
            o.hardness = i.hardness;
            o.buildWeight = i.cost;
            o.buildable = i.buildable;
            o.lowPriority = i.lowPriority;
            o.flammability = i.flammability;
            o.explosiveness = i.explosiveness;
            c.items[i.id] = o;
        }
        c.refund = rules.deconstructRefundMultiplier;
        for(Block b : Vars.content.blocks()){
            if(available(b)) for(ItemStack s : b.requirements) c.items[s.item.id].uses++;
        }

        for(Block b : Vars.content.blocks()){
            if(b instanceof CoreBlock core){
                //cores are not "available" as free standing blocks, but can replace smaller ones
                boolean current = team.core() != null && team.core().block == b;
                if(current || available(b)) c.cores.add(core(core));
                continue;
            }
            if(!available(b)) continue;
            if(b.subclass == Drill.class) c.drills.add(drill((Drill)b));
            else if(b.subclass == Conveyor.class) c.belts.add(belt((Conveyor)b));
            else if(b.subclass == GenericCrafter.class) addCrafter(c, (GenericCrafter)b);
            else if(b instanceof SolarGenerator || b.subclass == ConsumeGenerator.class) addGenerator(c, (PowerGenerator)b);
            else if(b.subclass == PowerNode.class) c.nodes.add(node((PowerNode)b));
            else if(b.subclass == StorageBlock.class){
                if(((StorageBlock)b).coreMerge) c.storages.add(storage((StorageBlock)b));
            }else if(b.subclass == Pump.class) addPump(c, (Pump)b);
        }

        c.drills.removeIf(d -> {
            for(Catalog.Item i : c.items) if(d.canMine(i.id)) return false;
            return true;
        });
        c.drills.sort(Comparator.<Catalog.Drill>comparingInt(d -> d.tier).thenComparingDouble(d -> d.size));
        c.belts.sort(Comparator.comparingDouble(b -> b.capacity));
        c.cores.sort(Comparator.comparingInt(b -> b.capacity));
        c.storages.sort(Comparator.comparingInt(b -> b.capacity));
        c.nodes.sort(Comparator.comparingDouble(b -> b.range));
        c.generators.sort(Comparator.comparingDouble(b -> b.power));

        c.junction = simple(Blocks.junction);
        c.bridge = simple(Blocks.itemBridge);
        c.router = simple(Blocks.router);
        c.sorter = simple(Blocks.sorter);
        c.invertedSorter = simple(Blocks.invertedSorter);
        c.underflow = simple(Blocks.underflowGate);
        c.overflow = simple(Blocks.overflowGate);
        c.unloader = rules.allowCoreUnloaders ? simple(Blocks.unloader) : null;
        c.conduit = simple(Blocks.conduit);
        c.liquidRouter = simple(Blocks.liquidRouter);
        c.liquidBridge = simple(Blocks.bridgeConduit);
        c.bridgeRange = ((ItemBridge)Blocks.itemBridge).range;
        c.liquidBridgeRange = ((ItemBridge)Blocks.bridgeConduit).range;
        c.unloaderRate = 60.0 / ((Unloader)Blocks.unloader).speed;
        return c;
    }

    private Catalog.Block simple(Block b){
        return available(b) ? fill(new Catalog.Block(), b) : null;
    }

    private <T extends Catalog.Block> T fill(T o, Block b){
        o.id = b.id;
        o.name = b.name;
        o.size = b.size;
        o.cost = new double[n];
        for(ItemStack s : b.requirements) o.cost[s.item.id] += Math.round(s.amount * rules.buildCostMultiplier);
        o.buildSeconds = b.buildTime * rules.buildCostMultiplier / 60.0 / Math.max(rules.buildSpeed(team), 1e-6);
        return o;
    }

    private static double powerUse(Block b){
        double use = 0;
        for(Consume cons : b.consumers) if(cons instanceof ConsumePower p && !cons.optional) use += p.usage;
        return use;
    }

    private Catalog.Drill drill(Drill b){
        Catalog.Drill o = fill(new Catalog.Drill(), b);
        o.tier = b.tier;
        o.power = powerUse(b);
        o.secondsPerItem = new double[n];
        for(Item i : Vars.content.items()){
            boolean can = ground[i.id] && i.hardness <= b.tier && (b.blockedItems == null || !b.blockedItems.contains(i));
            o.secondsPerItem[i.id] = can ? b.getDrillTime(i) / 60.0 : Double.NaN;
        }
        for(Consume cons : b.consumers){
            if(cons instanceof ConsumeLiquid l && cons.optional && cons.booster && l.liquid == Liquids.water){
                o.water = l.amount;
                o.waterBoost = b.liquidBoostIntensity * b.liquidBoostIntensity;
            }
        }
        return o;
    }

    private Catalog.Belt belt(Conveyor b){
        Catalog.Belt o = fill(new Catalog.Belt(), b);
        o.nominal = b.displayedSpeed;
        //drills load belts from the side and leave gaps; measured in the engine this costs 10-15% of the nominal throughput
        o.capacity = b.displayedSpeed * 0.88;
        //items advance by `speed` tiles per tick (Conveyor.updateTile)
        o.tilesPerSecond = b.speed * 60;
        return o;
    }

    private void addCrafter(Catalog c, GenericCrafter b){
        if(b.outputItems == null || b.outputItems.length == 0 || b.outputLiquids != null) return;
        Catalog.Crafter o = fill(new Catalog.Crafter(), b);
        o.in = new double[n];
        o.out = new double[n];
        o.craftSeconds = b.craftTime / 60.0;
        for(Consume cons : b.consumers){
            if(cons.optional) continue;
            if(cons instanceof ConsumeItems ci){
                for(ItemStack s : ci.items) o.in[s.item.id] += s.amount / o.craftSeconds;
            }else if(!(cons instanceof ConsumePower)){
                return; //needs a liquid or something else that the planner does not route
            }
        }
        for(ItemStack s : b.outputItems) o.out[s.item.id] += s.amount / o.craftSeconds;
        o.product = b.outputItems[0].item.id;
        o.power = powerUse(b);
        c.crafters.add(o);
    }

    private void addGenerator(Catalog c, PowerGenerator b){
        Catalog.Generator o = fill(new Catalog.Generator(), b);
        o.power = b.powerProduction;
        o.fuel = new boolean[n];
        if(b instanceof SolarGenerator){
            double light = Math.max(0, mindustry.world.meta.Attribute.light.env() + (rules.lighting ? 1 - rules.ambientLight.a : 1));
            o.power *= rules.solarMultiplier * light;
        }else{
            ConsumeGenerator g = (ConsumeGenerator)b;
            boolean items = false;
            for(Consume cons : b.consumers){
                if(cons.optional || cons instanceof ConsumeItemExplode) continue;
                if(cons instanceof ConsumeItemFilter f){
                    items = true;
                    for(Item i : Vars.content.items()) o.fuel[i.id] = f.filter.get(i) && i.explosiveness < 0.3f;
                }else{
                    return;
                }
            }
            if(!items || g.outputLiquid != null) return;
            o.burn = 60.0 / g.itemDuration;
        }
        if(o.power > 1e-6) c.generators.add(o);
    }

    private Catalog.Node node(PowerNode b){
        Catalog.Node o = fill(new Catalog.Node(), b);
        o.range = b.laserRange;
        o.maxLinks = b.maxNodes;
        return o;
    }

    private Catalog.Storage storage(StorageBlock b){
        Catalog.Storage o = fill(new Catalog.Storage(), b);
        o.capacity = b.itemCapacity;
        return o;
    }

    private void addPump(Catalog c, Pump b){
        if(powerUse(b) > 0 || c.pump != null && c.pump.size <= b.size) return;
        Catalog.Pump o = fill(new Catalog.Pump(), b);
        o.perTile = b.pumpAmount;
        c.pump = o;
    }

    private Catalog.Core core(CoreBlock b){
        Catalog.Core o = fill(new Catalog.Core(), b);
        o.capacity = b.itemCapacity;
        o.unit = builder(b.unitType);
        return o;
    }

    public Catalog.Builder builder(UnitType u){
        Catalog.Builder o = new Catalog.Builder();
        o.name = u.name;
        o.buildSpeed = u.buildSpeed;
        o.mineTier = u.mineTier;
        o.itemCapacity = u.itemCapacity;
        o.speed = u.speed * 60 / Vars.tilesize;
        o.buildRange = u.buildRange / Vars.tilesize;
        o.mineRate = new double[n];
        for(Item i : Vars.content.items()){
            boolean can = ground[i.id] && u.mineSpeed > 0 && u.mineTier >= i.hardness && u.mineFloor;
            o.mineRate[i.id] = can ? 60.0 * u.mineSpeed * rules.unitMineSpeed(team) / (50 + (u.mineHardnessScaling ? i.hardness * 15 : 15)) : Double.NaN;
        }
        return o;
    }

    /** Engine content referenced by planner ids; null if the block is not available in this game. */
    public static Block block(Catalog.Block b){
        return b == null ? null : Vars.content.block(b.id);
    }

    public static Seq<Item> items(){
        return Vars.content.items();
    }
}
