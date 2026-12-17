package econ.plan;

/**
 * A planner decision. {@code index} is a site for DRILL / UPGRADE / TIBELT, a plant spec for PLANT, unused for COREUP.
 * DRILL builds the next slot of a site; UPGRADE swaps a mechanical drill for a pneumatic one; TIBELT replaces a
 * site's belts with titanium conveyors; PLANT builds one production module; COREUP replaces the shard.
 */
public record Action(Kind kind, int index) {
    public enum Kind { DRILL, UPGRADE, TIBELT, PLANT, COREUP }

    public static Action drill(int site) { return new Action(Kind.DRILL, site); }
    public static Action upgrade(int site) { return new Action(Kind.UPGRADE, site); }
    public static Action tibelt(int site) { return new Action(Kind.TIBELT, site); }
    public static Action plant(int spec) { return new Action(Kind.PLANT, spec); }
    public static Action coreUp() { return new Action(Kind.COREUP, 0); }

    /** The site the action acts on (valid for DRILL / UPGRADE / TIBELT). */
    public int site() { return index; }

    @Override public String toString() { return kind + "@" + index; }
}
