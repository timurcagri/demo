package qm.game;

import arc.struct.*;
import mindustry.*;
import mindustry.entities.units.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;

import java.io.*;
import java.util.*;

/** What a player gets to see of an agent. On the host it is taken from the agent, clients receive it from the server. */
public final class View{
    /** Blocks that are shown of what is going to be built. */
    private static final int AHEAD = 60;

    /** A demand on the map. */
    public static final class Mark{
        /** Lower left corner and size of the consumer. */
        public int x, y, size;
        public Item item;
        /** Share that is covered. */
        public float share;
        public String status;
    }

    public boolean running;
    public String status = Agent.NO_ZONE;
    public Zone zone = new Zone(0, 0);
    public final List<Mark> marks = new ArrayList<>();
    public final List<BuildPlan> upcoming = new ArrayList<>();
    /** Items per minute, only those that matter. */
    public final ObjectFloatMap<Item> income = new ObjectFloatMap<>();

    /** Picture of the present state; the zone is shared, not copied. */
    public static View of(Agent a){
        View v = new View();
        v.running = !a.paused;
        v.status = a.status();
        v.zone = a.zone;
        for(Customer c : a.customers){
            Mark m = new Mark();
            Building b = c.building(a);
            int o = b == null ? 0 : (b.block.size - 1) / 2;
            m.x = b == null ? c.x : b.tile.x - o;
            m.y = b == null ? c.y : b.tile.y - o;
            m.size = b == null ? 1 : b.block.size;
            m.item = c.item;
            m.share = (float)c.share();
            m.status = c.status(a);
            v.marks.add(m);
        }
        if(v.running) v.upcoming.addAll(a.upcoming(AHEAD));
        double[] income = a.income();
        if(income != null) for(Item i : Vars.content.items()) if(Math.abs(income[i.id]) * 60 >= 0.5) v.income.put(i, (float)(income[i.id] * 60));
        return v;
    }

    public byte[] encode(){
        try{
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeBoolean(running);
            out.writeUTF(status);
            zone.write(out);
            out.writeShort(marks.size());
            for(Mark m : marks){
                out.writeShort(m.x);
                out.writeShort(m.y);
                out.writeByte(m.size);
                out.writeShort(m.item.id);
                out.writeFloat(m.share);
                out.writeUTF(m.status);
            }
            out.writeShort(upcoming.size());
            for(BuildPlan p : upcoming){
                out.writeShort(p.block.id);
                out.writeShort(p.x);
                out.writeShort(p.y);
                out.writeByte(p.rotation);
            }
            out.writeShort(income.size);
            for(var e : income){
                out.writeShort(e.key.id);
                out.writeFloat(e.value);
            }
            return bytes.toByteArray();
        }catch(IOException e){
            throw new UncheckedIOException(e);
        }
    }

    public static View decode(byte[] data){
        try{
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            View v = new View();
            v.running = in.readBoolean();
            v.status = in.readUTF();
            v.zone = Zone.ofWorld();
            v.zone.read(in);
            for(int n = in.readShort(); n > 0; n--){
                Mark m = new Mark();
                m.x = in.readShort();
                m.y = in.readShort();
                m.size = in.readByte();
                m.item = Vars.content.item(in.readShort());
                m.share = in.readFloat();
                m.status = in.readUTF();
                if(m.item != null) v.marks.add(m);
            }
            for(int n = in.readShort(); n > 0; n--){
                Block block = Vars.content.block(in.readShort());
                BuildPlan p = new BuildPlan(in.readShort(), in.readShort(), in.readByte(), block);
                if(block != null) v.upcoming.add(p);
            }
            for(int n = in.readShort(); n > 0; n--){
                Item item = Vars.content.item(in.readShort());
                float amount = in.readFloat();
                if(item != null) v.income.put(item, amount);
            }
            return v;
        }catch(IOException e){
            throw new UncheckedIOException(e);
        }
    }
}
