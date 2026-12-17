package econ.mod;

import econ.layout.Grid;
import econ.model.Res;
import econ.plan.Model;
import mindustry.game.Team;

/** Plans the drill fields of a map under several settings and reports whether the layout validator accepts them. */
public final class LayoutCheck {
    public static void main(String[] args) {
        String map = args.length > 0 ? args[0] : "serpulo/facility32m";
        EngineBoot.loadMap(map);
        Grid g = MindustryAdapter.readGrid(Team.sharded);
        double[] w = Model.effortWeights();
        for (boolean raw : new boolean[] {false, true})
            for (int max : new int[] {6, 8, 10}) {
                try {
                    var l = EngineAgent.planLayouts(g.copy(), LiveAgent.DEFAULT_WANTED, max, w, raw);
                    System.out.printf("rawCoal=%b maxSites=%d: ok, %d sites%n%s", raw, max, l.size(), EngineAgent.describe(l));
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage());
                    System.out.printf("rawCoal=%b maxSites=%d: %s%n", raw, max, m.length() > 200 ? m.substring(0, 200) + "..." : m);
                }
            }
    }
}
