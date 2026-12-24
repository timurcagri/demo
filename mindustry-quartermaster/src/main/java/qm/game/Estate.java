package qm.game;

import arc.struct.*;
import mindustry.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.ConstructBlock.*;
import mindustry.world.blocks.storage.CoreBlock.*;

import java.io.*;
import java.util.*;

/**
 * Buildings that belong to an agent, by position and block. What somebody else has replaced since does not belong to it any more,
 * so the agent never touches anything that the player has built.
 */
final class Estate{
    private final Team team;
    private final IntIntMap blocks = new IntIntMap();

    Estate(Team team){
        this.team = team;
    }

    private static int kind(Building b){
        return b instanceof ConstructBuild c ? c.current.id : b.block.id;
    }

    void claim(Tile t){
        Building b = t.build;
        if(b != null && !(b instanceof CoreBuild)) blocks.put(b.pos(), kind(b));
    }

    /** Returns whether the building at the position belonged to the agent. */
    boolean release(int pos){
        return blocks.remove(pos, -1) != -1;
    }

    boolean owns(Building b){
        return b != null && b.team == team && blocks.get(b.pos(), -1) == kind(b);
    }

    List<Building> buildings(){
        List<Building> out = new ArrayList<>();
        for(IntIntMap.Entry e : blocks){
            Building b = Vars.world.build(e.key);
            if(b != null && b.pos() == e.key && owns(b)) out.add(b);
        }
        return out;
    }

    /** Blocks are written by name, because their ids depend on the mods that are installed. */
    void write(DataOutput out) throws IOException{
        Map<Block, IntSeq> all = new LinkedHashMap<>();
        for(Building b : buildings()) all.computeIfAbsent(Vars.content.block(kind(b)), k -> new IntSeq()).add(b.pos());
        out.writeShort(all.size());
        for(var e : all.entrySet()){
            out.writeUTF(e.getKey().name);
            out.writeInt(e.getValue().size);
            for(int i = 0; i < e.getValue().size; i++) out.writeInt(e.getValue().get(i));
        }
    }

    void read(DataInput in) throws IOException{
        blocks.clear();
        for(int k = in.readShort(); k > 0; k--){
            Block block = Vars.content.block(in.readUTF());
            for(int i = in.readInt(); i > 0; i--){
                int pos = in.readInt();
                if(block != null) blocks.put(pos, block.id);
            }
        }
    }
}
