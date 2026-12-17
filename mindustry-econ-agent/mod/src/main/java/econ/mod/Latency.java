package econ.mod;

import econ.layout.SiteLayout;
import econ.model.Res;
import econ.plan.Model;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.util.List;
import java.util.Locale;

import static mindustry.Vars.*;

/**
 * Calibration E5: how long after a drill is finished does its output start to arrive? For every planned
 * field, place the whole trunk plus the first drill instantly, run, and compare what the core received
 * with {@code steady rate x time}. The shortfall divided by the rate is the effective startup latency.
 */
public final class Latency {
    public static void main(String[] args) {
        String[] maps = args.length > 0 ? args : new String[] {"serpulo/groundZero", "serpulo/frozenForest"};
        System.out.printf("%-22s %4s %-9s %6s %6s | %9s %9s %8s | %8s%n", "map", "site", "item", "trunk", "belts", "firstItem", "steady/s", "model/s", "latency");
        double sxx = 0, sxy = 0, sx = 0, sy = 0; int n = 0;
        for (String map : maps) {
            EngineBoot.loadMap(map);
            int sites = EngineAgent.create(LiveAgent.DEFAULT_WANTED, 8, Model.effortWeights()).layouts.size();
            for (int i = 0; i < sites; i++) {
                EngineBoot.loadMap(map);
                EngineAgent a = EngineAgent.create(LiveAgent.DEFAULT_WANTED, 8, Model.effortWeights());
                SiteLayout l = a.layouts.get(i);
                Team team = EngineBoot.team();
                CoreBuild core = team.core();
                core.items.clear();
                Res out = a.model.sites[i].delivers();
                Item item = content.item(out.id);
                if (l.press != null) MindustryAdapter.placeNow(MindustryAdapter.pressPlan(l.press[0], l.press[1]), team);
                List<BuildPlan> belts = MindustryAdapter.beltPlans(l, 0, l.slots.get(0).beltsNeeded());
                // downstream first, like the real build order
                for (BuildPlan p : belts) MindustryAdapter.placeNow(p, team);
                MindustryAdapter.placeNow(MindustryAdapter.drillPlan(l.slots.get(0).bx(), l.slots.get(0).by(), !a.model.sites[i].mechOk), team);
                int first = -1, total = 0, at60 = 0;
                int ticks = 60 * 150;
                for (int t = 0; t < ticks; t++) {
                    logic.update();
                    int now = core.items.get(item);
                    if (first < 0 && now > 0) first = t;
                    if (t == 60 * 60) at60 = now;
                    total = now;
                }
                double steady = (total - at60) / 90.0;                 // items/s over the last 90 s
                double model = a.model.sites[i].output(1, 0);
                double lat = steady > 0 ? 150 - total / steady : Double.NaN;
                System.out.printf(Locale.ROOT, "%-22s %4d %-9s %6d %6d | %8.1fs %9.4f %8.4f | %7.1fs%n", map, i, out, l.trunkLength, l.slots.get(0).beltsNeeded(),
                        first / 60.0, steady, model, lat);
                if (steady > 0) { double x = l.slots.get(0).beltsNeeded(); sx += x; sy += lat; sxx += x * x; sxy += x * lat; n++; }
            }
        }
        double b = (n * sxy - sx * sy) / (n * sxx - sx * sx), a0 = (sy - b * sx) / n;
        System.out.printf(Locale.ROOT, "fit: latency = %.2f s + %.3f s per belt tile (n=%d)%n", a0, b, n);
    }
}
