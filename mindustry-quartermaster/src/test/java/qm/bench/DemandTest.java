package qm.bench;

import arc.files.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.io.*;
import org.junit.jupiter.api.*;
import qm.game.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Short games in which the player wants items at certain places. */
class DemandTest{
    /** One item that has to be made first, one that is dug up, one for an empty tile. */
    @Test
    void suppliesDemands() throws Throwable{
        Engine.play("serpulo/frozenForest", 25, m -> {
            for(String s : new String[]{"graphite@10,-6:0.5", "coal@-9,4:1", "lead@-4,-10:1:tile"}) m.customers.add(s, Engine.Match.core());
            m.agent().changed();
            m.play(240);
            double[] before = m.customers.got();
            m.play(60);
            double[] after = m.customers.got();
            double[] asked = {30, 60, 60};
            for(int i = 0; i < 3; i++) assertTrue(after[i] - before[i] > 0.7 * asked[i], "demand " + i + " got " + (after[i] - before[i]) + " of " + asked[i] + " in the last minute: " + m.customers.report());
            assertFalse(m.customers.report().contains("CONTAMINATED"), m.customers.report());
        });
    }

    /** Nothing can be taken from the core before unloaders are known, so drills along the belts have to do it. */
    @Test
    void suppliesDemandsWithoutUnloaders() throws Throwable{
        Engine.play("serpulo/frozenForest", 25, m -> {
            Engine.only(Blocks.conveyor, Blocks.mechanicalDrill, Blocks.junction);
            for(String s : new String[]{"coal@-9,4:1", "lead@-4,-10:1:tile"}) m.customers.add(s, Engine.Match.core());
            m.agent().changed();
            m.play(150);
            double[] before = m.customers.got();
            m.play(30);
            double[] after = m.customers.got();
            for(int i = 0; i < 2; i++) assertTrue(after[i] - before[i] > 15, "demand " + i + " got " + (after[i] - before[i]) + " in 30 seconds: " + m.customers.report());
            assertFalse(m.customers.report().contains("CONTAMINATED"), m.customers.report());
        });
    }

    @Test
    void goesOnAfterLoading() throws Throwable{
        Engine.play("serpulo/frozenForest", 25, m -> {
            Commands c = new Commands(m.agents);
            m.customers.add("graphite@8,-6:0.5", Engine.Match.core());
            c.run(Team.sharded, null, "price lead 3");
            c.run(Team.sharded, null, "reserve copper 40");
            m.play(100);
            Set<Integer> own = new HashSet<>();
            for(Building b : m.agent().buildings()) own.add(b.pos());
            int area = m.agent().zone.size();

            Fi file = Fi.tempFile("quartermaster");
            SaveIO.write(file);
            SaveIO.load(file);
            file.delete();
            Vars.state.set(GameState.State.playing);

            Agent a = m.agent();
            Set<Integer> now = new HashSet<>();
            for(Building b : a.buildings()) now.add(b.pos());
            assertEquals(own, now);
            assertEquals(area, a.zone.size());
            assertEquals(1, a.customers.size());
            assertEquals(3, a.fixedPrices[Items.lead.id]);
            assertEquals(40, a.reserve[Items.copper.id]);
            assertFalse(a.isStopped());
            m.customers.rebind(a);
            m.play(60);
            assertTrue(a.buildings().size() >= own.size(), "had " + own.size() + " buildings, now " + a.buildings().size());
        });
    }
}
