package econ.mod;

import arc.Events;
import arc.util.CommandHandler;
import arc.util.Log;
import arc.util.Time;
import econ.model.Res;
import mindustry.game.EventType.Trigger;
import mindustry.game.EventType.WorldLoadEvent;
import mindustry.game.Team;
import mindustry.gen.Player;
import mindustry.mod.Mod;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static mindustry.Vars.state;

/**
 * Mindustry entry point. The agent never starts by itself: {@code econ on} (server console or chat) starts it
 * for the caller's team ({@code econ full}: with the full action set), {@code econ off} stops it, {@code econ status} reports.
 */
public class EconMod extends Mod {
    private LiveAgent agent;

    public EconMod() {
        AutoPlay.install();                                   // inert unless -Decon.autoplay=<map> is set (used to record footage)
        Events.on(WorldLoadEvent.class, e -> stop());
        Events.run(Trigger.update, () -> {
            if (agent != null && state.isPlaying()) agent.update(Time.delta);
        });
    }

    private void stop() {
        if (agent != null) agent.stop();
        agent = null;
    }

    /** A variadic command parameter arrives as one string; split everything on whitespace. */
    private static String[] flatten(String[] args) {
        String joined = String.join(" ", args).trim();
        return joined.isEmpty() ? new String[0] : joined.split("\\s+");
    }

    private String handle(String[] args, Team team) {
        String cmd = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (cmd) {
            case "on", "full" -> {
                if (!state.isGame()) return "no game running";
                List<Res> wanted = new ArrayList<>();
                for (int i = 1; i < args.length; i++) {
                    try { wanted.add(Res.valueOf(args[i].toUpperCase(Locale.ROOT))); }
                    catch (IllegalArgumentException ex) { return "unknown resource '" + args[i] + "'"; }
                }
                if (wanted.isEmpty()) wanted = LiveAgent.DEFAULT_WANTED;
                stop();
                agent = new LiveAgent(team, wanted, 900);
                // "full": also smelter module, titanium belts and the Foundation upgrade, planned under a 50 ms/decision budget
                if (cmd.equals("full")) agent.full(true).anytime(50, 2000);
                agent.start();
                return agent.status();
            }
            case "off" -> { stop(); return "econ agent stopped"; }
            case "status" -> { return agent == null ? "econ agent: off" : agent.status(); }
            default -> { return "usage: econ [on|full [copper lead sand coal titanium ...] | off | status]"; }
        }
    }

    @Override
    public void registerServerCommands(CommandHandler handler) {
        handler.register("econ", "[action] [items...]", "Autonomous economy agent: on, full, off, status.", args -> {
            Log.info(handle(flatten(args), state.rules.defaultTeam));
        });
    }

    @Override
    public void registerClientCommands(CommandHandler handler) {
        handler.<Player>register("econ", "[action] [items...]", "Autonomous economy agent: on, full, off, status.", (args, player) -> {
            player.sendMessage(handle(flatten(args), player.team()));
        });
    }
}
