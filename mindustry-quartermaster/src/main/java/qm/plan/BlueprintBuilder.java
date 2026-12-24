package qm.plan;

import qm.layout.*;
import qm.model.*;

import java.util.*;

/** Completes a layout of belts and drills to a blueprint: upgrade levels, places for factories, larger cores. */
public final class BlueprintBuilder{
    private final Grid g;
    private final Catalog cat;
    private final Tech tech;
    private final double[] stock;
    /** Burning generator with the lowest cost, and panel that needs no fuel; either may be null. */
    public final Catalog.Generator burner, panel;

    /** Side of the core that is set aside for factories. */
    public static final class Side{
        /** Direction from the core to the side. */
        public final int dir;
        /** Position of the unloader along the side, counted from the lower or left end. */
        public final int at;
        /** How far factories may extend from the core. */
        public final int depth;

        public Side(int dir, int at, int depth){
            this.dir = dir;
            this.at = at;
            this.depth = depth;
        }
    }

    public BlueprintBuilder(Grid g, Catalog cat, Tech tech, double[] stock){
        this.g = g;
        this.cat = cat;
        this.tech = tech;
        this.stock = stock;
        burner = generator(cat, tech, stock, true);
        panel = panel(cat, tech, stock);
    }

    /** The panel to plan with, or null if there is none. */
    static Catalog.Generator panel(Catalog cat, Tech tech, double[] stock){
        return generator(cat, tech, stock, false);
    }

    private static Catalog.Generator generator(Catalog cat, Tech tech, double[] stock, boolean burns){
        for(Catalog.Generator o : cat.generators) if(o.size == 1 && o.burn > 0 == burns && tech.affordable(o, stock)) return o;
        return null;
    }

    /** Tile at distance {@code out} (1 = touching) from the core and position {@code along} on one of its sides. */
    static int[] sideTile(Grid g, int dir, int along, int out){
        int s = g.coreSize;
        return switch(dir){
            case 0 -> new int[]{g.coreX + s - 1 + out, g.coreY + along};
            case 1 -> new int[]{g.coreX + along, g.coreY + s - 1 + out};
            case 2 -> new int[]{g.coreX - out, g.coreY + along};
            default -> new int[]{g.coreX + along, g.coreY - out};
        };
    }

    /** Lower left corner of a square block that covers [along, along + size) x [out, out + size) next to a core side. */
    static int[] sideCorner(Grid g, int dir, int along, int out, int size){
        int[] a = sideTile(g, dir, along, out), b = sideTile(g, dir, along + size - 1, out + size - 1);
        return new int[]{Math.min(a[0], b[0]), Math.min(a[1], b[1])};
    }

    /** Whether the area for a pair of factories is available on the side. */
    public static boolean sideUsable(Grid g, Side s){
        for(int a = s.at - s.depth; a <= s.at + s.depth; a++){
            for(int o = 1; o <= s.depth; o++){
                int[] t = sideTile(g, s.dir, a, o);
                if(!g.usable(t[0], t[1])) return false;
            }
        }
        return true;
    }

    /** Whether nothing on the layout is in the way of a pair of factories. */
    public static boolean sideFree(Layout l, Side s){
        for(int a = s.at - s.depth; a <= s.at + s.depth; a++){
            for(int o = 1; o <= s.depth; o++){
                int[] t = sideTile(l.g, s.dir, a, o);
                if(!l.isBuildable(t[0], t[1])) return false;
                //the products of the factories would get on the belt of a demand
                for(int d = 0; d < 4; d++) if(l.isPure(t[0] + Dir.DX[d], t[1] + Dir.DY[d])) return false;
            }
        }
        return true;
    }

    /** Sides that already have factories, recognized by an unloader that touches the core. */
    public static List<Side> standingSides(Grid g, Catalog cat, Standing ground, int depth){
        List<Side> out = new ArrayList<>();
        if(cat.unloader == null) return out;
        for(int dir = 0; dir < 4; dir++){
            for(int a = 0; a < g.coreSize; a++){
                int[] t = sideTile(g, dir, a, 1);
                Placement p = ground.at(t[0], t[1]);
                if(p != null && p.block == cat.unloader && p.configKind == Placement.NO_CONFIG) out.add(new Side(dir, a, depth));
            }
        }
        return out;
    }

