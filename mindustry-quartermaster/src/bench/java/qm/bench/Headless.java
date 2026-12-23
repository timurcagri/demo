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

    public static void run(Body body){
        Log.useColors = false;
        Log.level = Log.LogLevel.warn;
        Throwable[] error = {null};
        boolean[] done = {false};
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
                try{
                    Time.setDeltaProvider(() -> 1f);
                    body.run();
                }catch(Throwable t){
                    error[0] = t;
                }
                done[0] = true;
                Core.app.exit();
            }
        };
        new HeadlessApplication(app, t -> {
            error[0] = t;
            done[0] = true;
        });
        try{
            while(!done[0]) Thread.sleep(5);
        }catch(InterruptedException ignored){
        }
        data.deleteDirectory();
        System.out.flush();
        if(error[0] != null){
            error[0].printStackTrace();
            System.exit(1);
        }
        System.exit(0);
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
