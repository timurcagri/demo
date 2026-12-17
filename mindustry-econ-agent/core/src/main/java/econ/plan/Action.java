package econ.plan;

/** A planner decision. DRILL builds the next slot of a site; UPGRADE swaps a mechanical drill for a pneumatic one. */
public record Action(Kind kind, int site) {
    public enum Kind { DRILL, UPGRADE }

    public static Action drill(int site) { return new Action(Kind.DRILL, site); }
    public static Action upgrade(int site) { return new Action(Kind.UPGRADE, site); }

    @Override public String toString() { return kind + "@" + site; }
}
