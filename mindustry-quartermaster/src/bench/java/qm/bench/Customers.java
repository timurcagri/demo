package qm.bench;

import mindustry.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.plan.*;

import java.util.*;

/**
 * Consumers for tests. The specification is a list like "graphite@10,-5:0.8;sand@-9,3:1:tile": item, position relative to the
 * core, items per second, and what is there: "tile" for an empty tile, or the name of a block, a container if nothing is given.
 * Containers and belts are emptied at the given rate, turrets shoot all the time; the rest works like in the game.
 */
final class Customers{
    private static final class One{
        Item item;
        Tile tile;
        double rate, appetite, got, asked, progress;
        Block block;
        Customer customer;
        int first = -1, dirt, before, shots;
    }

    private final List<One> list = new ArrayList<>();

    private Agent agent;

    Customers(String spec, CoreBuild core, Agent agent){
        this.agent = agent;
        for(String s : spec.split(";")) add(s, core);
    }

    void add(String spec, CoreBuild core){
        for(String s : new String[]{spec}){
            if(s.isBlank()) continue;
            String[] a = s.split("@"), b = a[1].split(":"), c = b[0].split(",");
            One o = new One();
            o.item = Vars.content.item(a[0].trim());
            o.rate = b.length > 1 ? Double.parseDouble(b[1]) : 1;
            o.block = b.length < 3 ? Blocks.container : b[2].equals("tile") ? null : Vars.content.block(b[2]);
            o.tile = Vars.world.tile(core.tile.x + Integer.parseInt(c[0]), core.tile.y + Integer.parseInt(c[1]));
            if(o.block != null && o.tile.build == null) o.tile.setNet(o.block, Team.sharded, 0);
            if(o.block instanceof mindustry.world.blocks.defense.turrets.ItemTurret k) k.alwaysShooting = true;
            o.customer = new Customer(list.size() + 1, o.tile.x, o.tile.y, o.item);
            o.customer.rate = o.rate;
            if(o.rate == 0) o.rate = Customer.appetite(o.tile.build, o.item);
            agent.customers.add(o.customer);
            list.add(o);
        }
    }

    /** Continues after the game has been loaded again. */
    void rebind(Agent agent){
        this.agent = agent;
        for(One o : list){
            o.tile = Vars.world.tile(o.tile.x, o.tile.y);
            for(Customer c : agent.customers) if(c.id == o.customer.id) o.customer = c;
        }
    }

    /** Once per tick. */
    void update(int t){
        for(One o : list){
            Building b = o.tile.build;
            o.asked += o.rate / 60;
            if(b instanceof mindustry.world.blocks.defense.turrets.ItemTurret.ItemTurretBuild k && o.block == b.block){
                shoot(o, k, t);
                continue;
            }
            if(b instanceof mindustry.world.blocks.production.GenericCrafter.GenericCrafterBuild k && o.block == b.block){
                craft(o, k, t);
                continue;
            }
            if(o.block != null ? b == null || b.block != o.block : !(b instanceof mindustry.world.blocks.distribution.Conveyor.ConveyorBuild)) continue;
            o.appetite = Math.min(o.appetite + o.rate / 60, 5);
            while(o.appetite >= 1 && b.items.has(o.item)){
                b.removeStack(o.item, 1);
                o.appetite--;
                o.got++;
                if(o.first == -1) o.first = t;
            }
            for(Item i : Vars.content.items()) if(i != o.item && b.items.has(i)) o.dirt = Math.max(o.dirt, b.items.get(i));
        }
    }

    private void arrived(One o, int items, int t){
        if(items <= 0) return;
        o.got += items;
        if(o.first == -1) o.first = t;
    }

    /** Counts the ammunition that a turret has got: what it has shot, and what it has more than before. */
    private void shoot(One o, mindustry.world.blocks.defense.turrets.ItemTurret.ItemTurretBuild k, int t){
        var turret = (mindustry.world.blocks.defense.turrets.ItemTurret)k.block;
        if(!turret.ammoTypes.containsKey(o.item)) return;
        double worth = turret.ammoTypes.get(o.item).ammoMultiplier;
        arrived(o, (int)Math.round((k.totalAmmo - o.before + (k.totalShots - o.shots) * turret.ammoPerShot) / worth), t);
        o.before = k.totalAmmo;
        o.shots = k.totalShots;
        for(var e : k.ammo) if(((mindustry.world.blocks.defense.turrets.ItemTurret.ItemEntry)e).item != o.item) o.dirt++;
    }

    /** Counts what a factory has used by the times that it has started again, and takes its products away. */
    private void craft(One o, mindustry.world.blocks.production.GenericCrafter.GenericCrafterBuild k, int t){
        var factory = (mindustry.world.blocks.production.GenericCrafter)k.block;
        int used = 0;
        for(var c : factory.consumers) if(c instanceof mindustry.world.consumers.ConsumeItems i) for(ItemStack s : i.items) if(s.item == o.item) used = s.amount;
        if(k.progress < o.progress) arrived(o, used, t);
        o.progress = k.progress;
        for(ItemStack s : factory.outputItems) k.items.set(s.item, 0);
        for(Item i : Vars.content.items()) if(i != o.item && k.items.get(i) > 0) o.dirt++;
    }

    private boolean reported;

