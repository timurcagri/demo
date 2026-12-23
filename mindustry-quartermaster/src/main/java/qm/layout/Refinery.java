package qm.layout;

import qm.model.*;

import java.util.*;

/**
 * Values a mixture of items by what factories could make of it. The layout search uses this to see that sand on a coal belt is
 * worth more than sand on a belt of its own, without having to place the factories itself.
 */
public final class Refinery{
    /** Most factories of one kind that are assumed to find a place. */
    private static final double MAX_RUNS = 4;

    private final double[] price;
    private final int n;
    /** Per recipe: input per second, added value per second at full speed, and capital cost per second. */
    private final double[][] in;
    private final double[] margin, capital;
    private final int[][] orders;
    private final double[] rest;
    /** Items that occur in a recipe. */
    public final boolean[] relevant;

    /**
     * @param recipes factories that can be built
     * @param costRate conversion from construction cost to cost per second
     */
    public Refinery(Catalog cat, List<Catalog.Crafter> recipes, double[] price, double costRate){
        this.price = price;
        n = cat.itemCount();
        rest = new double[n];
        relevant = new boolean[n];
        double power = Prices.powerPrice(cat, price);
        List<double[]> ins = new ArrayList<>();
        List<double[]> vals = new ArrayList<>();
        for(Catalog.Crafter c : recipes){
            double m = -c.power * power, k = Prices.worth(c.cost, price) * costRate;
            for(int i = 0; i < n; i++) m += price[i] * (c.out[i] - c.in[i]);
            if(m <= k) continue;
            ins.add(c.in);
            vals.add(new double[]{m, k});
        }
        //few recipes are enough; keep the ones with the highest margin
        while(ins.size() > 4){
            int worst = 0;
            for(int i = 1; i < vals.size(); i++) if(vals.get(i)[0] < vals.get(worst)[0]) worst = i;
            ins.remove(worst);
            vals.remove(worst);
        }
        in = ins.toArray(new double[0][]);
        margin = vals.stream().mapToDouble(v -> v[0]).toArray();
        capital = vals.stream().mapToDouble(v -> v[1]).toArray();
        for(double[] r : in) for(int i = 0; i < n; i++) if(r[i] > 0) relevant[i] = true;
        List<int[]> o = new ArrayList<>();
        permute(new int[in.length], new boolean[in.length], 0, o);
        orders = o.toArray(new int[0][]);
    }

    private static void permute(int[] cur, boolean[] used, int k, List<int[]> out){
        if(k == cur.length){
            out.add(cur.clone());
            return;
        }
        for(int i = 0; i < cur.length; i++){
            if(used[i]) continue;
            used[i] = true;
            cur[k] = i;
            permute(cur, used, k + 1, out);
            used[i] = false;
        }
    }

    public boolean isEmpty(){
        return in.length == 0;
    }

    /** Added value per second over selling the mixture raw. */
    public double value(double[] flow){
        double best = 0;
        for(int[] order : orders){
            System.arraycopy(flow, 0, rest, 0, n);
            double v = 0;
            for(int r : order){
                double x = MAX_RUNS;
                for(int i = 0; i < n; i++) if(in[r][i] > 0) x = Math.min(x, rest[i] / in[r][i]);
                //a factory that would mostly stand still is not built
                if(x * margin[r] <= capital[r] * Math.ceil(x - 1e-9)) continue;
                v += x * margin[r] - capital[r] * Math.ceil(x - 1e-9);
                for(int i = 0; i < n; i++) if(in[r][i] > 0) rest[i] -= x * in[r][i];
            }
            best = Math.max(best, v);
        }
        return best;
    }

    /** Fills {@code out} with the added value of one more item per second of each kind, averaged over a step. */
    public void marginal(double[] flow, double step, double[] out){
        double base = value(flow);
        for(int i = 0; i < n; i++){
            if(!relevant[i]){
                out[i] = 0;
                continue;
            }
            double f = flow[i];
            flow[i] = f + step;
            out[i] = (value(flow) - base) / step;
            flow[i] = f;
        }
    }
}
