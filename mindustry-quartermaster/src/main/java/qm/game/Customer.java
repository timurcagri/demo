package qm.game;

import mindustry.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.blocks.units.*;
import mindustry.world.consumers.*;
import qm.plan.*;

import java.io.*;

/** A tile that the player wants to be supplied with an item, and how well that works. */
public final class Customer{
    /** Items per second for consumers that do not tell what they need. */
    private static final double ORDINARY = 1;
    /** Seconds over which the appetite of a consumer is averaged. */
    private static final double MEMORY = 40;

    public final int id, x, y;
    public final Item item;
    /** Items per second, or 0 to derive it from what stands on the tile. */
    public double rate;
    /** Importance relative to an ordinary demand. */
    public double weight = 1;

    /** Share of the time in which the consumer was at work or would have taken more. */
    double hunger = 1;
    /** Items that the consumer should have got by hand up to now, minus those that it got. */
    double due = 1e9;
    /** Share of the demand that arrives on belts, and items per second that are to be brought by hand, according to the plan. */
    double belt, hand;
    /** Items brought by hand so far. */
    public int carried;
    /** Why no belt leads there, or null. */
    public String problem;
    /** What the agent bases its plans on; a change means that it has to think again. */
    private int seen;

    public Customer(int id, int x, int y, Item item){
        this.id = id;
        this.x = x;
        this.y = y;
        this.item = item;
    }

    void write(DataOutput out) throws IOException{
        out.writeInt(id);
        out.writeShort(x);
        out.writeShort(y);
        out.writeUTF(item.name);
        out.writeDouble(rate);
        out.writeDouble(weight);
        out.writeInt(carried);
    }

    /** Returns null if the item does not exist any more. */
    static Customer read(DataInput in) throws IOException{
        int id = in.readInt(), x = in.readShort(), y = in.readShort();
        Item item = Vars.content.item(in.readUTF());
        Customer c = new Customer(id, x, y, item);
        c.rate = in.readDouble();
        c.weight = in.readDouble();
        c.carried = in.readInt();
        return item == null ? null : c;
    }

    /** Share of the demand that is covered, by belt or by hand, as far as is known. */
    public double share(){
        double all = rate > 0 ? rate : hand > 0 ? hand / Math.max(1e-6, 1 - belt) : 0;
        return Math.min(1, belt + (all <= 0 ? 0 : hand / all));
    }

    /** Consumer on the tile, or null if the tile is empty or only holds a belt of the agent. */
    Building building(Agent agent){
        Building b = Vars.world.build(x, y);
        return b == null || b.team != agent.team || agent.owns(b) || b instanceof mindustry.world.blocks.ConstructBlock.ConstructBuild ? null : b;
    }

    /** Whether the building has any use for the item. */
    static boolean takes(Building b, Item item){
        Block k = b.block;
        if(k instanceof ItemTurret t) return t.ammoTypes.containsKey(item);
        if(k instanceof StorageBlock || k.group == mindustry.world.meta.BlockGroup.transportation) return true;
        return k.hasItems && (item.id < k.itemFilter.length && k.itemFilter[item.id] || b.acceptItem(b, item));
    }

    /** Items per second that the building uses when it is busy. */
    public static double appetite(Building b, Item item){
        Block k = b.block;
        if(k instanceof ItemTurret t){
            var bullet = t.ammoTypes.get(item);
            return bullet == null ? 0 : 60 / t.reload * bullet.reloadMultiplier * Math.max(1, t.ammoPerShot) / Math.max(1, bullet.ammoMultiplier);
        }
        if(k instanceof UnitFactory f && b instanceof UnitFactory.UnitFactoryBuild u){
            if(u.currentPlan < 0 || u.currentPlan >= f.plans.size) return 0;
            UnitFactory.UnitPlan plan = f.plans.get(u.currentPlan);
            for(ItemStack s : plan.requirements) if(s.item == item) return s.amount * 60 / plan.time;
            return 0;
        }
        double seconds = k instanceof GenericCrafter c ? c.craftTime / 60 : k instanceof ConsumeGenerator g ? g.itemDuration / 60
            : k instanceof NuclearReactor n ? n.itemDuration / 60 : k instanceof Reconstructor r ? r.constructTime / 60 : 0;
        if(seconds <= 0) return ORDINARY;
        for(Consume c : k.consumers){
            if(c instanceof ConsumeItems i) for(ItemStack s : i.items) if(s.item == item) return s.amount / seconds;
        }
        return 1 / seconds;
    }

