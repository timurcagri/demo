package qm.bench;

import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

/** Situations that have revealed mistakes before: map and number of the scene. */
class OldScenesTest{
    @ParameterizedTest
    @CsvSource({
        "serpulo/planetaryTerminal, 22001", "serpulo/fallenVessel, 24005", "serpulo/littoralShipyard, 24003", "serpulo/stainedMountains, 25002",
        "serpulo/geothermalStronghold, 28005", "default/passage, 46000", "serpulo/mycelialBastion, 45012", "default/veins, 5001",
        "serpulo/extractionOutpost, 62021", "serpulo/saltFlats, 64000", "serpulo/mycelialBastion, 65015", "serpulo/fungalPass, 67008", "serpulo/taintedWoods, 67006",
        "default/archipelago, 1000", "default/labyrinth, 7076", "serpulo/frozenForest, 4000", "serpulo/ruinousShores, 6000",
        "serpulo/groundZero, 81016", "default/moltenLake, 84027", "serpulo/sunkenPier, 86051", "serpulo/taintedWoods, 87011", "serpulo/mycelialBastion, 105012"
    })
    void doNotFailAgain(String map, int scene) throws Throwable{
        Engine.scenes(map, scene / 1000, scene, 1000, false);
    }

    @ParameterizedTest
    @CsvSource({"default/veins, 122006"})
    void doNotFailAgainWithLittleTechnology(String map, int scene) throws Throwable{
        Engine.scenes(map, scene / 1000, scene, 1000, true);
    }
}
