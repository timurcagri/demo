package econ.mod;

import arc.ApplicationListener;
import arc.Core;
import arc.Events;
import arc.scene.ui.layout.Table;
import arc.scene.event.Touchable;
import arc.util.Log;
import arc.util.ScreenUtils;
import arc.util.Time;
import econ.model.Res;
import mindustry.game.EventType.ClientLoadEvent;
import mindustry.game.EventType.Trigger;
import mindustry.game.Rules;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.maps.Map;
import mindustry.ui.Styles;

import java.io.OutputStream;
import java.util.Locale;

import static mindustry.Vars.*;

/**
 * Plays the full-economy agent inside the real Mindustry desktop client and records what the client draws.
 * Inert unless {@code -Decon.autoplay=<map>} is set (for example {@code serpulo/frontier}); the mod is otherwise untouched.
 *
 * <p>The simulation is stepped by a fixed number of ticks per rendered frame instead of by wall-clock time, so the
 * footage does not depend on how fast the (software) renderer is: {@code econ.busy} ticks per frame while the builder
 * is constructing, {@code econ.move} while it is flying to a site, {@code econ.idle} while the agent waits for
 * resources. Every frame is read back from the GL back buffer and piped to ffmpeg.
 *
 * <p>Properties: {@code econ.seconds} (game seconds to record), {@code econ.out} (mp4), {@code econ.fps},
 * {@code econ.busy}, {@code econ.move}, {@code econ.idle}, {@code econ.loadout} (mid|cold), {@code econ.width/height}.
 */
final class AutoPlay implements ApplicationListener {
    static void install() {
        if (System.getProperty("econ.autoplay") == null) return;
        Events.on(ClientLoadEvent.class, e -> Core.app.addListener(new AutoPlay()));
    }

    private static int prop(String k, int d) { return Integer.getInteger(k, d); }

    private final String mapName = System.getProperty("econ.autoplay");
    private final double seconds = Double.parseDouble(System.getProperty("econ.seconds", "600"));
    private final String out = System.getProperty("econ.out", "econ-ingame.mp4");
    private final int fps = prop("econ.fps", 30), busyTicks = prop("econ.busy", 6), moveTicks = prop("econ.move", 30),
            idleTicks = prop("econ.idle", 300), width = prop("econ.width", 1280), height = prop("econ.height", 720);
    private final String loadout = System.getProperty("econ.loadout", "mid");
    private final float zoomBuild = Float.parseFloat(System.getProperty("econ.zoom", "2.5"));

    private int stage, warm;
    private LiveAgent agent;
    private Process ffmpeg;
    private OutputStream pipe;
    private long ticks;
    private int frames, calm = 100000;
    private float camX, camY, camScale = 1;
    private boolean camInit;
    private String hud = "";
    private int lastEvents;
    private long wall0;

    private Team team() { return Team.sharded; }

    @Override public void update() {
        try {
            switch (stage) {
                case 0 -> {
                    if (++warm > 120 && state.isMenu()) load();
                }
                case 1 -> {
                    if (++warm > 60 && state.isGame() && team().core() != null) begin();
                }
                case 2 -> run();
                default -> {}
            }
        } catch (Throwable t) {
            Log.err("autoplay failed", t);
            System.exit(2);
        }
    }

    private void load() {
        Core.graphics.setWindowSize(width, height);
        Core.graphics.setWindowPosition(0, 0);
        Core.settings.put("hints", false);
        Map map = maps.loadInternalMap(mapName);
        Rules rules = map.rules();
        peaceful(rules);
        control.playMap(map, rules);
        Log.info("autoplay: loading @", mapName);
        stage = 1;
        warm = 0;
    }

    /** The same rules the headless harness uses, so the footage is the run that was benchmarked. */
    private static void peaceful(Rules r) {
        r.waves = false; r.waveTimer = false; r.canGameOver = false; r.limitMapArea = false;
        r.infiniteResources = false; r.fog = false; r.staticFog = false; r.attackMode = false;
    }

