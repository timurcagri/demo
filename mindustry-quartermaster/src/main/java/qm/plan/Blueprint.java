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
    /** Tiles that carry more than an entry level belt can take once everything is built: 1, or 2 if it takes water to get that far. */
    public final byte[][] wide;
    /** Belt tiles where a junction does the same, because items only pass straight on there; and those where nothing else may stand. */
    public final boolean[] straight, shielded;
    /** Tiles with a router for water. */
    public final boolean[] branches;
    /** Belt used at first and belt used for wide tiles; the latter may be null. */
    public final Catalog.Belt basic, fast;

    /** One entry per drill site of the plan. */
    public final List<Drill> drills = new ArrayList<>();
    public final List<Slot> lineSlots = new ArrayList<>();
    /** Taps divide belts into sections: before a tap, a factory can supply it; behind it, a factory only gets what is left. */
    public int[] sectionTree = {};
    /** Number of taps before each section on its line. */
    public int[] sectionRank = {};
    public final List<Slot> coreSlots = new ArrayList<>();
    public final List<Catalog.Core> coreUpgrades = new ArrayList<>();
    /** The player's demands, the belts that lead to them, and the ways to feed these. */
    public final List<Demand> demands = new ArrayList<>();
    public final List<SupplyPlanner.Outlet> outlets = new ArrayList<>();
    public final List<SupplyPlanner.Link> links = new ArrayList<>();
    public int nets;
    /** Water for the drills. Extensions of the same net of pipes are neighbours in the list and have to be built in its order. */
    public final List<Water> waters = new ArrayList<>();
    public int waterNets;
    /** Why no belt can lead to a demand, or null; per demand. */
    public String[] problems = {};
    /** Buildings of the agent that have to go right away, because they are on a demand tile or would put other items into a consumer. */
    public List<Placement> clears = List.of();
    public String variant = "";

    /** A drill site and the drills that can stand on it over time. */
    public static final class Drill{
        public int x, y, size, item;
        /** Line and tile index that the drill feeds; line -1 if it touches the core. */
        public int line, pos;
        /** All belt tiles on which it puts items, as pairs of line and index. */
        public int[] entries = {};
        public Catalog.Drill[] levels;
        public double[] rates;
        /** Drills of an earlier plan that have to go when this one is built. */
        public int[] replaces = {};
        /** Left over from an earlier plan: keeps working until it is replaced. */
        public boolean ghost;
        /** Power supply per level, null for drills that work without; the array is null if all of them do. */
        public List<Placement>[] power;

        public Placement placement(int level){
            return new Placement(levels[level], x, y, 0);
        }
    }

    /** An extension of a net of pipes. */
    public static final class Water{
        public int net;
        /** What belongs to it, in the order of construction: against the flow, so that nothing leaks, and the pumps at last. */
        public final List<Placement> parts = new ArrayList<>();
        /** Drills that get water from then on, and those that are connected as well although there is not enough for them yet. */
        public int[] drills = {}, thirsty = {};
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
        wide = new byte[lineCount][];
        straight = new boolean[g.w * g.h];
        shielded = new boolean[g.w * g.h];
        branches = new boolean[g.w * g.h];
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
            wide[i] = new byte[line.length()];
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

    /** Tells what stands with its lower left corner on a tile. */
    public interface Ground{
        /** The building, or null when there is none or when it does not belong to the agent. */
        Placement at(int x, int y);

        /** Whether the core covers the tile. */
        boolean core(int x, int y);
    }

    /** Whether a building, or something at least as good, stands where the placement wants it. */
    public boolean stands(Placement want, Ground ground){
        Placement is = ground.at(want.x, want.y);
        //a core that has grown takes the place of the belts that led to it
        if(is == null) return want.block.size == 1 && ground.core(want.x, want.y);
        if(want.block instanceof Catalog.Belt b){
            //gates and routers take the place of belts
            if(is.block == cat.underflow || is.block == cat.router) return !intrudes(want.x, want.y, want.rotation);
            if(is.block == cat.junction) return g.in(want.x, want.y) && straight[g.idx(want.x, want.y)];
            return is.block instanceof Catalog.Belt c && c.nominal >= b.nominal - 1e-6 && is.rotation == want.rotation;
        }
        if(want.block instanceof Catalog.Drill d) return is.block instanceof Catalog.Drill e && e.size == d.size && (e == d || e.tier >= d.tier);
        //where pipes branch off later, a router takes the place of the conduit; elsewhere it would only waste water
        if(want.block == cat.conduit) return is.block == cat.liquidRouter && branches[g.idx(want.x, want.y)] || is.block == want.block && is.rotation == want.rotation;
        if(want.alone != null && is.block instanceof Catalog.Belt c) return c.nominal >= want.alone.nominal - 1e-6 && is.rotation == want.rotation;
        if(is.block != want.block) return false;
        if(want.configKind == Placement.NO_CONFIG){
            //the end of a bridge must not lead anywhere else
            if(want.block != cat.bridge && want.block != cat.liquidBridge || is.configKind != Placement.LINK) return true;
            Placement next = ground.at(is.x + is.configA, is.y + is.configB);
            return next == null || next.block != is.block;
        }
        return is.configKind == want.configKind && is.configA == want.configA && is.configB == want.configB;
    }

    boolean stand(List<Placement> parts, Ground ground){
        for(Placement p : parts) if(!stands(p, ground)) return false;
        return true;
    }

    /** Whether none of the drills stands any more. */
    public static boolean gone(List<Placement> removes, Ground ground){
        for(Placement p : removes){
            Placement q = ground.at(p.x, p.y);
            if(q != null && q.block instanceof Catalog.Drill) return false;
        }
        return true;
    }

    /** Drills that a step has to take down although nothing is built in their place. */
    public List<Placement> removals(Economy.Step s){
        return s.type == Economy.DEMAND ? links.get(s.object).removes : List.of();
    }

    /** Notes what a step changes, on a grid that may have a different origin. */
    public void carryOut(Economy.Step s, int[] treeBelts, Standing on, Grid to){
        int dx = g.offX - to.offX, dy = g.offY - to.offY;
        Ground ground = new Ground(){
            @Override
            public Placement at(int x, int y){
                Placement p = on.at(x + dx, y + dy);
                return p == null ? null : p.shift(-dx, -dy);
            }

            @Override
            public boolean core(int x, int y){
                return on.core(x + dx, y + dy);
            }
        };
        for(Placement p : removals(s)){
            Placement q = on.at(p.x + dx, p.y + dy);
            if(q != null && q.block instanceof Catalog.Drill) on.remove(q);
        }
        for(Placement p : parts(s, treeBelts)) if(!stands(p, ground)) on.replace(p.shift(dx, dy));
    }

    /** Reads the state of the blueprint from the ground; everything else is taken from {@code like}. */
    public Economy.Start survey(Ground ground, Economy.Start like){
        Economy.Start s = Economy.Start.fresh(this, like.stock, like.core);
        s.capacity = like.capacity;
        s.byHand = like.byHand;
        s.otherIncome = like.otherIncome;
        s.reserve = like.reserve;
        if(like.demandRate != null && like.demandRate.length == demands.size()){
            s.demandRate = like.demandRate;
            s.demandCarry = like.demandCarry;
            s.carrying = like.carrying.clone();
        }
        boolean[][] slow = new boolean[3][treeCount], any = new boolean[3][treeCount];
        for(int l = 0; l < lineCount; l++){
            int k = layout.lines.get(l).length();
            //a line works from the last gap on, provided that the line it ends in works
            if(parent[l] == -1 || s.lineBuilt[parent[l]] <= parentPos[l]){
                while(k > 0 && stands(belt(l, k - 1, 0), ground)){
                    k--;
                    if(wide[l][k] > 0){
                        any[wide[l][k]][treeOf[l]] = true;
                        if(!stands(belt(l, k, 2), ground)) slow[wide[l][k]][treeOf[l]] = true;
                        else if(!layout.isCrossing(layout.lines.get(l).tiles[k])) s.fastBelts[wide[l][k]][treeOf[l]]++;
                    }
                }
            }
            s.lineBuilt[l] = k;
        }
        for(int k = 0; k < treeCount; k++) s.treeBelts[k] = slow[1][k] ? 0 : any[2][k] && !slow[2][k] ? 2 : any[1][k] ? 1 : 0;
        for(int i = 0; i < drills.size(); i++){
            Drill d = drills.get(i);
            if(d.line != -1 && s.lineBuilt[d.line] > d.pos) continue;
            for(int v = d.levels.length - 1; v >= 0 && s.drillLevel[i] == -1; v--){
                if(stands(d.placement(v), ground) && (d.power == null || d.power[v] == null || stand(d.power[v], ground))) s.drillLevel[i] = v;
            }
        }
        for(int i = 0; i < lineSlots.size(); i++){
            Slot slot = lineSlots.get(i);
            for(int r = 0; r < slot.parts.length && s.lineSlot[i] == -1; r++) if(slot.parts[r] != null && stand(slot.parts[r], ground)) s.lineSlot[i] = r;
        }
        double[] load = new double[coreSlots.size()];
        for(int i = 0; i < coreSlots.size(); i++){
            Slot slot = coreSlots.get(i);
            if(!stand(slot.shared, ground)) continue;
            for(int r = 0; r < slot.parts.length && s.coreSlot[i] == -1; r++) if(slot.parts[r] != null && stand(slot.parts[r], ground)) s.coreSlot[i] = r;
            double p = s.coreSlot[i] == -1 ? 0 : cat.crafters.get(s.coreSlot[i]).power;
            if(p == 0) continue;
            List<Placement> panels = slot.panels[s.coreSlot[i]];
            if(panels != null && stand(panels, ground)){
                s.coreSlotPanels[i] = true;
            }else if(slot.generator != null && stands(slot.generator, ground) && load[slot.pair] + p <= ((Catalog.Generator)slot.generator.block).power + 1e-6){
                load[slot.pair] += p;
            }else{
                //without enough power it does not count as finished
                s.coreSlot[i] = -1;
            }
        }
        for(int i = 0; i < links.size(); i++){
            SupplyPlanner.Link k = links.get(i);
            s.linkDone[i] = s.lineBuilt[k.line] <= k.pos && (k.trunk == -1 || s.lineBuilt[k.trunk] <= k.trunkPos) && stand(k.parts, ground) && gone(k.removes, ground);
        }
        for(int i = waters.size() - 1; i >= 0; i--){
            //from the last one to the first, so that the first gap of each net decides
            Water w = waters.get(i);
            List<Placement> missing = new ArrayList<>();
            for(Placement p : w.parts) if(!stands(p, ground)) missing.add(p);
            if(missing.isEmpty()){
                s.waterDone[w.net]++;
            }else{
                s.waterDone[w.net] = 0;
                s.waterRest[w.net] = missing;
            }
        }
        return s;
    }

    /** Tells the next round of planning what there is of this blueprint, and what was still planned. */
    public void describe(Economy.Start state, Problem to){
        Grid o = to.grid;
        int dx = g.offX - o.offX, dy = g.offY - o.offY;
        to.lines = lines(state, o, true);
        to.plannedLines = lines(state, o, false);
        for(int i = 0; i < drills.size(); i++){
            Drill d = drills.get(i);
            Placement p = d.placement(0).shift(dx, dy);
            if(state.drillLevel[i] == -1) to.plannedDrills.add(p);
            if(d.line == -1 || !o.in(p.x, p.y)) continue;
            int t = layout.lines.get(d.line).tiles[d.pos], x = t % g.w + dx, y = t / g.w + dy;
            if(o.in(x, y)) to.feeds.put(o.idx(p.x, p.y), o.idx(x, y));
        }
    }

    /**
     * Lines of this blueprint for a grid that may have a different origin or a larger core.
     *
     * @param built the parts that have been built if true, otherwise the parts that have not
     */
    public List<Line> lines(Economy.Start state, Grid to, boolean built){
        int dx = g.offX - to.offX, dy = g.offY - to.offY;
        List<Line> out = new ArrayList<>();
        for(int l = 0; l < lineCount; l++){
            Line line = layout.lines.get(l);
            //a crossing with nothing before it is only there for the other belt
            int begin = state.lineBuilt[l];
            while(line.demand == -1 && begin < line.length() && layout.isCrossing(line.tiles[begin])) begin++;
            int from = built ? begin : 0, end = built ? line.length() : begin, n = 0;
            if(line.demand != -1){
                //belts to demands are kept or given up as a whole
                if(!built || !started(l, state)) continue;
                from = 0;
            }
            int[] tiles = new int[line.length()];
            boolean absorbed = false, lost = false;
            for(int k = from; k < end; k++){
                int x = line.tiles[k] % g.w + dx, y = line.tiles[k] / g.w + dy;
                if(to.isCore(x, y)){
                    if(line.demand != -1){
                        from = k + 1;
                        n = 0;
                        continue;
                    }
                    absorbed = true;
                    break;
                }
                if(built ? !to.in(x, y) || !to.free[to.idx(x, y)] : !to.usable(x, y)){
                    lost = true;
                    break;
                }
                tiles[n++] = to.idx(x, y);
            }
            if(n == 0 || lost) continue;
            int join = end < line.length() ? line.tiles[end] : line.join;
            if(absorbed) join = Line.CORE;
            else if(join >= 0){
                int x = join % g.w + dx, y = join / g.w + dy;
                join = to.isCore(x, y) ? Line.CORE : to.idx(x, y);
            }
            Line c = new Line(Arrays.copyOf(tiles, n), Arrays.copyOfRange(line.dirs, from, from + n), Arrays.copyOfRange(line.roles, from, from + n), join);
            c.only = line.only;
            c.demand = line.demand;
            out.add(c);
        }
        return out;
    }

    /** Whether a belt to a demand, or one that ends in it, has been begun. */
    private boolean started(int l, Economy.Start state){
        if(state.lineBuilt[l] < layout.lines.get(l).length()) return true;
        for(int i = 0; i < lineCount; i++) if(parent[i] == l && started(i, state)) return true;
        return false;
    }

    /** Tiles between a position on a line and the sink, both included. */
    public int distance(int line, int pos){
        return below[line] + layout.lines.get(line).length() - pos;
    }

    /** Directions of the planned belts on each tile, one bit each. The beginning of a bridge does not count, because a belt does not get over what is behind it. */
    private volatile byte[] directions;
    /** Tiles through which items get onto dedicated belts, tiles where such a belt would push items to, ends of bridges, planned gates. */
    private boolean[] dedicated, front, landing, gates;
    /** Tiles where a bridge or a junction is planned, or where a junction may stay. */
    private boolean[] bridges, junctions;

    private void index(){
        if(directions != null) return;
        byte[] all = new byte[g.w * g.h];
        dedicated = new boolean[all.length];
        front = new boolean[all.length];
        landing = new boolean[all.length];
        gates = new boolean[all.length];
        bridges = new boolean[all.length];
        junctions = new boolean[all.length];
        for(Slot s : lineSlots) for(List<Placement> parts : s.parts) if(parts != null) gates(parts);
        for(SupplyPlanner.Link k : links) gates(k.parts);
        for(Line line : layout.lines){
            for(int k = 0; k < line.length(); k++){
                int t = line.tiles[k];
                if(line.roles[k] != Line.BRIDGE_IN) all[t] |= (byte)(1 << line.dirs[k]);
                landing[t] |= line.roles[k] == Line.BRIDGE_OUT;
                bridges[t] |= line.roles[k] != Line.BELT;
                junctions[t] |= layout.isCrossing(t) || straight[t];
                //junctions pass everything on, possibly to a dedicated belt behind them
                dedicated[t] |= line.only != -1 || junctions[t];
            }
            int t = line.tiles[line.length() - 1], d = line.dirs[line.length() - 1], x = t % g.w + Dir.DX[d], y = t / g.w + Dir.DY[d];
            if(line.join == Line.DEMAND && g.in(x, y)) front[g.idx(x, y)] = true;
        }
        for(SupplyPlanner.Link k : links) for(Placement p : k.parts) if(p.block == cat.sorter || p.block == cat.router) dedicated[g.idx(p.x, p.y)] = true;
        directions = all;
    }

    private void gates(List<Placement> parts){
        for(Placement p : parts) if(p.block == cat.underflow || p.block == cat.router) gates[g.idx(p.x, p.y)] = true;
    }

    /**
     * Whether a gate or router on a belt tile is left over from an earlier plan and hands items to something beside the belt that must
     * not get them. The rotation is that of the belt.
     */
    private boolean intrudes(int x, int y, int rotation){
        index();
        //outside of the zone it stays in any case, and nothing has been planned beside it
        if(!g.in(x, y) || gates[g.idx(x, y)] || !g.zone[g.idx(x, y)]) return false;
        if(layout.isPure(x, y)) return true;
        for(int s = 1; s < 4; s += 2){
            int nx = x + Dir.DX[rotation + s & 3], ny = y + Dir.DY[rotation + s & 3];
            if(g.in(nx, ny) && (dedicated[g.idx(nx, ny)] || front[g.idx(nx, ny)] || g.accepts[g.idx(nx, ny)])) return true;
        }
        return false;
    }

    /**
     * Whether a conveyor that stands on a tile is left over from an earlier plan and does harm now: because it leads into a building
     * of the player or into a belt that is dedicated to one item, or because it takes items away from the end of such a belt or
     * from the end of a bridge.
     *
     * @param foreign whether it leads into a building of the player that takes items
     */
    public boolean harmful(int x, int y, int rotation, boolean foreign, Ground ground){
        index();
        int nx = x + Dir.DX[rotation], ny = y + Dir.DY[rotation];
        if(g.in(x, y) && (directions[g.idx(x, y)] >> rotation & 1) != 0){
            //it is part of the plan, but what is going to keep it apart from a belt that it crosses may not be there yet
            Placement next = g.in(nx, ny) && layout.isPure(nx, ny) && layout.isCrossing(g.idx(nx, ny)) ? ground.at(nx, ny) : null;
            return next != null && next.block instanceof Catalog.Belt && next.rotation != rotation;
        }
        if(foreign || g.in(x, y) && front[g.idx(x, y)]) return true;
        if(g.in(nx, ny) && dedicated[g.idx(nx, ny)]) return true;
        for(int s = 0; s < 4; s++){
            nx = x + Dir.DX[s];
            ny = y + Dir.DY[s];
            if(s != rotation && g.in(nx, ny) && landing[g.idx(nx, ny)]) return true;
        }
        return false;
    }

    /**
     * Whether a junction or bridge that stands on a tile is left over from an earlier plan and touches a belt that is dedicated to one
     * item, or a building of the player: it passes on whatever a drill or belt beside it hands over. The same goes for a bridge that ends
     * at one of this plan, which could not give anything to that side any more.
     */
    public boolean leaks(int x, int y, Ground ground){
        index();
        Placement q = ground.at(x, y);
        if(q == null || (q.block == cat.bridge ? bridges : junctions)[g.idx(x, y)]) return false;
        if(q.configKind == Placement.LINK && g.in(x + q.configA, y + q.configB) && bridges[g.idx(x + q.configA, y + q.configB)]) return true;
        for(int s = 0; s < 4; s++){
            int nx = x + Dir.DX[s], ny = y + Dir.DY[s];
            if(g.in(nx, ny) && (dedicated[g.idx(nx, ny)] || front[g.idx(nx, ny)] || g.accepts[g.idx(nx, ny)])) return true;
        }
        return false;
    }

    /**
     * Whether a belt that stands where one for a single item is planned gets something else from a drill that has yet to go, or that
     * stays because there is no source for the item. Until then it is better to have a gap there.
     */
    public boolean fouled(int x, int y, Ground ground){
        if(!layout.isPure(x, y)) return false;
        for(SupplyPlanner.Link k : links) if(fouled(x, y, k.removes, ground)) return true;
        for(SupplyPlanner.Outlet o : outlets) if(fouled(x, y, o.removes, ground)) return true;
        return false;
    }

    private static boolean fouled(int x, int y, List<Placement> drills, Ground ground){
        for(Placement p : drills){
            boolean column = x >= p.x && x < p.x + p.block.size, row = y >= p.y && y < p.y + p.block.size;
            if(!(column && (y == p.y - 1 || y == p.y + p.block.size) || row && (x == p.x - 1 || x == p.x + p.block.size))) continue;
            Placement q = ground.at(p.x, p.y);
            if(q != null && q.block instanceof Catalog.Drill) return true;
        }
        return false;
    }

    /** Everything that a step needs, in the order in which it should be built. Parts that already stand are included. */
    public List<Placement> parts(Economy.Step s, int[] treeBelts){
        List<Placement> out = new ArrayList<>();
        switch(s.type){
            case Economy.NEW, Economy.UPGRADE -> {
                Drill d = drills.get(s.object);
                out.add(d.placement(s.variant));
                if(d.power != null && d.power[s.variant] != null) out.addAll(d.power[s.variant]);
                path(d.line, d.pos, treeBelts, out);
            }
            case Economy.FAST_BELT -> {
                for(int l = 0; l < lineCount; l++){
                    if(treeOf[l] != s.object) continue;
                    for(int k = wide[l].length - 1; k >= 0; k--) if(wide[l][k] > 0 && wide[l][k] <= s.variant) out.add(belt(l, k, s.variant));
                }
            }
            case Economy.LINE_FACTORY -> {
                Slot slot = lineSlots.get(s.object);
                path(slot.line, slot.pos, treeBelts, out);
                //gates interrupt the belt while they are being built, so they come last
                for(int k = slot.parts[s.variant].size() - 1; k >= 0; k--) out.add(slot.parts[s.variant].get(k));
            }
            case Economy.CORE_FACTORY -> {
                Slot slot = coreSlots.get(s.object);
                out.addAll(slot.parts[s.variant]);
                if(s.panels) out.addAll(slot.panels[s.variant]);
                else if(cat.crafters.get(s.variant).power > 0 && slot.generator != null) out.add(slot.generator);
                out.addAll(slot.shared);
            }
            case Economy.DEMAND -> {
                SupplyPlanner.Link k = links.get(s.object);
                if(k.trunk != -1) path(k.trunk, k.trunkPos, treeBelts, out);
                path(k.line, k.pos, treeBelts, out);
                out.addAll(k.parts);
            }
            case Economy.WATER -> out.addAll(waters.get(s.object).parts);
            default -> {}
        }
        return out;
    }

    /** Belts from a tile to the sink. */
    private void path(int l, int p, int[] treeBelts, List<Placement> out){
        while(l != -1){
            for(int k = p; k < layout.lines.get(l).length(); k++) out.add(belt(l, k, treeBelts[treeOf[l]]));
            p = parentPos[l];
            l = parent[l];
        }
    }

    /**
     * The block that belongs on a belt tile.
     *
     * @param level which of the {@link #wide} tiles have the faster belt: 0 none, 1 those that need it without water, 2 all
     */
    public Placement belt(int line, int pos, int level){
        Line l = layout.lines.get(line);
        int t = l.tiles[pos], x = t % g.w, y = t / g.w;
        byte role = l.roles[pos];
        if(role == Line.BRIDGE_IN){
            int n = l.tiles[pos + 1];
            return Placement.link(cat.bridge, x, y, 0, n % g.w - x, n / g.w - y);
        }
        if(role == Line.BRIDGE_OUT) return new Placement(cat.bridge, x, y, 0);
        Catalog.Belt b = wide[line][pos] > 0 && wide[line][pos] <= level ? fast : basic;
        return layout.isCrossing(t) ? Placement.crossing(cat.junction, x, y, l.dirs[pos], b) : new Placement(b, x, y, l.dirs[pos]);
    }
}
