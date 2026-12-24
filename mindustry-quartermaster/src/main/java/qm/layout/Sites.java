package qm.layout;

import qm.model.*;

import java.util.*;

/**
 * All positions where a drill would find ore. A site is a square footprint; which drill stands on it can change over time
 * (drills of equal size replace each other in place), so the site stores the best yield that the available technology allows.
 */
public final class Sites{
    public final Grid g;
    public final Catalog cat;
    /** Distinct drill sizes. */
    public final int[] sizes;
    /** Per site: lower left corner, size, mined item, ore tiles, items per second and the drill that defines the yield. */
    public final int[] x, y, size, item, count;
    public final double[] rate;
    public final Catalog.Drill[] drill;
    public final int n;
    /** Site id by size index and lower left tile, or -1. */
    final int[][] at;

    /** @param extra tells for a lower left corner and a size whether a drill stands there, even if it is outside of the zone */
    public Sites(Grid g, Catalog cat, List<Catalog.Drill> allowed, Stands extra){
        this.g = g;
        this.cat = cat;
        TreeSet<Integer> ss = new TreeSet<>();
        for(Catalog.Drill d : allowed) ss.add(d.size);
        sizes = ss.stream().mapToInt(i -> i).toArray();
        at = new int[sizes.length][g.w * g.h];

        List<int[]> found = new ArrayList<>();
        List<Catalog.Drill> spec = new ArrayList<>();
        int[] yield = new int[2];
        for(int s = 0; s < sizes.length; s++){
            Arrays.fill(at[s], -1);
            for(int cy = 0; cy + sizes[s] <= g.h; cy++){
                for(int cx = 0; cx + sizes[s] <= g.w; cx++){
                    if(!g.usable(cx, cy, sizes[s]) && (extra == null || !extra.drill(cx, cy, sizes[s]))) continue;
                    Catalog.Drill best = null;
                    int bi = -1, bc = 0;
                    for(Catalog.Drill d : allowed){
                        if(d.size != sizes[s] || !dominant(g, cat, d, cx, cy, yield)) continue;
                        //later drills are better versions of the same size
                        if(best == null || d.rate(yield[0], yield[1]) > best.rate(bi, bc) || yield[0] != bi){
                            best = d;
                            bi = yield[0];
                            bc = yield[1];
                        }
                    }
                    //where a smaller drill would do, it is the better choice
                    if(best == null || smaller(allowed, sizes[s], bi) && (extra == null || !extra.drill(cx, cy, sizes[s]))) continue;
                    at[s][g.idx(cx, cy)] = found.size();
                    found.add(new int[]{cx, cy, sizes[s], bi, bc});
                    spec.add(best);
                }
            }
        }
        n = found.size();
        x = new int[n];
        y = new int[n];
        size = new int[n];
        item = new int[n];
        count = new int[n];
        rate = new double[n];
        drill = spec.toArray(new Catalog.Drill[0]);
        for(int i = 0; i < n; i++){
            int[] f = found.get(i);
            x[i] = f[0];
            y[i] = f[1];
            size[i] = f[2];
            item[i] = f[3];
            count[i] = f[4];
            rate[i] = drill[i].rate(f[3], f[4]);
        }
    }

    private static boolean smaller(List<Catalog.Drill> allowed, int size, int item){
        for(Catalog.Drill d : allowed) if(d.size < size && d.canMine(item)) return true;
        return false;
    }

    /** Tells where drills have been built. */
    public interface Stands{
        boolean drill(int x, int y, int size);
    }

    /**
     * Item and tile count that a drill mines at a position; mirrors {@code Drill.countOre}: ordinary items win over low priority
     * ones, then the most frequent one wins, then the one with the higher id.
     */
    public static boolean dominant(Grid g, Catalog cat, Catalog.Drill d, int cx, int cy, int[] out){
        int bi = -1, bc = 0;
        for(int k = 0; k < d.size * d.size; k++){
            int it = g.ore[g.idx(cx + k % d.size, cy + k / d.size)];
            if(it < 0 || it == bi || !d.canMine(it)) continue;
            int c = 0;
            for(int m = 0; m < d.size * d.size; m++) if(g.ore[g.idx(cx + m % d.size, cy + m / d.size)] == it) c++;
            boolean better;
            if(bi == -1) better = true;
            else if(cat.items[it].lowPriority != cat.items[bi].lowPriority) better = cat.items[bi].lowPriority;
            else if(c != bc) better = c > bc;
            else better = it > bi;
            if(better){
                bi = it;
                bc = c;
            }
        }
        out[0] = bi;
        out[1] = bc;
        return bi != -1;
    }

    /** Site by lower left corner and size of the drill in tiles, or -1. */
    public int siteAt(int cx, int cy, int tiles){
        for(int k = 0; k < sizes.length; k++) if(sizes[k] == tiles) return at(k, cx, cy);
        return -1;
    }

    /** Site by size index and lower left corner. */
    int at(int sizeIndex, int cx, int cy){
        return g.in(cx, cy) ? at[sizeIndex][g.idx(cx, cy)] : -1;
    }
}
