package econ.model;

/**
 * Items the economy planner reasons about. Numbers are copied from Mindustry v8
 * ({@code content/Items.java}); {@code buildCost} is {@code Item.cost}, i.e. how many ticks one
 * unit of the item adds to a block's build time.
 */
public enum Res {
    COPPER("copper", 1, 0.5, false),
    LEAD("lead", 1, 0.7, false),
    SAND("sand", 0, 1.0, true),      // lowPriority: loses ties against any other ore under a drill
    COAL("coal", 2, 1.0, false),
    TITANIUM("titanium", 3, 1.0, false),
    SCRAP("scrap", 0, 0.5, false),
    GRAPHITE("graphite", 0, 1.0, false),
    SILICON("silicon", 0, 0.8, false),
    METAGLASS("metaglass", 0, 1.5, false);

    public static final int N = values().length;

    /** Mindustry content name, used by the engine adapter. */
    public final String id;
    public final int hardness;
    public final double buildCost;
    public final boolean lowPriority;

    Res(String id, int hardness, double buildCost, boolean lowPriority) {
        this.id = id;
        this.hardness = hardness;
        this.buildCost = buildCost;
        this.lowPriority = lowPriority;
    }

    public static Res byId(String id) {
        for (Res r : values()) if (r.id.equals(id)) return r;
        return null;
    }
}
