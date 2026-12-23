package qm.model;

import java.util.*;

/**
 * Derives what each item is worth from the technology tree instead of from a hand written table.
 *
 * <p>The price of an item is its cost of production in a competitive economy, expressed in units of the base ore:
 * <ul>
 * <li>ores: the ground they occupy (slower drilling and scarcer ore make land more valuable, as does the construction value
 *     that the game itself assigns to the item) plus the drill and its power, written off over a fixed period;</li>
 * <li>products: their inputs, the factory and its power, plus a producer margin.</li>
 * </ul>
 * Prices depend on each other (drills are made from the ores they mine), so they are the fixed point of a contraction.
 * The usual ranking of the game falls out of this: sand and scrap, copper, lead, coal, titanium, silicon and graphite,
 * thorium, then surge alloy and phase fabric.
 */
public final class Prices{
    /** Period over which capital is written off, in seconds. */
    static final double WRITE_OFF = 600;
    static final double MARGIN = 0.25;
    /** What an item in stock is worth when nothing can be built from it: only the option to refine it later. */
    static final double INTERMEDIATE = 0.25;

    private Prices(){}

    /**
     * @param oreTiles number of reachable ore tiles per item
     * @param fixed user supplied prices, NaN where the derived price should be used; may be null
     */
    public static double[] derive(Catalog cat, int[] oreTiles, double[] fixed){
        int n = cat.itemCount();
        double[] land = new double[n];
        Arrays.fill(land, Double.NaN);

        //the reference is the most abundant ore that can be used for construction with entry level equipment
        int ref = -1;
        for(Catalog.Item it : cat.items){
            Catalog.Drill d = cat.firstDrill(it.id);
            if(d == null || !it.buildable || d != cat.drills.get(0)) continue;
            if(ref == -1 || oreTiles[it.id] > oreTiles[ref]) ref = it.id;
        }
        double refTiles = ref == -1 ? 100 : Math.max(oreTiles[ref], 20);
        double refTime = ref == -1 ? 1 : cat.firstDrill(ref).secondsPerItem[ref];
        double refWeight = ref == -1 ? 1 : cat.items[ref].buildWeight;

        for(Catalog.Item it : cat.items){
            Catalog.Drill d = cat.firstDrill(it.id);
            if(d == null) continue;
            double scarcity = Math.sqrt(refTiles / Math.max(oreTiles[it.id], 1));
            double use = it.buildable ? Math.max(1, it.buildWeight / refWeight) : 1;
            //scarcity only matters for materials that something can be made of; rare scrap is still scrap
            if(it.buildable && ref != -1) use *= Math.min(1, 3.0 * it.uses / Math.max(1, cat.items[ref].uses));
            land[it.id] = d.secondsPerItem[it.id] / refTime * Math.min(4, Math.max(0.25, scarcity)) * use;
        }

        double[] p = new double[n], q = new double[n];
        Arrays.fill(p, 1);
        for(int iter = 0; iter < 200; iter++){
            double power = powerPrice(cat, p);
            Arrays.fill(q, Double.POSITIVE_INFINITY);
            for(int i = 0; i < n; i++){
                if(Double.isNaN(land[i])) continue;
                for(Catalog.Drill d : cat.drills){
                    if(!d.canMine(i)) continue;
                    double rate = d.rate(i, d.size * d.size);
                    q[i] = Math.min(q[i], land[i] + (worth(d.cost, p) / WRITE_OFF + d.power * power) / rate);
                }
            }
            for(Catalog.Crafter c : cat.crafters){
                double cost = worth(c.cost, p) / WRITE_OFF + c.power * power, made = 0;
                for(int i = 0; i < n; i++){
                    cost += c.in[i] * p[i];
                    made += c.out[i];
                }
                for(int i = 0; i < n; i++){
                    if(c.out[i] > 0) q[i] = Math.min(q[i], cost / made * (1 + MARGIN));
                }
            }
            double change = 0;
            for(int i = 0; i < n; i++){
                if(Double.isInfinite(q[i])){
                    //cannot be produced here: value it by the construction effort the game assigns to it
                    q[i] = 4 * Math.max(0.5, cat.items[i].buildWeight);
                }
                if(fixed != null && !Double.isNaN(fixed[i])) q[i] = fixed[i];
                change = Math.max(change, Math.abs(q[i] - p[i]) / Math.max(1e-9, p[i]));
                p[i] = q[i];
            }
            if(change < 1e-6) break;
        }
        return p;
    }

    /**
     * What a unit in stock is worth to the player. Materials that nothing can be built from count for little until they have been
     * turned into something useful, which is what makes factories attractive to the planner.
     */
    public static double[] stockValue(Catalog cat, double[] price, double[] fixed){
        double[] v = price.clone();
        for(int i = 0; i < v.length; i++){
            if(!cat.items[i].buildable && (fixed == null || Double.isNaN(fixed[i]))) v[i] *= INTERMEDIATE;
        }
        return v;
    }

    /** Price of one unit of power per tick, sustained for one second, from the cheapest source. */
    public static double powerPrice(Catalog cat, double[] p){
        double best = Double.POSITIVE_INFINITY;
        for(Catalog.Generator g : cat.generators){
            double fuel = 0;
            if(g.burn > 0){
                fuel = Double.POSITIVE_INFINITY;
                for(int i = 0; i < p.length; i++) if(g.fuel[i]) fuel = Math.min(fuel, g.burn * p[i]);
            }
            best = Math.min(best, (worth(g.cost, p) / WRITE_OFF + fuel) / g.power);
        }
        return Double.isInfinite(best) ? 1 : best;
    }

    public static double worth(double[] amounts, double[] prices){
        double sum = 0;
        for(int i = 0; i < prices.length; i++) sum += amounts[i] * prices[i];
        return sum;
    }
}
