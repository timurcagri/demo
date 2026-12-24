package qm.bench;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Random situations: demands come and go, the area changes, the player builds in the middle of everything, and plans are only
 * carried out in part. Whatever happens, everything that has been built has to work as planned: no belt that is made for one item
 * may get another one, nobody may get what they have not asked for, and every pipe, factory and drill has to be connected.
 */
class ScenesTest{
    @ParameterizedTest
    @ValueSource(strings = {
        "serpulo/frozenForest", "serpulo/ruinousShores", "serpulo/taintedWoods", "serpulo/fungalPass", "serpulo/planetaryTerminal", "serpulo/stainedMountains",
        "default/veins", "default/archipelago", "default/labyrinth", "default/passage"
    })
    void whatIsBuiltWorksAsPlanned(String map) throws Throwable{
        Engine.run(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            try{
                Stress s = new Stress(pool, -1, 0);
                s.run(map, 1, 6, Long.MAX_VALUE);
                assertTrue(s.plans >= 6, "only " + s.plans + " plans");
                assertEquals(0, s.bad, () -> s.bad + " of " + s.plans + " plans have mistakes, for example\n" + s.example);
            }finally{
                pool.shutdownNow();
            }
        });
    }

    /** Situations that have revealed mistakes before: map and number of the scene. */
    @ParameterizedTest
    @CsvSource({
        "serpulo/planetaryTerminal, 22001", "serpulo/fallenVessel, 24005", "serpulo/littoralShipyard, 24003", "serpulo/stainedMountains, 25002",
        "serpulo/geothermalStronghold, 28005", "default/passage, 46000", "serpulo/mycelialBastion, 45012", "default/veins, 5001",
        "serpulo/extractionOutpost, 62021", "serpulo/saltFlats, 64000", "serpulo/mycelialBastion, 65015", "serpulo/fungalPass, 67008", "serpulo/taintedWoods, 67006",
        "default/archipelago, 1000", "default/labyrinth, 7076", "serpulo/frozenForest, 4000", "serpulo/ruinousShores, 6000",
        "serpulo/groundZero, 81016", "default/moltenLake, 84027", "serpulo/sunkenPier, 86051", "serpulo/taintedWoods, 87011", "serpulo/mycelialBastion, 105012"
    })
    void oldMistakesDoNotComeBack(String map, int scene) throws Throwable{
        Engine.run(() -> {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            try{
                Stress s = new Stress(pool, scene, -1);
                s.run(map, scene / 1000, 1000, Long.MAX_VALUE);
                assertTrue(s.plans > 0);
                assertEquals(0, s.bad, () -> s.example);
            }finally{
                pool.shutdownNow();
            }
        });
    }
}
