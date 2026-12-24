package qm.game;

import arc.math.geom.*;
import arc.struct.*;
import mindustry.*;

import java.io.*;

/** Set of world tiles on which the player allows the agent to build. */
public final class Zone{
    private int w, h;
    private boolean[] tiles;
    private int count;

    public Zone(int w, int h){
        resize(w, h);
    }

    public void resize(int w, int h){
        this.w = w;
        this.h = h;
        tiles = new boolean[w * h];
        count = 0;
    }

    public boolean get(int x, int y){
        return x >= 0 && y >= 0 && x < w && y < h && tiles[x + y * w];
    }

    public void set(int x, int y, boolean value){
        if(x < 0 || y < 0 || x >= w || y >= h || tiles[x + y * w] == value) return;
        tiles[x + y * w] = value;
        count += value ? 1 : -1;
    }

    /** Marks or clears a rectangle given by two opposite corners. */
    public void rect(int x1, int y1, int x2, int y2, boolean value){
        for(int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++){
            for(int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) set(x, y, value);
        }
    }

    public void clear(){
        resize(w, h);
    }

    public int size(){
        return count;
    }

    public boolean isEmpty(){
        return count == 0;
    }

    public int width(){
        return w;
    }

    public int height(){
        return h;
    }

    /** Horizontal runs {x, y, length}; compact form for saving and for syncing to clients. */
    public IntSeq runs(){
        IntSeq out = new IntSeq();
        for(int y = 0; y < h; y++){
            int start = -1;
            for(int x = 0; x <= w; x++){
                boolean v = x < w && tiles[x + y * w];
                if(v && start == -1) start = x;
                if(!v && start != -1){
                    out.add(start, y, x - start);
                    start = -1;
                }
            }
        }
        return out;
    }

    public void load(IntSeq runs){
        clear();
        for(int i = 0; i + 2 < runs.size; i += 3){
            int y = runs.get(i + 1);
            for(int k = 0; k < runs.get(i + 2); k++) set(runs.get(i) + k, y, true);
        }
    }

    void write(DataOutput out) throws IOException{
        IntSeq runs = runs();
        out.writeInt(runs.size);
        for(int i = 0; i < runs.size; i++) out.writeShort(runs.get(i));
    }

    void read(DataInput in) throws IOException{
        IntSeq runs = new IntSeq();
        for(int n = in.readInt(); n > 0; n--) runs.add(in.readShort());
        load(runs);
    }

    public static Zone ofWorld(){
        return new Zone(Vars.world.width(), Vars.world.height());
    }

    /** Smallest rectangle containing the zone, or null when it is empty. */
    public Rect bounds(){
        if(count == 0) return null;
        int x1 = w, y1 = h, x2 = -1, y2 = -1;
        for(int y = 0; y < h; y++){
            for(int x = 0; x < w; x++){
                if(!tiles[x + y * w]) continue;
                x1 = Math.min(x1, x);
                x2 = Math.max(x2, x);
                y1 = Math.min(y1, y);
                y2 = Math.max(y2, y);
            }
        }
        return new Rect(x1, y1, x2 - x1 + 1, y2 - y1 + 1);
    }
}