    private void begin() throws Exception {
        peaceful(state.rules);
        Time.setDeltaProvider(() -> 1f);                       // one tick per logic.update(), like the headless harness
        renderer.minZoom = 0.25f; renderer.minZoomInGame = 0.25f; renderer.maxZoom = 8f; renderer.maxZoomInGame = 8f;
        state.rules.objectives.clear();                         // the map's own tutorial objectives and markers are not part of this run
        state.rules.objectiveFlags.clear();
        state.markers.clear();
        var core = team().core();
        core.items.clear();
        int[] start = EngineFull.loadout(loadout);
        for (Res r : Res.values()) if (content.item(r.id) != null && start[r.ordinal()] > 0) core.items.add(content.item(r.id), start[r.ordinal()]);
        camX = core.x; camY = core.y;

        // Planning is charged zero game time (Latency.NONE, like the headless benchmark): the footage is a time-lapse, so a worker
        // thread's wall-clock latency would be inflated to many game seconds, whereas at 1x a 50 ms plan is about 3 ticks.
        final double horizon = Double.parseDouble(System.getProperty("econ.horizon", "4200"));
        agent = new LiveAgent(team(), LiveAgent.DEFAULT_WANTED, 900).full(true).anytime(50, 2000)
                .latency(EngineAgent.Latency.NONE)
                .configure(new econ.plan.Planner.Config(0, 0, 32, true, 400), now -> horizon);
        agent.start();
        Events.run(Trigger.update, () -> { if (agent != null && state.isPlaying()) { ticks++; agent.update(Time.delta); } });   // counts every game tick, including the one the client runs itself each frame
        Events.run(Trigger.preDraw, () -> { if (camInit) Core.camera.position.set(camX, camY); });

        Table t = new Table();
        t.setFillParent(true);
        t.touchable = Touchable.disabled;
        t.bottom().left().table(Styles.black6, c -> c.add("").update(l -> l.setText(hud)).style(Styles.outlineLabel).pad(8f)).left().pad(10f);
        ui.hudGroup.addChild(t);

        int w = Core.graphics.getWidth(), h = Core.graphics.getHeight();
        Log.info("autoplay: recording @x@ to @", w, h, out);
        ffmpeg = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgba", "-s", w + "x" + h,
                "-r", String.valueOf(fps), "-i", "-", "-c:v", "libx264", "-preset", "medium", "-crf", "28", "-pix_fmt", "yuv420p",
                "-movflags", "+faststart", out).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        pipe = ffmpeg.getOutputStream();
        wall0 = System.nanoTime();
        stage = 2;
    }

    private void run() throws Exception {
        // 1. the frame the client just drew (this listener runs after the renderer, before the buffer swap)
        if (frames > 2) pipe.write(ScreenUtils.getFrameBufferPixels(true));
        frames++;

        double now = ticks / 60.0;
        if (now >= seconds) { finish(); return; }

        // 2. what is the builder doing? decides how many ticks this video frame covers
        Unit builder = null;
        for (Unit u : Groups.unit) if (u.team == team() && u.controller() instanceof mindustry.ai.types.BuilderAI) { builder = u; break; }
        boolean constructing = builder != null && builder.activelyBuilding();
        boolean moving = builder != null && builder.isBuilding();
        String flight = agent.flight();
        if (flight.isEmpty()) flightTicks = 0; else flightTicks += lastStep;
        boolean building = !flight.isEmpty() && flightTicks < 900;     // a build is in flight (but not a stalled one for more than 15 s)
        if (constructing || building) calm = 0; else calm += lastStep;
        int step = (constructing || building || calm < 180 || now < 20) ? busyTicks : moving ? moveTicks : idleTicks;
        lastStep = step;

        // 3. camera: follow the builder while it works, otherwise show the whole base
        float tx, ty, ts;
        if (step != idleTicks) {
            var c = team().core();
            boolean coreUp = flight.startsWith("COREUP") && c != null;
            tx = coreUp ? c.x : builder != null ? builder.x : c != null ? c.x : camX;
            ty = coreUp ? c.y : builder != null ? builder.y : c != null ? c.y : camY;
            ts = coreUp ? zoomBuild * 0.7f : zoomBuild;
        } else { float[] box = baseBox(); tx = box[0]; ty = box[1]; ts = box[2]; }
        if (!camInit) { camX = tx; camY = ty; camInit = true; camScale = ts; }
        camX += (tx - camX) * 0.25f; camY += (ty - camY) * 0.25f; camScale += (ts - camScale) * 0.08f;
        renderer.setScale(camScale);

        // 4. advance the game
        for (int i = 0; i < step; i++) {
            logic.update();
            if (step > busyTicks && !agent.flight().isEmpty()) break;       // a build just went in flight: end this frame here so the next one shows it at slow speed
        }

        var core = team().core();
        double speed = (step + 1) * fps / 60.0;
        hud = String.format(Locale.ROOT, "Economy agent (econ full)\nt = %d s   core: %s   game speed x%.1f\n%s   |   builds %d",
                (int) (ticks / 60.0), core == null ? "-" : core.block.localizedName.replace("Core: ", ""), speed,
                agent.flight().isEmpty() ? "waiting for resources" : "building " + agent.flight(), agent.builds());
        var ev = agent.events();
        if (ev.size() > lastEvents) { for (int i = lastEvents; i < ev.size(); i++) Log.info("autoplay event: @", ev.get(i)); lastEvents = ev.size(); }
        if (frames % 150 == 0) Log.info("autoplay: t=@ s frames=@ wall=@ s step=@ x@", (int) (ticks / 60.0), frames, (System.nanoTime() - wall0) / 1_000_000_000L, step, String.format("%.1f", speed));
    }

    private int lastStep = 4, flightTicks;

    /** Centre and zoom that fit every building of the team (clamped by the renderer's zoom limits). */
    private float[] baseBox() {
        float x0 = 1e9f, y0 = 1e9f, x1 = -1e9f, y1 = -1e9f;
        for (var b : Groups.build) {
            if (b.team != team() || b.block.name.startsWith("world-")) continue;     // map-scripting blocks parked in a corner are not part of the base
            x0 = Math.min(x0, b.x); x1 = Math.max(x1, b.x); y0 = Math.min(y0, b.y); y1 = Math.max(y1, b.y);
        }
        if (x1 < x0) return new float[]{camX, camY, 1.5f};
        float bw = x1 - x0 + 16 * tilesize, bh = y1 - y0 + 16 * tilesize;
        float fit = Math.min(Core.graphics.getWidth() / bw, Core.graphics.getHeight() / bh);   // screen px per world unit
        return new float[]{(x0 + x1) / 2f, (y0 + y1) / 2f, Math.max(0.25f, fit * 0.95f)};
    }

    private void finish() throws Exception {
        pipe.close();
        int rc = ffmpeg.waitFor();
        var core = team().core();
        Log.info("autoplay: done. ffmpeg exit @, @ frames, @ game s in @ wall s", rc, frames, (int) (ticks / 60.0), (System.nanoTime() - wall0) / 1_000_000_000L);
        if (core != null) {
            StringBuilder sb = new StringBuilder("autoplay: core ").append(core.block.name);
            for (Res r : Res.values()) if (content.item(r.id) != null) sb.append(' ').append(r.name().toLowerCase(Locale.ROOT)).append('=').append(core.items.get(content.item(r.id)));
            Log.info(sb.toString());
        }
        if (core != null) {
            double[] w = econ.plan.Model.effortWeights();
            double v = 0;
            for (Res r : Res.values()) { var it = content.item(r.id); if (it != null) v += w[r.ordinal()] * core.items.get(it); }
            Log.info("autoplay: final stock value @", (int) v);
        }
        Log.info(agent.status());
        for (String e : agent.events()) Log.info("autoplay event: @", e);
        System.exit(0);
    }
}
