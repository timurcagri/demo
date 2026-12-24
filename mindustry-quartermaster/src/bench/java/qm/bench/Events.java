package qm.bench;

import arc.struct.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.plan.*;

import java.util.*;

/**
 * Disturbs a game at given times and checks rules that the agent must never break. The specification is a list of
 * "seconds:event_argument_argument" separated by semicolons:
 * <pre>
 * destroy n         n random buildings of the agent disappear
 * kill              the unit of the agent dies
 * wall n            the player puts walls where the next n steps want to build
 * zone r            the zone becomes a square with radius r around the core
 * cut d             the zone loses everything on one side of the core (0 right, 1 top, 2 left, 3 bottom)
 * give item n       items appear in the core
 * demand spec       see {@link Customers}
 * undemand          all demands are withdrawn
 * reload            the game is saved and loaded again
 * </pre>
 */
final class Events{
    private final List<String[]> list = new ArrayList<>();
    private final Agents agents;
    private Agent agent;
    private final Customers customers;
    private final Random random = new Random(7);
    private final Set<Building> foreign = new HashSet<>();
    private final IntSet seen = new IntSet();
    int outside, harmed;

    Events(String spec, Agents agents, Customers customers){
        this.agents = agents;
        agent = agents.get(Team.sharded);
        this.customers = customers;
        for(String s : spec.split(";")){
            if(s.isBlank()) continue;
            int c = s.indexOf(':');
            String[] w = s.substring(c + 1).trim().split("[ _]");
            String[] e = new String[w.length + 1];
            e[0] = s.substring(0, c).trim();
            System.arraycopy(w, 0, e, 1, w.length);
            list.add(e);
        }
    }

    void update(int tick){
        CoreBuild core = agent.team.core();
        for(String[] e : list){
            if((int)(Double.parseDouble(e[0]) * 60) != tick) continue;
            //what has been finished so far was allowed by the zone as it was until now
            check();
            String done = run(core, e);
            System.out.printf("%7.1fs EVENT %s%s%n", tick / 60.0, String.join(" ", Arrays.copyOfRange(e, 1, e.length)), done.isEmpty() ? "" : " -> " + done);
        }
        if(tick % 10 == 0) check();
    }

    private String run(CoreBuild core, String[] e){
        switch(e[1]){
            case "destroy" -> {
                List<Building> own = agent.buildings();
                own.removeIf(b -> b instanceof ConstructBlock.ConstructBuild);
                own.sort(Comparator.comparingInt(Building::pos));
                Collections.shuffle(own, random);
                StringBuilder sb = new StringBuilder();
                for(int k = 0; k < Integer.parseInt(e[2]) && k < own.size(); k++){
                    sb.append(own.get(k).block.name).append('@').append(own.get(k).tile.x).append(',').append(own.get(k).tile.y).append(' ');
                    own.get(k).tile.setNet(Blocks.air);
                }
                return sb.toString();
            }
            case "kill" -> agent.drone().unit().kill();
            case "wall" -> {
                int n = Integer.parseInt(e[2]);
                StringBuilder sb = new StringBuilder();
                for(Agent.Task t : agent.queue()){
                    if(n == 0) break;
                    if(t.step.type != Economy.NEW) continue;
                    List<Placement> missing = t.works.missing(t.step);
                    if(missing.isEmpty()) continue;
                    Tile at = t.works.origin(missing.get(0));
                    if(at.build != null) continue;
                    at.setNet(Blocks.copperWall, agent.team, 0);
                    foreign.add(at.build);
                    sb.append(at.x).append(',').append(at.y).append(' ');
                    n--;
                }
                return sb.toString();
            }
            case "zone" -> {
                int r = Integer.parseInt(e[2]);
                agent.zone.clear();
                agent.zone.rect(core.tile.x - r, core.tile.y - r, core.tile.x + r, core.tile.y + r, true);
                agent.changed();
            }
            case "cut" -> {
                int d = Integer.parseInt(e[2]), x = core.tile.x, y = core.tile.y, w = Vars.world.width(), h = Vars.world.height();
                agent.zone.rect(d == 0 ? x + 4 : 0, d == 1 ? y + 4 : 0, d == 2 ? x - 4 : w, d == 3 ? y - 4 : h, false);
                agent.changed();
            }
            case "give" -> core.items.add(Vars.content.item(e[2]), Integer.parseInt(e[3]));
            case "demand" -> {
                customers.add(e[2], core);
                agent.changed();
            }
            case "undemand" -> {
                agent.customers.clear();
                agent.changed();
            }
            case "reload" -> {
                Set<Integer> own = new HashSet<>(), walls = new HashSet<>();
                for(Building b : agent.buildings()) own.add(b.pos());
                for(Building b : foreign) walls.add(b.pos());
                List<Customer> asked = List.copyOf(agent.customers);
                arc.files.Fi file = arc.files.Fi.tempFile("quartermaster");
                mindustry.io.SaveIO.write(file);
                mindustry.io.SaveIO.load(file);
                long size = file.length();
                file.delete();
                Vars.state.set(mindustry.core.GameState.State.playing);
                agent = agents.get(Team.sharded);
                customers.rebind(agent);
                Set<Integer> kept = new HashSet<>();
                for(Building b : agent.buildings()) kept.add(b.pos());
                foreign.clear();
                for(int pos : walls) foreign.add(Vars.world.build(pos));
                if(!kept.equals(own) || agent.customers.size() != asked.size()) System.out.println("LOST " + own.size() + " buildings and " + asked.size() + " demands became " + kept.size() + " and " + agent.customers.size());
                //buildings get new ids
                for(Building b : agent.buildings()) seen.add(b.id);
                return kept.size() + " buildings, " + agent.customers.size() + " demands, file of " + size / 1024 + " kB";
            }
            default -> throw new IllegalArgumentException(e[1]);
        }
        return "";
    }

    /** Remembers buildings that do not belong to the agent. */
    void protect(Building b){
        foreign.add(b);
    }

    /** New buildings of the agent have to be in the zone, and buildings of others must not disappear. */
    private void check(){
        for(Building b : agent.buildings()){
            if(!seen.add(b.id)) continue;
            int o = (b.block.size - 1) / 2;
            boolean ok = true;
            for(int y = b.tile.y - o; y < b.tile.y - o + b.block.size; y++) for(int x = b.tile.x - o; x < b.tile.x - o + b.block.size; x++) ok &= agent.zone.get(x, y);
            if(ok || !agent.zone.get(b.tile.x, b.tile.y) && b instanceof ConstructBlock.ConstructBuild c && !c.wasConstructing) continue;
            outside++;
            String more = b instanceof ConstructBlock.ConstructBuild c ? (c.wasConstructing ? " building " : " removing ") + c.current.name + " over " + c.previous.name : "";
            System.out.println("RULE BROKEN: " + b.block.name + more + " outside of the zone at " + b.tile.x + "," + b.tile.y + " zone " + agent.zone.bounds() + " " + agent.debug());
        }
        for(Iterator<Building> i = foreign.iterator(); i.hasNext(); ){
            Building b = i.next();
            if(b.isValid()) continue;
            harmed++;
            System.out.println("RULE BROKEN: " + b.block.name + " of the player is gone at " + b.tile.x + "," + b.tile.y);
            i.remove();
        }
    }
}
