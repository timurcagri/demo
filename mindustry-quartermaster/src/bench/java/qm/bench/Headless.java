package qm.bench;

import arc.*;
import arc.backend.headless.*;
import arc.files.*;
import arc.math.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.core.GameState.*;
import mindustry.game.*;
import mindustry.maps.*;
import mindustry.net.Net;
import mindustry.ui.*;

import java.util.concurrent.*;
import java.util.function.*;

import static mindustry.Vars.*;

/**
 * Runs the original game engine without a window, as fast as the machine allows, and with a fixed time step. Everything that is
 * measured by the benchmarks and tests happens in here, not in a re-implementation of the game.
 */
public final class Headless{
    private Headless(){}

    public interface Body{
        void run() throws Throwable;
    }

    /** Runs something in the engine and ends the process afterwards. */
    public static void run(Body body){
        Throwable[] error = {null};
        CountDownLatch done = new CountDownLatch(1);
        start(body, t -> {
            error[0] = t;
            done.countDown();
        });
        try{
            done.await();
        }catch(InterruptedException ignored){
        }
        System.out.flush();
        if(error[0] != null){
            error[0].printStackTrace();
            System.exit(1);
        }
        System.exit(0);
    }

    /**
     * Starts the engine on a thread of its own, and runs something there as soon as everything has been loaded.
     *
     * @param end is told when that is done or has failed; it gets the reason for the latter, else null
     */
    public static void start(Body body, Consumer<Throwable> end){
        Log.useColors = false;
        Log.level = Log.LogLevel.warn;
        Fi data = Fi.tempDirectory("quartermaster");

        ApplicationCore app = new ApplicationCore(){
            @Override
            public void setup(){
                Core.settings.setDataDirectory(data);
                headless = true;
                Vars.net = new Net(null);
                tree = new FileTree();
                Vars.init();
                UI.loadColors();
                content.createBaseContent();
                add(logic = new Logic());
                add(netServer = new NetServer());
                content.init();
            }

            @Override
            public void init(){
                super.init();
                Throwable error = null;
                try{
                    Time.setDeltaProvider(() -> 1f);
                    body.run();
                }catch(Throwable t){
                    error = t;
                }
                Core.app.exit();
                data.deleteDirectory();
                end.accept(error);
            }
        };
        new HeadlessApplication(app, end::accept);
    }

    /**
     * Loads a map that ships with the game, with survival rules but without enemies, so that runs measure the economy only.
     * Many maps scatter their ore randomly while loading; the seed makes that repeatable.
     */
    public static void loadMap(String name, long seed){
        logic.reset();
        Mathf.rand.setSeed(seed);
        Map map = maps.loadInternalMap(name);
        Rules rules = map.applyRules(Gamemode.survival);
        world.loadMap(map, rules);
        peaceful(rules);
    }

    /** Starts the match on the currently loaded world. */
    static void peaceful(Rules rules){
        state.rules = rules;
        rules.canGameOver = false;
        rules.waves = false;
        rules.waveTimer = false;
        rules.attackMode = false;
        for(var t : state.teams.active){
            rules.teams.get(t.team).buildAi = false;
            rules.teams.get(t.team).rtsAi = false;
        }
        state.set(State.playing);
        logic.play();
    }

    public static void tick(){
        logic.update();
    }
}