    /** Keeps the area of factory sides, and the tile beyond the generator, free of belts and drills. */
    public static void reserve(Layout l, List<Side> sides){
        for(Side s : sides){
            for(int a = s.at - s.depth; a <= s.at + s.depth; a++){
                for(int o = 1; o <= s.depth; o++){
                    int[] t = sideTile(l.g, s.dir, a, o);
                    l.reserve(t[0], t[1], 1);
                }
            }
        }
    }

    /** @param ground what stands already */
    public Blueprint build(Layout l, List<Side> sides, boolean fastBelts, Standing ground, SupplyPlanner supply, double[] price){
        this.ground = ground;
        panels = new PanelPlanner(l, panel, ground);
        gates.clear();
        Catalog.Belt basic = cat.belt(), fast = null;
        if(fastBelts){
            for(Catalog.Belt b : cat.belts) if(b.capacity > basic.capacity && tech.affordable(b, stock) && fast == null) fast = b;
        }
        Blueprint bp = new Blueprint(l, cat, basic, fast, null);
        bp.demands.addAll(supply.demands());
        bp.outlets.addAll(supply.outlets);
        bp.links.addAll(supply.links);
        bp.nets = supply.nets;
        bp.problems = supply.problems;
        for(SupplyPlanner.Link k : bp.links){
            for(Placement p : k.parts){
                if(p.block == cat.underflow) gates.add(g.idx(p.x, p.y));
                if(p.block == cat.junction) bp.straight[g.idx(p.x, p.y)] = bp.shielded[g.idx(p.x, p.y)] = true;
            }
        }
        addDrills(bp);
        addGhosts(bp);
        addLineSlots(bp);
        addCoreSlots(bp, sides);
        markStraight(bp);
        if(WaterPlanner.possible(cat, tech, stock)) new WaterPlanner(bp, ground, price).plan();
        markWide(bp);
        return bp;
    }

    /** Places for panels in the present ground plan. */
    private PanelPlanner panels;

    @SuppressWarnings("unchecked")
    private void addDrills(Blueprint bp){
        Layout l = bp.layout;
        int[] out = new int[2];
        for(int i = 0; i < l.drills.size(); i++){
            int s = l.drills.get(i)[0];
            Blueprint.Drill d = new Blueprint.Drill();
            d.x = l.sites.x[s];
            d.y = l.sites.y[s];
            d.size = l.sites.size[s];
            d.item = l.sites.item[s];
            int[] feeds = l.feeds(i);
            d.line = feeds == null ? -1 : feeds[0];
            d.pos = feeds == null ? 0 : feeds[1];
            d.entries = l.entries(s);
            List<Catalog.Drill> levels = new ArrayList<>();
            List<Double> rates = new ArrayList<>();
            List<List<Placement>> power = new ArrayList<>();
            List<Placement> patch = List.of();
            for(Catalog.Drill c : cat.drills){
                if(c.size != d.size || !tech.affordable(c, stock) || c.power > 0 && panel == null) continue;
                if(!Sites.dominant(g, cat, c, d.x, d.y, out) || out[0] != d.item) continue;
                double r = c.rate(out[0], out[1]);
                if(!rates.isEmpty() && r <= rates.get(rates.size() - 1) * 1.01) continue;
                int need = c.power > 0 ? panels.count(c.power) : 0;
                if(need > patch.size()) patch = panels.patch(d.x, d.y, d.size, need, null);
                if(need > patch.size()) continue;
                power.add(need == 0 ? null : patch.subList(0, need));
                if(need > 0) panels.take(patch);
                levels.add(c);
                rates.add(r);
            }
            if(levels.isEmpty()) continue;
            d.levels = levels.toArray(new Catalog.Drill[0]);
            d.rates = rates.stream().mapToDouble(v -> v).toArray();
            if(!patch.isEmpty()) d.power = power.toArray(new List[0]);
            bp.drills.add(d);
        }
    }

