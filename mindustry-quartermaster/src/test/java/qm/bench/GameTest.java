package qm.bench;

import mindustry.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.world.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;
import qm.game.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Short games in the original engine, from marking the area to what arrives in the core. */
class GameTest{
    private static void assertInside(Agent a){
        for(Building b : a.buildings()){
            int o = (b.block.size - 1) / 2;
            for(int y = 0; y < b.block.size; y++) for(int x = 0; x < b.block.size; x++) assertTrue(a.zone.get(b.tile.x - o + x, b.tile.y - o + y), b + " is outside of the area");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"serpulo/frozenForest", "default/veins"})
    void growsAnEconomyWithinTheArea(String map) throws Throwable{
        Engine.play(map, 25, m -> {
            double before = Engine.Match.worth();
            m.play(150);
            assertInside(m.agent());
            double income = m.income();
            assertTrue(m.agent().buildings().size() > 30, m.agent().buildings().size() + " buildings");
            assertTrue(income > 4, income + " items per second");
            assertTrue(Engine.Match.worth() > before + 100, "only " + Engine.Match.worth() + " after " + before);
        });
    }

    @Test
    void buildsNothingWithoutAnAreaOrWhenStopped() throws Throwable{
        Engine.play("serpulo/frozenForest", 0, m -> {
            m.play(20);
            assertEquals(0, m.agent().buildings().size());
            Commands c = new Commands(m.agents);
            m.agent().stop();
            c.run(Team.sharded, null, "zone radius 15");
            m.play(20);
            assertEquals(0, m.agent().buildings().size(), "it has not been started");
            assertNotNull(m.agent().plan(), "but it should think ahead");
            assertFalse(m.agent().upcoming(10).isEmpty(), "and show what it is going to do");
            c.run(Team.sharded, null, "start");
            m.play(20);
            assertTrue(m.agent().buildings().size() > 0);
        });
    }

    /** At the beginning of a campaign there are belts and drills, but no junctions, bridges, sorters or factories. */
    @Test
    void managesWithLittleTechnology() throws Throwable{
        Engine.play("serpulo/frozenForest", 25, m -> {
            Engine.only(Blocks.conveyor, Blocks.mechanicalDrill);
            m.play(60);
            Set<Block> used = new HashSet<>();
            for(Building b : m.agent().buildings()) used.add(b.block);
            assertEquals(Set.of(Blocks.conveyor, Blocks.mechanicalDrill), used);
            assertTrue(m.income() > 1, m.income() + " items per second");
            //something is discovered in the middle of the game
            Engine.only(Blocks.conveyor, Blocks.mechanicalDrill, Blocks.junction, Blocks.underflowGate, Blocks.graphitePress);
            m.play(120);
            assertTrue(m.agent().buildings().stream().anyMatch(b -> b.block == Blocks.graphitePress), "no use for the press");
        });
    }

    @Test
    void minesByHandWithoutAnyTechnology() throws Throwable{
        Engine.play("serpulo/frozenForest", 25, m -> {
            Engine.only();
            double before = Engine.Match.worth();
            m.play(40);
            assertEquals(0, m.agent().buildings().size());
            assertTrue(Engine.Match.worth() > before + 60, "only " + Engine.Match.worth() + " after " + before);
        });
    }

    @Test
    void recoversFromDamage() throws Throwable{
        Engine.play("serpulo/frozenForest", 25, m -> {
            m.play(120);
            List<Building> own = m.agent().buildings();
            int before = own.size();
            double income = m.income();
            own.sort(Comparator.comparingInt(Building::pos));
            Collections.shuffle(own, new Random(1));
            for(Building b : own.subList(0, before / 3)) b.kill();
            m.agent().drone().unit().kill();
            m.play(2);
            assertTrue(m.income() < income * 0.8, "the damage does not matter: " + income + " items per second before, " + m.income() + " after");
            m.play(88);
            assertTrue(m.income() > income * 0.95, "had " + income + " items per second, now " + m.income());
            assertInside(m.agent());
        });
    }

    /** Buildings of the player are never touched, even if they stand where the agent wants to build. */
    @Test
    void respectsWhatThePlayerBuilds() throws Throwable{
        Engine.play("serpulo/frozenForest", 25, m -> {
            m.play(5);
            List<Building> walls = new ArrayList<>();
            for(Agent.Task t : m.agent().queue()){
                for(var p : t.works.missing(t.step)){
                    Tile at = t.works.origin(p);
                    if(at.build != null || walls.size() == 12) continue;
                    at.setNet(Blocks.copperWall, Team.sharded, 0);
                    walls.add(at.build);
                }
            }
            assertEquals(12, walls.size());
            m.play(100);
            for(Building b : walls) assertTrue(b.isValid(), b + " is gone");
            assertTrue(m.agent().buildings().size() > 20);
        });
    }

    @Test
    void obeysWhenTheAreaShrinks() throws Throwable{
        Engine.play("default/veins", 25, m -> {
            m.play(10);
            Set<Integer> old = new HashSet<>();
            for(Building b : m.agent().buildings()) old.add(b.pos());
            Agent a = m.agent();
            int x = Engine.Match.core().tile.x;
            assertTrue(a.upcoming(1000).stream().anyMatch(o -> o.x <= x - 4), "it does not want to build there anyway");
            a.zone.rect(0, 0, x - 4, Vars.world.height(), false);
            a.changed();
            m.play(60);
            int added = 0;
            for(Building b : a.buildings()){
                if(old.contains(b.pos())) continue;
                added++;
                assertTrue(a.zone.get(b.tile.x, b.tile.y), b + " has been built outside of the area");
            }
            assertTrue(added > 0);
        });
    }
}
