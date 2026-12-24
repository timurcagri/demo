package qm.plan;

import qm.model.*;

import java.util.*;

/**
 * A place where a factory can stand, together with everything it needs there. Two kinds exist:
 * <ul>
 * <li>line slots sit beside a belt and are fed by gates in the belt, so they work without advanced materials;</li>
 * <li>core slots touch the core and are fed by an unloader, so they can use everything that is in stock.</li>
 * </ul>
 */
public final class Slot{
    /** Tree of the line that passes, or -1 for slots at the core. */
    public int tree = -1;
    /** Part of the line between two taps, see {@link Blueprint#sectionTree}. Factories in one section are interchangeable. */
    public int section = -1;
    /** Line and index of the gate tile. */
    public int line = -1, pos;
    /** Core slots come in pairs that share an unloader and a generator. */
    public int pair = -1;
    /** What has to be built for each recipe (index into the catalog's crafters); null where the recipe does not fit. */
    public List<Placement>[] parts;
    /** Fuel items per second burned by the generator that belongs to the recipe. */
    public double[] burn;
    /** Core slots: panels that power the recipe if it does not get power from the generator of the pair; null where there is no space. */
    public List<Placement>[] panels;
    /** Additional parts that are needed once per pair. */
    public List<Placement> shared = new ArrayList<>();
    /** Sharing: generator for the pair, needed when a recipe uses power. */
    public Placement generator;
    public double generatorBurn;

    @SuppressWarnings("unchecked")
    public Slot(int recipes){
        parts = new List[recipes];
        panels = new List[recipes];
        burn = new double[recipes];
    }

    public static double[] cost(Catalog cat, Collection<Placement> parts){
        double[] c = cat.zero();
        for(Placement p : parts) for(int i = 0; i < c.length; i++) c[i] += p.block.cost[i];
        return c;
    }

    public static double seconds(Collection<Placement> parts){
        double s = 0;
        for(Placement p : parts) s += p.block.buildSeconds;
        return s;
    }
}