    /** Adds standing drills that the layout does not use any more, and tells their replacements about them. */
    private void addGhosts(Blueprint bp){
        Layout l = bp.layout;
        int planned = bp.drills.size();
        int[] out = new int[2];
        for(Placement p : ground.all()){
            if(!(p.block instanceof Catalog.Drill c) || !Sites.dominant(g, cat, c, p.x, p.y, out)) continue;
            boolean used = false;
            List<Blueprint.Drill> over = new ArrayList<>();
            for(int i = 0; i < planned; i++){
                Blueprint.Drill d = bp.drills.get(i);
                if(d.x == p.x && d.y == p.y && d.size == c.size) used = true;
                else if(d.x < p.x + c.size && p.x < d.x + d.size && d.y < p.y + c.size && p.y < d.y + d.size) over.add(d);
            }
            if(used) continue;
            int s = l.sites.siteAt(p.x, p.y, c.size);
            int[] to = s == -1 ? null : l.outlet(s);
            if(to == null) continue;
            Blueprint.Drill d = new Blueprint.Drill();
            d.x = p.x;
            d.y = p.y;
            d.size = c.size;
            d.item = out[0];
            d.line = to[0];
            d.pos = to[1];
            d.entries = l.entries(s);
            d.levels = new Catalog.Drill[]{c};
            d.rates = new double[]{c.rate(out[0], out[1])};
            d.ghost = true;
            for(Blueprint.Drill o : over) o.replaces = append(o.replaces, bp.drills.size());
            for(SupplyPlanner.Link k : bp.links){
                for(Placement q : k.removes) if(q.x == p.x && q.y == p.y) k.retires = append(k.retires, bp.drills.size());
            }
            bp.drills.add(d);
        }
    }

    /** Finds the belts where a junction, left over from a crossing, can stay. */
    private void markStraight(Blueprint bp){
        Layout l = bp.layout;
        //what is handed to a junction gets to the other side of it, where somebody may take it who must not get it
        Placement[] hands = new Placement[g.w * g.h];
        for(Slot s : bp.lineSlots) for(List<Placement> parts : s.parts) if(parts != null) for(Placement q : parts) cover(hands, q);
        for(Slot s : bp.coreSlots) for(List<Placement> parts : s.parts) if(parts != null) for(Placement q : parts) cover(hands, q);
        for(Blueprint.Drill d : bp.drills) cover(hands, d.placement(0));
        Set<Integer> used = new HashSet<>();
        for(Line line : l.lines) for(int t : line.tiles) used.add(t);
        for(Placement q : ground.all()){
            //belts that nobody needs any more are taken down when they lead into such a junction
            boolean belt = q.block instanceof Catalog.Belt || q.block == cat.junction || q.block == cat.bridge;
            if(!belt || used.contains(g.idx(q.x, q.y))) cover(hands, q);
        }
        for(int i = 0; i < bp.lineCount; i++){
            Line ln = l.lines.get(i);
            for(int t : ln.tiles) if(l.isFixed(t) && !l.isCrossing(t)) bp.straight[t] = true;
            for(int k = 1; k < ln.length(); k++){
                Placement p = ground.at(ln.tiles[k] % g.w, ln.tiles[k] / g.w);
                if(p == null || p.block != cat.junction || ln.roles[k] != Line.BELT || ln.dirs[k] != ln.dirs[k - 1] || l.isCrossing(ln.tiles[k])) continue;
                boolean fed = false;
                for(Blueprint.Drill d : bp.drills) for(int e = 0; e < d.entries.length; e += 2) fed |= d.entries[e] == i && d.entries[e + 1] == k;
                for(SupplyPlanner.Link link : bp.links) fed |= link.line == i && link.pos == k;
                for(int o = 0; o < bp.lineCount; o++) fed |= bp.parent[o] == i && bp.parentPos[o] == k;
                for(int s = 1; s < 4; s += 2){
                    int side = ln.dirs[k] + s & 3, ox = p.x - Dir.DX[side], oy = p.y - Dir.DY[side];
                    if(l.isPure(ox, oy) || g.in(ox, oy) && g.accepts[g.idx(ox, oy)]) fed |= handed(hands, p.x, p.y, side);
                }
                if(!fed) bp.straight[ln.tiles[k]] = true;
            }
        }
    }