    /** Observes the consumer; to be called regularly with the seconds that have passed. Returns whether something important changed. */
    boolean watch(Agent agent, UnitType unit, double seconds){
        Building b = building(agent), end = b == null ? Vars.world.build(x, y) : b;
        boolean hungry = end == null || !(end.team == agent.team) || end.acceptStack(item, 1, null) > 0;
        //a well supplied factory is always full, but it goes on consuming
        boolean busy = b != null && b.block.hasConsumers && b.efficiency > 0;
        hunger += ((hungry || busy ? 1 : 0) - hunger) * Math.min(1, seconds / MEMORY);
        double most = b == null ? 0 : Math.max(batch(b, unit), rate(b) * 20);
        due = Math.min(most, due + byHand(b) * seconds);
        int now = b == null ? 0 : b.pos() * 31 + b.block.id * 7 + (b.block.rotate ? b.rotation : 0) + (takes(b, item) ? 1 : 0) + 1;
        boolean changed = now != seen;
        seen = now;
        return changed;
    }

    /** Items per second that the unit should bring. */
    double byHand(Building b){
        //belts need time to fill, and the model is not always right; so help out when the consumer is about to run dry
        return b != null && belt > 0 && starving(b) ? rate(b) : hand;
    }

    /** Items per second that the consumer takes when it is not full. */
    double rate(Building b){
        return rate > 0 ? rate : b == null ? ORDINARY : appetite(b, item);
    }

    /** Most that the building takes at once and that the unit can carry. */
    int batch(Building b, UnitType unit){
        int room = b.block instanceof ItemTurret t && t.ammoTypes.containsKey(item) ? (int)(t.maxAmmo / t.ammoTypes.get(item).ammoMultiplier)
            : b.block instanceof Conveyor ? 3 : b.getMaximumAccepted(item);
        return Math.max(1, Math.min(room, unit.itemCapacity));
    }

    /** Whether the building is going to run out of the item within seconds. */
    private boolean starving(Building b){
        if(b instanceof Turret.TurretBuild t && b.block instanceof Turret k) return t.totalAmmo < k.maxAmmo * 0.3;
        if(b.block.group == mindustry.world.meta.BlockGroup.transportation || b.items == null) return false;
        return b.items.get(item) < Math.min(b.getMaximumAccepted(item) * 0.3, rate(b) * 5);
    }

    /** Smallest load that is worth a trip: more customers mean fewer trips to each of them. */
    int load(Building b, UnitType unit, int customers){
        return (int)Math.max(1, Math.min(batch(b, unit) * 0.7, Math.ceil(rate(b) * TRIP_EVERY * Math.max(1, customers / 3.0))));
    }

    /** Seconds between two trips to the same customer. */
    private static final double TRIP_EVERY = 12;

    /** How the planner sees this customer, or null if there is no point in bringing the item there. */
    Demand demand(Agent agent, UnitType unit, int offX, int offY){
        Tile t = Vars.world.tile(x, y);
        Building b = building(agent);
        if(t == null || b != null && !takes(b, item)) return null;
        Demand d = new Demand();
        d.id = id;
        d.x = x - offX;
        d.y = y - offY;
        d.item = item.id;
        d.weight = weight;
        d.rate = rate(b) * Math.max(0.1, hunger);
        if(d.rate <= 0) return null;
        if(b == null) return d;
        int o = (b.block.size - 1) / 2;
        d.size = b.block.size;
        d.bx = b.tile.x - o - offX;
        d.by = b.tile.y - o - offY;
        //belts do not accept items from the side that they lead to
        if(b.block instanceof Conveyor || b.block instanceof Duct) d.entry = 15 & ~(1 << ((b.rotation + 2) & 3));
        if(b.allowDeposit()) d.carry = Drone.tripSeconds(unit, b) / load(b, unit, agent.customers.size());
        return d;
    }

    /** What the player should know. */
    public String status(Agent agent){
        Building b = building(agent);
        if(b != null && !takes(b, item)) return Agent.name(b.block) + " does not take " + Agent.name(item);
        if(belt > 0.99) return "supplied by belt";
        String s = belt > 0 ? Math.round(belt * 100) + "% by belt" : null;
        if(hand > 0) return s == null ? "supplied by hand" : s + ", the rest by hand";
        return s != null ? s : problem != null ? problem : "no belt yet";
    }
}
