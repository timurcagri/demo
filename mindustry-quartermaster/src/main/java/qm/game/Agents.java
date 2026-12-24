package qm.game;

import arc.struct.*;
import mindustry.*;
import mindustry.game.*;
import mindustry.io.*;

import java.io.*;
import java.util.function.*;

/**
 * The agents of the running game, at most one per team. They exist where the game is decided: in a single player game, on the
 * host, or on a server. Saved games contain what they have to remember; a game without this mod skips it.
 */
public final class Agents implements SaveFileReader.CustomChunk{
    private static final String NAME = "quartermaster";
    private static final int VERSION = 1;

    private final Function<Team, Agent> factory;
    private final Seq<Agent> list = new Seq<>();

    public Agents(Function<Team, Agent> factory){
        this.factory = factory;
        SaveVersion.addCustomChunk(NAME, this);
    }

    /** Agent of the team, or null if the team has never made use of one. */
    public Agent find(Team team){
        return list.find(a -> a.team == team);
    }

    public Agent get(Team team){
        Agent a = find(team);
        if(a == null) list.add(a = factory.apply(team));
        return a;
    }

    public Seq<Agent> all(){
        return list;
    }

    /** One tick. */
    public void update(){
        for(Agent a : list) a.update();
    }

    /** The game is over, or another one is going to be loaded. */
    public void clear(){
        for(Agent a : list) a.dispose();
        list.clear();
    }

    @Override
    public boolean shouldWrite(){
        return !list.isEmpty() && !Vars.state.isEditor();
    }

    @Override
    public boolean writeNet(){
        return false;
    }

    @Override
    public void write(DataOutput out) throws IOException{
        out.writeByte(VERSION);
        out.writeByte(list.size);
        for(Agent a : list){
            out.writeByte(a.team.id);
            a.write(out);
        }
    }

    @Override
    public void read(DataInput in) throws IOException{
        clear();
        if(in.readByte() != VERSION) throw new IOException("Saved by a newer version of Quartermaster");
        for(int n = in.readByte(); n > 0; n--) get(Team.get(in.readUnsignedByte())).read(in);
    }
}