    /** Whether something hands items to a junction from one side, directly or over more junctions. */
    private boolean handed(Placement[] hands, int x, int y, int side){
        Placement q;
        do{
            x += Dir.DX[side];
            y += Dir.DY[side];
            q = g.in(x, y) ? hands[g.idx(x, y)] : null;
        }while(q != null && q.block == cat.junction);
        return q != null && (!(q.block instanceof Catalog.Belt) || q.rotation == Dir.opposite(side));
    }

    /** Notes on which tiles something stands that passes items on or makes some. */
    private void cover(Placement[] tiles, Placement q){
        Catalog.Block b = q.block;
        boolean gate = b == cat.underflow || b == cat.overflow || b == cat.sorter || b == cat.invertedSorter || b == cat.router || b == cat.bridge || b == cat.unloader || b == cat.junction;
        if(!gate && !(b instanceof Catalog.Crafter) && !(b instanceof Catalog.Belt) && !(b instanceof Catalog.Drill)) return;
        for(int y = q.y; y < q.y + b.size; y++) for(int x = q.x; x < q.x + b.size; x++) if(g.in(x, y)) tiles[g.idx(x, y)] = q;
    }

    private static int[] append(int[] a, int v){
        int[] r = Arrays.copyOf(a, a.length + 1);
        r[a.length] = v;
        return r;
    }

    private Standing ground;
    /** Tiles that hold or are going to hold a gate. */
    private final Set<Integer> gates = new HashSet<>();

    /** Finds the belt tiles that need the faster belt when every drill has reached its final level. Where it stands already it counts from the start. */
    private void markWide(Blueprint bp){
        if(bp.fast == null) return;
        boolean[] wet = new boolean[bp.drills.size()];
        for(Blueprint.Water w : bp.waters) for(int d : w.drills) wet[d] = true;
        double[] need = new double[bp.nets];
        for(SupplyPlanner.Outlet o : bp.outlets) need[o.net] += o.rate;
        for(byte level = 2; level > 0; level--){
            double[][] flow = new double[bp.lineCount][];
            for(int i = 0; i < bp.lineCount; i++) flow[i] = new double[bp.wide[i].length];
            for(int i = 0; i < wet.length; i++){
                Blueprint.Drill d = bp.drills.get(i);
                double r = d.rates[d.rates.length - 1];
                if(level == 2 && wet[i]) r *= d.levels[d.levels.length - 1].waterBoost;
                for(int l = d.line, p = d.pos; l != -1; p = bp.parentPos[l], l = bp.parent[l]){
                    for(int k = p; k < flow[l].length; k++) flow[l][k] += r;
                }
            }
            for(SupplyPlanner.Outlet o : bp.outlets) Arrays.fill(flow[o.line], need[o.net]);
            //a tree with a bottleneck outside of the zone cannot be upgraded
            boolean[] stuck = new boolean[bp.treeCount];
            for(int pass = 0; pass < 2; pass++){
                for(int i = 0; i < bp.lineCount; i++){
                    int[] tiles = bp.layout.lines.get(i).tiles;
                    for(int k = 0; k < tiles.length; k++){
                        if(flow[i][k] <= bp.basic.capacity * 1.02) continue;
                        boolean there = bp.stands(new Placement(bp.fast, tiles[k] % g.w, tiles[k] / g.w, bp.layout.lines.get(i).dirs[k]), ground);
                        if(pass == 0) stuck[bp.treeOf[i]] |= !there && !g.usable(tiles[k] % g.w, tiles[k] / g.w);
                        else if(!stuck[bp.treeOf[i]]) bp.wide[i][k] = there ? 1 : level;
                    }
                }
            }
        }
    }

    //region factories beside belts

    /** Whether a factory can work beside a belt: everything arrives on the belt, and one small generator can power it. */
    public static boolean fitsBeside(Catalog cat, Catalog.Crafter c){
        if(c.power <= 0) return true;
        for(Catalog.Generator g : cat.generators) if(g.size == 1 && g.burn > 0 && g.power >= c.power) return true;
        return false;
    }