    /** The surroundings of a tile in letters: arrows are belts, lower case letters are the items on them. */
    static String map(int cx, int cy, int r){
        StringBuilder sb = new StringBuilder();
        for(int y = cy + r; y >= cy - r; y--){
            sb.append(String.format("%4d ", y));
            for(int x = cx - r; x <= cx + r; x++){
                Building b = Vars.world.build(x, y);
                String s;
                if(b == null) s = Vars.world.tile(x, y) == null || Vars.world.tile(x, y).solid() ? "# " : ". ";
                else if(b instanceof mindustry.world.blocks.distribution.Conveyor.ConveyorBuild c) s = "" + ">^<v".charAt(b.rotation) + (c.len > 0 ? c.ids[c.len - 1].name.charAt(0) : ' ');
                else{
                    String n = b.block.name;
                    String[] w = n.split("-");
                    s = (Character.toUpperCase(w[0].charAt(0)) + "" + (w.length > 1 ? w[1].charAt(0) : n.charAt(1)));
                }
                sb.append(s).append(' ');
            }
            sb.append('\n');
        }
        sb.append("     from x=").append(cx - r);
        return sb.toString();
    }

    /** Finds the first foreign item on a belt that is dedicated to a demand and tells what stands around it. */
    void inspect(int t){
        if(reported || agent.plan() == null) return;
        Blueprint bp = agent.plan().bp;
        for(int l = 0; l < bp.lineCount; l++){
            qm.layout.Line line = bp.layout.lines.get(l);
            if(line.only == -1) continue;
            Item want = Vars.content.item(line.only);
            for(int k = agent.state().lineBuilt[l]; k < line.length(); k++){
                int x = line.tiles[k] % bp.g.w + bp.g.offX, y = line.tiles[k] / bp.g.w + bp.g.offY;
                Building b = Vars.world.build(x, y);
                if(!(b instanceof mindustry.world.blocks.distribution.Conveyor.ConveyorBuild c)) continue;
                for(int i = 0; i < c.len; i++){
                    if(c.ids[i] == want) continue;
                    reported = true;
                    StringBuilder sb = new StringBuilder(String.format("%.1fs foreign %s at %d,%d (tile %d of %d, %s): ", t / 60.0, c.ids[i].name, x, y, k, line.length(), line.join == qm.layout.Line.DEMAND ? "main" : "connector"));
                    for(int s = 0; s < 4; s++){
                        Building n = c.nearby(s);
                        sb.append(" ").append(s).append('=').append(n == null ? "-" : n.block.name + "@" + n.tile.x + "," + n.tile.y + "r" + n.rotation + (n.config() == null ? "" : "[" + n.config() + "]"));
                    }
                    sb.append(" own r").append(c.rotation);
                    System.out.println(sb);
                    System.out.println(map(x, y, 9));
                    for(SupplyPlanner.Link link : bp.links) System.out.println(describe(bp, link));
                    return;
                }
            }
        }
    }

    /** What the planner credits for the items that have arrived. */
    double credit(double[] price){
        return list.stream().mapToDouble(o -> Economy.DELIVERED * price[o.item.id] * Math.min(o.got, o.asked)).sum();
    }

    /** Items that each consumer has got so far. */
    double[] got(){
        return list.stream().mapToDouble(o -> o.got).toArray();
    }

    boolean isEmpty(){
        return list.isEmpty();
    }

    /** Prints the surroundings of all demands. */
    void maps(){
        for(One o : list) System.out.println(o.item.name + " at " + o.tile.x + "," + o.tile.y + "\n" + map(o.tile.x, o.tile.y, 10));
        if(agent.plan() == null) return;
        Blueprint bp = agent.plan().bp;
        for(SupplyPlanner.Outlet o : bp.outlets){
            StringBuilder sb = new StringBuilder("outlet for demand " + bp.demands.get(o.demand).id + " net " + o.net + " built from " + agent.state().lineBuilt[o.line] + ":");
            for(int q : bp.layout.lines.get(o.line).tiles) sb.append(' ').append(q % bp.g.w + bp.g.offX).append(',').append(q / bp.g.w + bp.g.offY);
            System.out.println(sb);
        }
        for(int i = 0; i < bp.links.size(); i++) System.out.println(describe(bp, bp.links.get(i)) + (agent.state().linkDone[i] ? " DONE" : ""));
    }

    private static String describe(Blueprint bp, SupplyPlanner.Link link){
        StringBuilder ls = new StringBuilder("link net " + link.net + " line " + link.line + " pos " + link.pos + " trunk " + link.trunk + "/" + link.trunkPos + (link.core ? " core" : ""));
        for(Placement p : link.parts) ls.append(' ').append(p.block.name).append('@').append(p.x + bp.g.offX).append(',').append(p.y + bp.g.offY);
        ls.append(" route");
        for(int q : bp.layout.lines.get(link.line).tiles) ls.append(' ').append(q % bp.g.w + bp.g.offX).append(',').append(q / bp.g.w + bp.g.offY);
        return ls.toString();
    }

    String report(){
        StringBuilder sb = new StringBuilder("demands:");
        for(One o : list){
            sb.append(String.format(" %s %.0f%% (first %s)", o.item.name, 100 * o.got / Math.max(1, o.asked), o.first == -1 ? "never" : o.first / 60 + "s"));
            sb.append(" [").append(o.customer.status(agent)).append(", carried ").append(o.customer.carried).append("]");
            if(o.dirt > 0) sb.append(" CONTAMINATED ").append(o.dirt);
        }
        return sb.toString();
    }
}
