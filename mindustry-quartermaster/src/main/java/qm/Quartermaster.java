package qm;

import arc.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.game.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.mod.*;
import qm.game.*;
import qm.plan.*;
import qm.ui.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * Entry point of the mod. Where the game is decided (single player, host, server) it runs the agents; on clients it shows the
 * panel and passes commands on to the server.
 */
public final class Quartermaster extends Mod{
    /** Type of the packets that clients and servers with this mod exchange. */
    private static final String PACKET = "quartermaster";
    /** Ticks after which an agent that failed once is considered to be fine again. */
    private static final int RELAPSE = 60 * 60;

    private final Agents agents = new Agents(Quartermaster::create);
    private final Commands commands = new Commands(agents);
    private Panel panel;
    private double time;
    private final ObjectIntMap<Team> failures = new ObjectIntMap<>();

    /** What the server has told about the agent of our team, on clients only. */
    private View remote;
    /** On servers: players that have the panel open, with what has been sent to them last. */
    private final ObjectMap<Player, byte[]> watchers = new ObjectMap<>();

    private static Agent create(Team team){
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 2));
        ExecutorService pool = Executors.newFixedThreadPool(threads, Background.quiet("Quartermaster search"));
        Planner planner = new Planner(pool, threads);
        Agent a = new Agent(team, Zone.ofWorld(), new Background(pool), planner::answer);
        a.stop();
        return a;
    }

    @Override
    public void init(){
        Events.run(Trigger.afterGameUpdate, this::update);
        Events.run(Trigger.update, this::prepare);
        Events.on(ResetEvent.class, e -> {
            agents.clear();
            commands.clear();
            watchers.clear();
            failures.clear();
            remote = null;
            time = 0;
            if(panel != null) panel.reset();
        });
        Events.on(TapEvent.class, e -> {
            if(!Vars.net.client()) tell(e.player, commands.tapped(e.player, e.tile));
        });
        Events.on(PlayerLeave.class, e -> {
            commands.forget(e.player);
            watchers.remove(e.player);
        });
        Vars.netServer.addPacketHandler(PACKET, this::received);
        if(Vars.headless) return;

        Vars.netClient.addBinaryPacketHandler(PACKET, data -> remote = View.decode(data));
        Vars.netClient.addPacketHandler(PACKET, text -> Vars.ui.showInfoFade(text, 4f));
        panel = new Panel(this::send, this::view);
        panel.build(Vars.ui.hudGroup);
        Events.run(Trigger.draw, panel::draw);
    }

    private void update(){
        if(Vars.net.client()) return;
        //the agents count ticks of a sixtieth of a second, however long a frame takes
        time = Math.min(time + Time.delta, 6);
        while(time >= 1){
            time--;
            for(Agent a : List.copyOf(agents.all().list())) guarded(a, a::update);
        }
        if(Vars.net.server() && Vars.state.updateId % 30 == 0) publish();
    }

    /** Many players pause the game to think. So do the agents, about what has been marked in the meantime. */
    private void prepare(){
        if(Vars.net.client() || !Vars.state.isPaused()) return;
        for(Agent a : List.copyOf(agents.all().list())) guarded(a, a::prepare);
    }

    /** A mistake in here must not take the game down with it. */
    private void guarded(Agent a, Runnable work){
        try{
            work.run();
        }catch(Exception e){
            Log.err("The Quartermaster of team " + a.team.name + " has a problem", e);
            boolean again = failures.get(a.team, -RELAPSE) > Vars.state.tick - RELAPSE;
            failures.put(a.team, (int)Vars.state.tick);
            if(again){
                a.stop();
                Groups.player.each(p -> p.team() == a.team, p -> p.sendMessage("[scarlet]The Quartermaster has stopped because of an error. The log has the details."));
            }
            a.changed();
        }
    }

    //region commands

    @Override
    public void registerServerCommands(CommandHandler handler){
        handler.register("qm", "<team> [command...]", "Control the Quartermaster of a team. 'qm sharded help' lists the commands.", args -> {
            Team team = Seq.with(Team.all).find(t -> t.name.equals(args[0]));
            Log.info(team == null ? "There is no team '" + args[0] + "'." : commands.run(team, null, args.length > 1 ? args[1] : ""));
        });
        handler.register("qm-access", "[team|admin]", "Who may control the Quartermaster: everybody for the own team, or admins only.", args -> {
            if(args.length > 0) Core.settings.put(ACCESS, args[0].equals("admin"));
            Log.info("The Quartermaster obeys @.", Core.settings.getBool(ACCESS, false) ? "admins only" : "all players of a team");
        });
    }

    private static final String ACCESS = "quartermaster-admins-only";

    @Override
    public void registerClientCommands(CommandHandler handler){
        handler.<Player>register("qm", "[command...]", "The Quartermaster runs the economy of your team. '/qm help' lists the commands.", (args, player) -> tell(player, answer(player, args.length > 0 ? args[0] : "")));
    }

    private String answer(Player player, String text){
        if(Vars.headless && !player.admin && Core.settings.getBool(ACCESS, false)) return "Only admins may do that here.";
        return commands.run(player.team(), player, text);
    }

    private static void tell(Player player, String text){
        if(text != null && player != null) player.sendMessage("[accent]" + text.replace("[", "[["));
    }

    //endregion
    //region panel

    /** Carries out a command of the player at this computer. */
    private void send(String command){
        if(Vars.net.client()) Call.serverPacketReliable(PACKET, command);
        else Vars.ui.showInfoFade(commands.run(Vars.player.team(), Vars.player, command).replace("[", "[["), 4f);
    }

    /** What the panel shows; it asks again and again as long as it is open. */
    private View view(){
        if(Vars.net.client()){
            Call.serverPacketReliable(PACKET, WATCH);
            return remote;
        }
        Agent a = agents.find(Vars.player.team());
        return a == null ? null : View.of(a);
    }

    private static final String WATCH = "watch";

    /** A client with this mod has sent a command or wants to be kept informed. */
    private void received(Player player, String text){
        if(!text.equals(WATCH)){
            Call.clientPacketReliable(player.con, PACKET, answer(player, text).replace("[", "[["));
            watchers.put(player, new byte[0]);
        }else if(!watchers.containsKey(player)){
            watchers.put(player, new byte[0]);
        }
    }

    private void publish(){
        for(Player p : watchers.keys().toSeq()){
            Agent a = agents.find(p.team());
            byte[] now = (a == null ? new View() : View.of(a)).encode();
            if(p.con == null || Arrays.equals(now, watchers.get(p))) continue;
            Call.clientBinaryPacketReliable(p.con, PACKET, now);
            watchers.put(p, now);
        }
    }

    //endregion
}
