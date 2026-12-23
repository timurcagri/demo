package qm.model;

/** Which items and blocks can be obtained at all, given the ore in the zone, the stock and the available technology. */
public final class Tech{
    /** Items with a permanent source. */
    public final boolean[] renewable;
    /** Items with a source, or with at least some stock. */
    public final boolean[] usable;

    /**
     * @param oreTiles reachable ore tiles per item
     * @param income items that already arrive from elsewhere (hand mining, existing buildings); may be null
     */
    public Tech(Catalog cat, int[] oreTiles, double[] stock, boolean[] income, Catalog.Builder unit){
        int n = cat.itemCount();
        renewable = new boolean[n];
        usable = new boolean[n];
        for(int i = 0; i < n; i++){
            boolean byHand = unit != null && !Double.isNaN(unit.mineRate[i]) && oreTiles[i] > 0;
            renewable[i] = byHand || income != null && income[i];
            usable[i] = renewable[i] || stock[i] >= 1;
        }
        for(boolean changed = true; changed; ){
            changed = false;
            for(Catalog.Drill d : cat.drills){
                if(!affordable(d, stock) || d.power > 0 && !power(cat, stock)) continue;
                for(int i = 0; i < n; i++){
                    if(!renewable[i] && oreTiles[i] > 0 && d.canMine(i)) renewable[i] = usable[i] = changed = true;
                }
            }
            for(Catalog.Crafter c : cat.crafters){
                if(!affordable(c, stock) || c.power > 0 && !power(cat, stock)) continue;
                boolean fed = true;
                for(int i = 0; i < n; i++) if(c.in[i] > 0 && !renewable[i]) fed = false;
                if(!fed) continue;
                for(int i = 0; i < n; i++) if(c.out[i] > 0 && !renewable[i]) renewable[i] = usable[i] = changed = true;
            }
        }
    }

    /** Whether everything that the block is made of has a source, or enough of it is in stock. */
    public boolean affordable(Catalog.Block b, double[] stock){
        if(b == null) return false;
        for(int i = 0; i < b.cost.length; i++) if(b.cost[i] > 0 && !renewable[i] && stock[i] < b.cost[i]) return false;
        return true;
    }

    /** Whether all inputs of a factory have a source. */
    public boolean fed(Catalog.Crafter c){
        for(int i = 0; i < c.in.length; i++) if(c.in[i] > 0 && !renewable[i]) return false;
        return true;
    }

    private boolean power(Catalog cat, double[] stock){
        for(Catalog.Generator g : cat.generators){
            if(!affordable(g, stock)) continue;
            if(g.burn == 0) return true;
            for(int i = 0; i < g.fuel.length; i++) if(g.fuel[i] && renewable[i]) return true;
        }
        return false;
    }
}