    private void addLineSlots(Blueprint bp){
        if(cat.underflow == null || !tech.affordable(cat.underflow, stock)) return;
        Layout l = bp.layout;
        Set<Long> joins = new HashSet<>();
        for(int i = 0; i < bp.lineCount; i++) if(bp.parent[i] != -1) joins.add(((long)bp.parent[i] << 32) | bp.parentPos[i]);

        //factories that stand; one between two belts belongs to the belt that brings more of what it needs
        Map<Integer, Double> served = new HashMap<>();
        for(int i = 0; i < bp.lineCount; i++){
            Line ln = l.lines.get(i);
            for(int k = 1; k < ln.length(); k++){
                Placement p = ground.at(ln.tiles[k] % g.w, ln.tiles[k] / g.w);
                if(p == null || p.block != cat.underflow) continue;
                gates.add(ln.tiles[k]);
                for(int side = 1; side <= 3; side += 2){
                    Slot s = lineSlot(bp, i, k, side, null, joins);
                    if(s == null) continue;
                    s.tree = bp.treeOf[i];
                    Placement factory = factory(s);
                    double supply = supply(bp, i, k)[cat.crafters.indexOf((Catalog.Crafter)factory.block)];
                    int at = g.idx(factory.x, factory.y);
                    if(supply <= served.getOrDefault(at, -1.0)) continue;
                    if(served.put(at, supply) != null) bp.lineSlots.removeIf(o -> factory.same(factory(o)));
                    bp.lineSlots.add(s);
                }
            }
        }

        //lines that lead to the core come first, because everything that is on the belts passes there
        for(int line = 0; line < bp.lineCount; line++){
            Line ln = l.lines.get(line);
            int t = bp.treeOf[line];
            boolean root = bp.parent[line] == -1;
            if(ln.only != -1 || l.lines.get(bp.rootLine[t]).join != Line.CORE) continue;
            boolean[] items = new boolean[cat.itemCount()];
            for(Blueprint.Drill d : bp.drills) for(int o = d.line; o != -1; o = bp.parent[o]) if(o == line) items[d.item] = true;
            int[] taps = taps(bp, line);
            for(int q = taps.length; q >= 0; q--){
                int first = q == 0 ? 1 : taps[q - 1] + 1, last = (q == taps.length ? ln.length() : taps[q]) - 1, found = 0, most = !root ? 2 : taps.length == 0 ? 6 : 4;
                for(int k = last; k >= first && found < most; k--){
                    double[] supply = supply(bp, line, k);
                    boolean enough = false;
                    for(int r = 0; r < supply.length; r++) enough |= supply[r] >= LEAST_SUPPLY && fitsBeside(cat, cat.crafters.get(r));
                    if(!enough) break;
                    for(int side = 1; side <= 3 && found < most; side += 2){
                        Slot s = lineSlot(bp, line, k, side, items, joins);
                        if(s == null) continue;
                        s.tree = t;
                        boolean any = false;
                        for(int r = 0; r < s.parts.length; r++){
                            if(supply[r] < LEAST_SUPPLY) s.parts[r] = null;
                            any |= s.parts[r] != null;
                        }
                        if(!any) continue;
                        bp.lineSlots.add(s);
                        for(List<Placement> parts : s.parts){
                            if(parts == null) continue;
                            for(Placement p : parts){
                                l.reserve(p.x, p.y, p.block.size);
                                if(p.block == cat.underflow) gates.add(g.idx(p.x, p.y));
                            }
                        }
                        found++;
                    }
                }
            }
        }

        Map<Long, Integer> ids = new HashMap<>();
        for(Slot s : bp.lineSlots){
            int rank = 0;
            for(int q : taps(bp, s.line)) if(q < s.pos) rank++;
            s.section = ids.computeIfAbsent(((long)s.line << 32) | rank, k -> ids.size());
        }
        bp.sectionTree = new int[ids.size()];
        bp.sectionRank = new int[ids.size()];
        for(var e : ids.entrySet()){
            bp.sectionTree[e.getValue()] = bp.treeOf[(int)(e.getKey() >> 32)];
            bp.sectionRank[e.getValue()] = e.getKey().intValue();
        }
    }

    /** Smallest share of its full speed that the drills must allow a factory. */
    private static final double LEAST_SUPPLY = 0.3;

