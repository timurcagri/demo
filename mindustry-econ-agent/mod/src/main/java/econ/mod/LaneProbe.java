package econ.mod;

import econ.layout.Grid;
import econ.layout.SiteLayout;
import econ.model.Res;
import econ.plan.Model;
import mindustry.content.Blocks;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.util.List;
import java.util.Locale;

import static mindustry.Vars.*;

/**
 * Builds every planned lane of a map in the real engine, one lane at a time, fully equipped, and compares the
 * steady delivery rate with the model's. Finds lanes the layout validator accepts but the game does not deliver.
 */
public final class LaneProbe {
    public static void main(String[] args) {
        String map = args.length > 0 ? args[0] : "serpulo/facility32m";
        boolean reserve = args.length > 1 && args[1].equals("reserve");
        EngineBoot.loadMap(map);
        double[] w = Model.effortWeights();
        Grid g = MindustryAdapter.readGrid(Team.sharded);
        if (reserve) EngineAgent.reserveTemplate(g, Team.sharded, true);
        List<SiteLayout> layouts = EngineAgent.planLayouts(g, LiveAgent.DEFAULT_WANTED, 10, w, true);
        System.out.printf("%-4s %-9s %6s %6s | %9s %9s | %s%n", "site", "item", "slots", "belts", "engine/s", "model/s", "note");
        for (int i = 0; i < layouts.size(); i++) {
            EngineBoot.loadMap(map);
            CoreBuild core = Team.sharded.core();
            core.items.clear();
            SiteLayout l = layouts.get(i);
            // the model of this lane alone: pneumatic drills everywhere (tier-3 ore) or mechanical
            var site = l.toSite(10);
            for (BuildPlan p : MindustryAdapter.beltPlans(l, 0, l.slots.get(l.slots.size() - 1).beltsNeeded())) MindustryAdapter.placeNow(p, Team.sharded);
            if (l.press != null) MindustryAdapter.placeNow(MindustryAdapter.pressPlan(l.press[0], l.press[1]), Team.sharded);
            for (SiteLayout.Slot s : l.slots) MindustryAdapter.placeNow(MindustryAdapter.drillPlan(s.bx(), s.by(), !site.mechOk), Team.sharded);
            Item item = content.item(site.delivers().id);
            int ticks = 60 * 400, at200 = 0, total = 0;
            for (int t = 0; t < ticks; t++) { logic.update(); if (t == 60 * 200) at200 = core.items.get(item); total = core.items.get(item); }
            double engine = (total - at200) / 200.0;
            double model = site.output(site.slots(), 0);
            String note = engine < 0.5 * model ? "<<< NOT DELIVERING" : engine < 0.9 * model ? "low" : "";
            System.out.printf(Locale.ROOT, "%-4d %-9s %6d %6d | %9.3f %9.3f | %s%n", i, l.item.id, l.slots.size(), l.belts.size(), engine, model, note);
        }
    }
}
