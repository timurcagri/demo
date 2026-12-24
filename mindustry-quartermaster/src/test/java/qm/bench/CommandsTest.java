package qm.bench;

import mindustry.*;
import mindustry.content.*;
import mindustry.game.*;
import org.junit.jupiter.api.*;
import qm.game.*;

import static org.junit.jupiter.api.Assertions.*;

/** What players type, on the panel's behalf or their own. */
class CommandsTest{
    private interface Body{
        void run(Agent a, Commands c, int x, int y);
    }

    /** Runs commands in a game with a stopped agent; x and y are the position of the core. */
    private static void with(Body body) throws Throwable{
        Engine.run(() -> {
            Engine.Match m = new Engine.Match("serpulo/frozenForest", 0);
            try{
                m.agent().stop();
                body.run(m.agent(), new Commands(m.agents), Engine.Match.core().tile.x, Engine.Match.core().tile.y);
            }finally{
                m.close();
            }
        });
    }

    private static String run(Commands c, String text){
        return c.run(Team.sharded, null, text);
    }

    private static void assertContains(String part, String text){
        assertTrue(text.contains(part), text);
    }

    @Test
    void changesTheArea() throws Throwable{
        with((a, c, x, y) -> {
            assertContains("Mark an area", run(c, "start"));
            assertContains(" 441 tiles", run(c, "zone radius 10"));
            assertContains(" 431 tiles", run(c, "zone remove " + (x + 1) + " " + (y + 1) + " " + (x + 10) + " " + (y + 1)));
            assertFalse(a.zone.get(x + 5, y + 1));
            assertContains("stays the same", run(c, "zone remove " + (x + 1) + " " + (y + 1) + " " + (x + 10) + " " + (y + 1)));
            assertContains(" 441 tiles", run(c, "zone add " + (x + 10) + " " + (y + 1) + " " + (x + 1) + " " + (y + 1)));
            assertContains("add the coordinates", run(c, "zone add"));
            assertContains("two numbers", run(c, "zone add 5"));
            assertContains("Please give", run(c, "zone radius many"));
            assertContains(" 0 tiles", run(c, "zone clear"));
        });
    }

    @Test
    void takesDemands() throws Throwable{
        with((a, c, x, y) -> {
            Vars.world.tile(x + 8, y).setNet(Blocks.duo, Team.sharded, 0);
            Vars.world.tile(x + 10, y).setNet(Blocks.duo, Team.sharded, 0);
            assertContains("2 buildings", run(c, "demand graphite " + (x + 7) + " " + y + " " + (x + 11) + " " + y));
            assertEquals(2, a.customers.size());
            assertContains("does not take", run(c, "demand titanium " + (x + 8) + " " + y));
            run(c, "demand sand " + x + " " + (y + 9) + " rate 1.5 priority 3");
            Customer sand = a.customers.get(2);
            assertEquals(Items.sand, sand.item);
            assertEquals(1.5, sand.rate);
            assertEquals(3, sand.weight);
            run(c, "demand sand " + x + " " + (y + 9) + " rate 2");
            assertEquals(3, a.customers.size(), "the same demand again");
            assertEquals(2, sand.rate);
            assertContains("no item", run(c, "demand gold 1 1"));
            assertContains("rate has to be", run(c, "demand sand 1 1 rate -1"));
            assertContains("What does 'speed' mean", run(c, "demand sand 1 1 speed 3"));
            assertContains("1 demand withdrawn", run(c, "undemand sand 0 0 1000 1000"));
            assertContains("2 demands withdrawn", run(c, "undemand all"));
            assertTrue(a.customers.isEmpty());
        });
    }

    @Test
    void takesPricesAndReserves() throws Throwable{
        with((a, c, x, y) -> {
            assertContains("worth 4.5", run(c, "price titanium 4.5"));
            assertEquals(4.5, a.fixedPrices[Items.titanium.id]);
            assertTrue(Double.isNaN(a.fixedPrices[Items.copper.id]));
            assertContains("usual price", run(c, "price titanium auto"));
            assertTrue(Double.isNaN(a.fixedPrices[Items.titanium.id]));
            run(c, "reserve copper 250");
            assertEquals(250, a.reserve[Items.copper.id]);
            assertContains("not possible", run(c, "reserve copper -5"));
        });
    }

    @Test
    void answersNonsense() throws Throwable{
        with((a, c, x, y) -> {
            assertContains("no command 'dance'", run(c, "dance"));
            assertEquals(Commands.HELP, run(c, "help"));
            assertContains("Mark an area", run(c, ""));
            assertContains("not pointing", run(c, "done"));
        });
    }
}