    /** Positions of the taps on a line, in the order of the flow. */
    private static int[] taps(Blueprint bp, int line){
        return bp.links.stream().filter(k -> k.trunk == line).mapToInt(k -> k.trunkPos).sorted().toArray();
    }

    /**
     * Positions on a line where a certain factory stands or fits beside it, in the order of the flow, each with the lower left corner
     * of the factory. Nothing is reserved, so the places may overlap.
     *
     * @param items what the belt carries
     * @param links taps that are planned already
     */
    List<int[]> places(Layout l, int line, Catalog.Crafter c, boolean[] items, List<SupplyPlanner.Link> links, Standing ground){
        this.ground = ground;
        gates.clear();
        Blueprint bp = new Blueprint(l, cat, cat.belt(), null, null);
        for(SupplyPlanner.Link k : links){
            for(Placement p : k.parts){
                if(p.block == cat.underflow) gates.add(g.idx(p.x, p.y));
                if(p.block == cat.junction) bp.shielded[g.idx(p.x, p.y)] = true;
            }
        }
        for(Placement p : ground.all()) if(p.block == cat.underflow) gates.add(g.idx(p.x, p.y));
        Set<Long> joins = new HashSet<>();
        for(int i = 0; i < bp.lineCount; i++) if(bp.parent[i] != -1) joins.add(((long)bp.parent[i] << 32) | bp.parentPos[i]);
        List<int[]> out = new ArrayList<>();
        int r = cat.crafters.indexOf(c);
        for(int k = 1; k < l.lines.get(line).length(); k++){
            for(int side = 1; side <= 3; side += 2){
                Slot s = lineSlot(bp, line, k, side, null, joins);
                if(s == null || s.parts[r] == null) s = gates.contains(l.lines.get(line).tiles[k]) ? null : lineSlot(bp, line, k, side, items, joins);
                if(s == null || s.parts[r] == null) continue;
                for(Placement p : s.parts[r]) if(p.block == c) out.add(new int[]{k, p.x, p.y});
            }
        }
        return out;
    }

    private static Placement factory(Slot s){
        for(List<Placement> parts : s.parts) if(parts != null) for(Placement p : parts) if(p.block instanceof Catalog.Crafter) return p;
        return null;
    }

    /** Share of its full speed at which each kind of factory could work with what all drills together send past a tile. */
    private double[] supply(Blueprint bp, int line, int pos){
        double[] flow = cat.zero(), x = new double[cat.crafters.size()];
        for(Blueprint.Drill d : bp.drills){
            for(int l = d.line, p = d.pos; l != -1; p = bp.parentPos[l], l = bp.parent[l]) if(l == line && p <= pos) flow[d.item] += d.rates[d.rates.length - 1];
        }
        for(int r = 0; r < x.length; r++){
            Catalog.Crafter c = cat.crafters.get(r);
            x[r] = 1;
            for(int i = 0; i < flow.length; i++) if(c.in[i] > 0) x[r] = Math.min(x[r], flow[i] / c.in[i]);
        }
        return x;
    }

    /** Whether items pass straight over the tile, so that a gate can replace the belt. */
    private boolean gateFits(Blueprint bp, int line, int k, Set<Long> joins){
        Line ln = bp.layout.lines.get(line);
        if(k < 1 || k >= ln.length()) return false;
        if(bp.shielded[ln.tiles[k]] || bp.layout.mustBeQuiet(ln.tiles[k] % g.w, ln.tiles[k] / g.w)) return false;
        //two gates in a row would not pass anything on
        if(gates.contains(ln.tiles[k - 1]) || k + 1 < ln.length() && gates.contains(ln.tiles[k + 1])) return false;
        return ln.roles[k] == Line.BELT && ln.roles[k - 1] == Line.BELT && ln.dirs[k] == ln.dirs[k - 1]
            && !bp.layout.isCrossing(ln.tiles[k]) && !joins.contains(((long)line << 32) | k)
            && (k + 1 >= ln.length() || ln.roles[k + 1] != Line.BRIDGE_IN && !bp.layout.isCrossing(ln.tiles[k + 1]));
    }

