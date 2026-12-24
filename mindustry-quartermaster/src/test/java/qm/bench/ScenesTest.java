package qm.bench;

import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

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
        Engine.scenes(map, 1, -1, 6, false);
    }

    /** In a campaign any of the blocks may be missing, junctions and belts included. */
    @ParameterizedTest
    @ValueSource(strings = {"serpulo/frozenForest", "serpulo/ruinousShores", "default/veins", "default/fortress"})
    void worksWithWhateverIsResearched(String map) throws Throwable{
        Engine.scenes(map, 2, -1, 12, true);
    }
}
