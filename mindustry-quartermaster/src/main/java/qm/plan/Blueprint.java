package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;

/**
 * A complete ground plan with everything that could be built, independent of when or whether it is built. Belts are organized in
 * trees: all lines that end in the same belt at the core.
 */
public final class Blueprint{
    public final Grid g;
    public final Catalog cat;
    public final Layout layout;

    //lines
    public final int lineCount;
    /** Line that a line ends in and the index of the receiving tile, or -1. */
    public final int[] parent, parentPos;
    public final int[] treeOf;
    /** Number of tiles from a line's end to the sink. */
    public final int[] below;
    /** Root line per tree. */
    public final int[] rootLine;
    public final int treeCount;
    /** Tiles that carry more than an entry level belt can take once everything is built. */
    public final boolean[][] wide;
    /** Belt used at first and belt used for wide tiles; the latter may be null. */
    public final Catalog.Belt basic, fast;

    /** One entry per drill site of the plan. */
    public final List<Drill> drills = new ArrayList<>();
    public final List<Slot> lineSlots = new ArrayList<>();
    public final List<Slot> coreSlots = new ArrayList<>();
    public final List<Catalog.Core> coreUpgrades = new ArrayList<>();
    public final List<DemandLine> demands = new ArrayList<>();
    public String variant = "";

    /** A drill site and the drills that can stand on it over time. */
    public static final class Drill{
        public int x, y, size, item;
        /** Line and tile index that the drill feeds; line -1 if it touches the core. */
        public int line, pos;
        public Catalog.Drill[] levels;
        public double[] rates;
        /** Power supply per level; empty for unpowered drills. */
        public List<Placement>[] power;

        public Placement placement(int level){
            return new Placement(levels[level], x, y, 0);
        }
    }

    /** A way to serve a demand: a belt from an unloader at the core, or a line with its own drills. */
    public static final class DemandLine{
        /** Index into the player's demand list. */
        public int demand;
        public int item;
        /** Items per second that the consumer is expected to take. */
        public double rate;
        /** Value of one delivered item. */
        public double worth;
        public List<Placement> parts = new ArrayList<>();
        /** Seconds until the first item arrives. */
        public double latency;
        /** Line with dedicated drills, or -1 when the demand is served from the core. */
        public int line = -1;
        public double drillRate;
    }

    public Blueprint(Layout l, Catalog cat, Catalog.Belt basic, Catalog.Belt fast, double[] siteScale){
        layout = l;
        g = l.g;
        this.cat = cat;
        this.basic = basic;
        this.fast = fast;
        lineCount = l.lines.size();
        parent = new int[lineCount];
        parentPos = new int[lineCount];
        treeOf = new int[lineCount];
        below = new int[lineCount];
        wide = new boolean[lineCount][];
        List<Integer> roots = new ArrayList<>();
        for(int i = 0; i < lineCount; i++){
            Line line = l.lines.get(i);
            parent[i] = l.parentOf(i);
            parentPos[i] = l.parentPosOf(i);
            if(parent[i] == -1){
                treeOf[i] = roots.size();
                roots.add(i);
                below[i] = 0;
            }
            wide[i] = new boolean[line.length()];
        }
        //parents always precede the lines that join them
        for(int i = 0; i < lineCount; i++){
            if(parent[i] == -1) continue;
            treeOf[i] = treeOf[parent[i]];
            below[i] = below[parent[i]] + l.lines.get(parent[i]).length() - parentPos[i];
        }
        treeCount = roots.size();
        rootLine = roots.stream().mapToInt(i -> i).toArray();
    }

    /** Tiles between a position on a line and the sink, both included. */
    public int distance(int line, int pos){
        return below[line] + layout.lines.get(line).length() - pos;
    }

    /** Everything that a step needs, in the order in which it should be built. Parts that already stand are included. */
    public List<Placement> parts(Economy.Step s, boolean[] treeFast){
        List<Placement> out = new ArrayList<>();
        switch(s.type){
            case Economy.NEW, Economy.UPGRADE -> {
                Drill d = drills.get(s.object);
                out.add(d.placement(s.variant));
                if(d.power != null && d.power[s.variant] != null) out.addAll(d.power[s.variant]);
                path(d.line, d.pos, treeFast, out);
            }
            case Economy.FAST_BELT -> {
                for(int l = 0; l < lineCount; l++){
                    if(treeOf[l] != s.object) continue;
                    for(int k = wide[l].length - 1; k >= 0; k--) if(wide[l][k]) out.add(belt(l, k, true));
                }
            }
            case Economy.LINE_FACTORY -> {
                Slot slot = lineSlots.get(s.object);
                path(slot.line, slot.pos, treeFast, out);
                //gates interrupt the belt while they are being built, so they come last
                for(int k = slot.parts[s.variant].size() - 1; k >= 0; k--) out.add(slot.parts[s.variant].get(k));
            }
            case Economy.CORE_FACTORY -> {
                Slot slot = coreSlots.get(s.object);
                out.addAll(slot.parts[s.variant]);
                if(cat.crafters.get(s.variant).power > 0 && !s.panels && slot.generator != null) out.add(slot.generator);
                out.addAll(slot.shared);
            }
            case Economy.DEMAND -> {
                DemandLine d = demands.get(s.object);
                out.addAll(d.parts);
            }
            default -> {}
        }
        return out;
    }

    /** Belts from a tile to the sink. */
    private void path(int l, int p, boolean[] treeFast, List<Placement> out){
        while(l != -1){
            for(int k = p; k < layout.lines.get(l).length(); k++) out.add(belt(l, k, treeFast[treeOf[l]]));
            p = parentPos[l];
            l = parent[l];
        }
    }

    /** The block that belongs on a belt tile. */
    public Placement belt(int line, int pos, boolean upgraded){
        Line l = layout.lines.get(line);
        int t = l.tiles[pos], x = t % g.w, y = t / g.w;
        byte role = l.roles[pos];
        if(role == Line.BRIDGE_IN){
            int n = l.tiles[pos + 1];
            return Placement.link(cat.bridge, x, y, 0, n % g.w - x, n / g.w - y);
        }
        if(role == Line.BRIDGE_OUT) return new Placement(cat.bridge, x, y, 0);
        if(layout.isCrossing(t)) return new Placement(cat.junction, x, y, 0);
        return new Placement(upgraded && fast != null && wide[line][pos] ? fast : basic, x, y, l.dirs[pos]);
    }
}