    /** Whether nothing on the other side of a gate takes items; it would get as many as what is on the side that it is meant for. */
    private boolean alone(Layout l, int x, int y, int sd){
        return !l.isBelt(x - Dir.DX[sd], y - Dir.DY[sd]) && !g.isCore(x - Dir.DX[sd], y - Dir.DY[sd]);
    }

    /** @param items what the belt carries; null to look for a factory that stands already */
    private Slot lineSlot(Blueprint bp, int line, int k, int side, boolean[] items, Set<Long> joins){
        boolean standing = items == null;
        if(!standing && !gateFits(bp, line, k, joins)) return null;
        Layout l = bp.layout;
        Line ln = l.lines.get(line);
        int d = ln.dirs[k], sd = (d + side) & 3, tx = ln.tiles[k] % g.w, ty = ln.tiles[k] / g.w;
        Slot slot = null;
        for(int r = 0; r < cat.crafters.size(); r++){
            Catalog.Crafter c = cat.crafters.get(r);
            if(!standing && !tech.affordable(c, stock)) continue;
            boolean fed = true, any = false;
            for(int i = 0; i < c.in.length; i++){
                if(c.in[i] <= 0) continue;
                any = true;
                if(!standing && !items[i]) fed = false;
            }
            if(!fed || !any) continue;
            //the factory covers the tiles beside the gate and the following belts
            int[] corner = beside(tx, ty, d, sd, 0, c.size);
            if(!standing && !alone(l, tx, ty, sd)) continue;
            if(!standing && (!free(l, corner[0], corner[1], c.size) || touchesPure(l, corner[0], corner[1], c.size))) continue;
            List<Placement> parts = new ArrayList<>();
            parts.add(new Placement(cat.underflow, tx, ty, 0));
            double burn = 0;
            if(c.power > 0){
                if(burner == null || burner.power < c.power) continue;
                int k2 = k + c.size;
                if(k2 >= ln.length()) continue;
                boolean ok = standing || gateFits(bp, line, k2, joins) && alone(l, ln.tiles[k2] % g.w, ln.tiles[k2] / g.w, sd);
                for(int j = k; ok && j <= k2; j++) ok = ln.dirs[j] == d;
                int[] gen = beside(tx, ty, d, sd, c.size, 1);
                boolean fuel = standing;
                for(int i = 0; !fuel && i < items.length; i++) fuel = items[i] && burner.fuel[i];
                if(!ok || !fuel || !standing && !free(l, gen[0], gen[1], 1)) continue;
                parts.add(new Placement(cat.underflow, ln.tiles[k2] % g.w, ln.tiles[k2] / g.w, 0));
                parts.add(new Placement(burner, gen[0], gen[1], 0));
                burn = burner.burn;
            }
            parts.add(new Placement(c, corner[0], corner[1], 0));
            if(standing && !bp.stand(parts, ground)) continue;
            if(slot == null){
                slot = new Slot(cat.crafters.size());
                slot.line = line;
                slot.pos = k;
            }
            slot.parts[r] = parts;
            slot.burn[r] = burn;
        }
        return slot;
    }

    /** Lower left corner of a block that lies beside a belt: {@code along} tiles further downstream, directly at the belt. */
    private static int[] beside(int tx, int ty, int d, int sd, int along, int size){
        int x1 = tx + Dir.DX[d] * along + Dir.DX[sd], y1 = ty + Dir.DY[d] * along + Dir.DY[sd];
        int x2 = x1 + (Dir.DX[d] + Dir.DX[sd]) * (size - 1), y2 = y1 + (Dir.DY[d] + Dir.DY[sd]) * (size - 1);
        return new int[]{Math.min(x1, x2), Math.min(y1, y2)};
    }

    private boolean free(Layout l, int x, int y, int size){
        for(int dy = 0; dy < size; dy++) for(int dx = 0; dx < size; dx++) if(!l.isBuildable(x + dx, y + dy)) return false;
        return true;
    }

    private boolean touchesPure(Layout l, int x, int y, int size){
        for(int k = 0; k < size; k++){
            if(l.isPure(x - 1, y + k) || l.isPure(x + size, y + k) || l.isPure(x + k, y - 1) || l.isPure(x + k, y + size)) return true;
        }
        return false;
    }

