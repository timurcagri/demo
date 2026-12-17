package econ.mod;

import arc.ApplicationCore;
import arc.Core;
import arc.backend.headless.HeadlessApplication;
import arc.files.Fi;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;
import mindustry.core.FileTree;
import mindustry.core.GameState.State;
import mindustry.core.Logic;
import mindustry.core.NetServer;
import mindustry.core.World;
import mindustry.game.Team;
import mindustry.maps.Map;
import mindustry.mod.Mod;
import mindustry.net.Net;

import static mindustry.Vars.*;

/**
 * Boots the real Mindustry engine without a window, the same way the game's own unit tests do, and lets the
 * caller step it as fast as the CPU allows. Everything the agent sees here is the genuine game: real drills,
 * real conveyors, real builder units, real build costs.
 */
public final class EngineBoot {
    private EngineBoot() {}

    private static boolean started;

    public static synchronized void start() {
        if (started) return;
        started = true;
        try {
            boolean[] ready = {false};
            Throwable[] failure = {null};
            Log.useColors = false;
            Log.level = Log.LogLevel.warn;

            ApplicationCore core = new ApplicationCore() {
                @Override public void setup() {
                    Core.settings.setDataDirectory(new Fi("engine-data"));
                    headless = true;
                    net = new Net(null);
                    tree = new FileTree();
                    Vars.init();
                    world = new World() {
                        @Override public float getDarkness(int x, int y) { return 0; }
                    };
                    content.createBaseContent();
                    mods.loadScripts();
                    content.createModContent();
                    add(logic = new Logic());
                    add(netServer = new NetServer());
                    content.init();
                    mods.eachClass(Mod::init);
                }

                @Override public void init() {
                    super.init();
                    ready[0] = true;
                    Thread.currentThread().interrupt();     // stop the app loop; we drive the game by hand
                }
            };
            new HeadlessApplication(core, t -> failure[0] = t);
            while (!ready[0]) {
                if (failure[0] != null) throw new RuntimeException(failure[0]);
                Thread.sleep(10);
            }
        } catch (Throwable t) {
            throw new RuntimeException("engine boot failed", t);
        }
        Time.setDeltaProvider(() -> 1f);
    }

    /** Loads a bundled map such as {@code serpulo/groundZero} and starts playing it with peaceful rules. */
    public static Map loadMap(String name) {
        start();
        Map map = maps.loadInternalMap(name);
        logic.reset();
        world.loadMap(map);
        state.set(State.playing);
        state.rules.waves = false;
        state.rules.waveTimer = false;
        state.rules.canGameOver = false;
        state.rules.limitMapArea = false;
        state.rules.infiniteResources = false;
        state.rules.fog = false;
        state.rules.attackMode = false;
        return map;
    }

    /** Advances the game by {@code ticks} ticks (60 per game second). */
    public static void step(int ticks) {
        for (int i = 0; i < ticks; i++) logic.update();
    }

    public static Team team() { return Team.sharded; }
}