    //endregion
    //region factories at the core

    /** Whether something on the place could hand its products to a building of the player. */
    private boolean besidePlayer(int x, int y, int size){
        for(int dy = 0; dy < size; dy++) for(int dx = 0; dx < size; dx++) if(g.besideAcceptor(x + dx, y + dy)) return true;
        return false;
    }

    private void addCoreSlots(Blueprint bp, List<Side> sides){
        if(cat.unloader == null || !tech.affordable(cat.unloader, stock)) return;
        int pair = 0;
        List<Side> side = new ArrayList<>();
        List<Integer> halves = new ArrayList<>();
        for(Side s : sides){
            int[] u = sideTile(g, s.dir, s.at, 1), gen = sideTile(g, s.dir, s.at, 2);
            for(int half = 0; half < 2; half++){
                Slot slot = new Slot(cat.crafters.size());
                slot.pair = pair;
                slot.shared.add(new Placement(cat.unloader, u[0], u[1], 0));
                if(burner != null){
                    slot.generator = new Placement(burner, gen[0], gen[1], 0);
                    slot.generatorBurn = burner.burn;
                }
                boolean any = false;
                for(int r = 0; r < cat.crafters.size(); r++){
                    Catalog.Crafter c = cat.crafters.get(r);
                    if(c.size > s.depth || !tech.affordable(c, stock)) continue;
                    boolean fed = true;
                    for(int i = 0; i < c.in.length; i++) if(c.in[i] > 0 && !tech.usable[i]) fed = false;
                    if(!fed) continue;
                    int from = half == 0 ? s.at - c.size : s.at + 1;
                    //the product can only be handed over where factory and core touch
                    if(from + c.size - 1 < 0 || from > g.coreSize - 1) continue;
                    int[] corner = sideCorner(g, s.dir, from, 1, c.size);
                    Placement here = ground.at(corner[0], corner[1]);
                    if((here == null || here.block != c) && (besidePlayer(corner[0], corner[1], c.size) || touchesPure(bp.layout, corner[0], corner[1], c.size))) continue;
                    slot.parts[r] = new ArrayList<>(List.of(new Placement(c, corner[0], corner[1], 0)));
                    any = true;
                }
                if(any){
                    bp.coreSlots.add(slot);
                    side.add(s);
                    halves.add(half);
                }
            }
            pair++;
        }
        for(int i = 0; i < side.size() && panel != null; i++) power(bp.coreSlots.get(i), side.get(i), halves.get(i));
    }

    /** Finds places for the panels of a factory at the core. Recipes that need more than there is space for have to do without. */
    private void power(Slot slot, Side s, int half){
        List<Placement> all = new ArrayList<>();
        for(int size = 1; size <= s.depth; size++){
            int most = 0;
            Placement at = null;
            for(int r = 0; r < slot.parts.length; r++){
                Catalog.Crafter c = cat.crafters.get(r);
                if(slot.parts[r] == null || c.size != size || c.power <= 0) continue;
                most = Math.max(most, panels.count(c.power));
                at = slot.parts[r].get(0);
            }
            if(at == null) continue;
            Placement f = at;
            //a small factory leaves space beside the core
            List<Placement> patch = panels.patch(at.x, at.y, size, most, (x, y) -> {
                if(x >= f.x && y >= f.y && x < f.x + f.block.size && y < f.y + f.block.size) return false;
                for(int o = 1; o <= s.depth; o++) for(int a = 1; a <= s.depth; a++) if(Arrays.equals(sideTile(g, s.dir, half == 0 ? s.at - a : s.at + a, o), new int[]{x, y})) return true;
                return false;
            });
            for(int r = 0; r < slot.parts.length; r++){
                Catalog.Crafter c = cat.crafters.get(r);
                if(slot.parts[r] == null || c.size != size || c.power <= 0) continue;
                int need = panels.count(c.power);
                if(need <= patch.size()) slot.panels[r] = List.copyOf(patch.subList(0, need));
            }
            all.addAll(patch);
        }
        panels.take(all);
    }

    //endregion
}
