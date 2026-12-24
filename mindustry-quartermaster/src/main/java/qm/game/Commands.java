package qm.game;

import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import mindustry.world.meta.*;

import java.util.*;

/**
 * What players can ask of the Quartermaster, as text. The panel on the screen, the chat and the console of a server all end up here.
 * Coordinates can be left out in the chat; the player then points at the places by tapping them.
 */
public final class Commands{
    public static final String HELP = """
        status - what is going on
        start, stop
        zone radius <tiles> - allow building around the core
        zone add|remove [x1 y1 x2 y2] - change the area where building is allowed
        zone clear
        demand <item> [x1 y1 [x2 y2]] [rate <items per second>] [priority <factor>] - bring an item somewhere
        undemand [<item>] [x1 y1 [x2 y2]] | all
        price <item> <number>|auto - what an item is worth, copper being about 1
        reserve <item> <amount> - never use up this much of an item
        done - stop pointing at places""";

    private final Agents agents;

    /** What a player is pointing at. */
    private static final class Pick{
        String command;
        boolean corners;
        Tile first;
    }

    private final ObjectMap<Player, Pick> picks = new ObjectMap<>();

    public Commands(Agents agents){
        this.agents = agents;
    }

    /** Something in a command that makes no sense; the message is for the player. */
    private static final class Refusal extends RuntimeException{
        Refusal(String message){
            super(message, null, false, false);
        }
    }

    /**
     * Carries out a command.
     *
     * @param player who gave it, or null for the console
     * @return the answer
     */
    public String run(Team team, Player player, String text){
        Deque<String> words = new ArrayDeque<>();
        for(String w : text.trim().split("\\s+")) if(!w.isEmpty()) words.add(w);
        try{
            if(!Vars.state.isGame()) throw new Refusal("There is no game running.");
            return run(team, player, words.isEmpty() ? "status" : words.poll().toLowerCase(Locale.ROOT), words);
        }catch(Refusal e){
            return e.getMessage();
        }
    }

    private String run(Team team, Player player, String command, Deque<String> words){
        if(command.equals("help")) return HELP;
        if(team.core() == null) throw new Refusal("Your team has no core.");
        switch(command){
            case "status" -> {
                Agent a = agents.find(team);
                return a == null ? "The Quartermaster is waiting for you to mark an area: zone radius 25" : report(a);
            }
            case "start" -> {
                Agent a = agents.get(team);
                if(a.zone.isEmpty()) throw new Refusal("Mark an area in which the Quartermaster may build first.");
                a.start();
                return "The Quartermaster is at work.";
            }
            case "stop" -> {
                agents.get(team).stop();
                return "The Quartermaster has stopped.";
            }
            case "zone" -> {
                return zone(agents.get(team), player, words);
            }
            case "demand" -> {
                return demand(agents.get(team), player, words);
            }
            case "undemand" -> {
                return undemand(agents.get(team), player, words);
            }
            case "price", "reserve" -> {
                return value(agents.get(team), command.equals("price"), words);
            }
            case "done" -> {
                return player == null || picks.remove(player) == null ? "You were not pointing at anything." : "Done.";
            }
            default -> throw new Refusal("There is no command '" + command + "'. Commands:\n" + HELP);
        }
    }

    private String zone(Agent a, Player player, Deque<String> words){
        String what = words.isEmpty() ? "" : words.poll();
        Zone z = a.zone;
        int before = z.size();
        switch(what){
            case "radius" -> {
                int r = (int)number(words, "the radius in tiles");
                if(r < 1 || r > 500) throw new Refusal("The radius has to be between 1 and 500 tiles.");
                CoreBuild core = a.team.core();
                z.rect(core.tile.x - r, core.tile.y - r, core.tile.x + r, core.tile.y + r, true);
            }
            case "add", "remove" -> {
                int[] p = place(words);
                if(p == null) return pick(player, "zone " + what, true);
                z.rect(p[0], p[1], p[2], p[3], what.equals("add"));
            }
            case "clear" -> z.clear();
            default -> throw new Refusal("Say 'zone radius 25', 'zone add', 'zone remove' or 'zone clear'.");
        }
        if(z.size() == before) return "The area stays the same.";
        a.changed();
        return "The area has " + z.size() + " tiles now.";
    }

    private String demand(Agent a, Player player, Deque<String> words){
        Item item = item(words);
        int[] p = place(words);
        double rate = 0, weight = 1;
        while(!words.isEmpty()){
            String w = words.poll();
            switch(w){
                case "rate" -> rate = number(words, "the rate in items per second");
                case "priority" -> weight = number(words, "the priority");
                default -> throw new Refusal("What does '" + w + "' mean? Say for example: demand graphite 10 20 rate 2");
            }
        }
        if(rate < 0 || !(rate <= 1000)) throw new Refusal("The rate has to be between 0 and 1000 items per second; 0 means as much as is needed.");
        if(!(weight > 0) || weight > 100) throw new Refusal("The priority has to be above 0 and at most 100.");
        if(p == null) return pick(player, "demand " + item.name + (rate > 0 ? " rate " + rate : "") + (weight != 1 ? " priority " + weight : ""), false);

        boolean one = p[0] == p[2] && p[1] == p[3];
        Set<Building> targets = new LinkedHashSet<>();
        for(int y = p[1]; y <= p[3]; y++){
            for(int x = p[0]; x <= p[2]; x++){
                Building b = Vars.world.build(x, y);
                if(b == null || b.team != a.team || b instanceof CoreBuild || a.owns(b) || b instanceof ConstructBlock.ConstructBuild) continue;
                //belts take anything, but somebody who drags over a whole block of turrets does not mean them
                if(one ? Customer.takes(b, item) : b.block.group != BlockGroup.transportation && Customer.takes(b, item)) targets.add(b);
            }
        }
        if(targets.isEmpty()){
            Building b = Vars.world.build(p[4], p[5]);
            if(b != null && b.team == a.team && !a.owns(b)) throw new Refusal(Agent.name(b.block) + " does not take " + Agent.name(item) + ".");
            if(Vars.world.tile(p[4], p[5]) == null) throw new Refusal("There is no such tile.");
            a.demand(p[4], p[5], item, rate, weight);
            return Agent.name(item) + " will be brought to " + p[4] + ", " + p[5] + "." + (a.zone.get(p[4], p[5]) ? "" : " The tile is not in the area where building is allowed, though.");
        }
        for(Building b : targets) a.demand(b.tile.x, b.tile.y, item, rate, weight);
        Building first = targets.iterator().next();
        return Agent.name(item) + " will be brought to " + (targets.size() == 1 ? Agent.name(first.block) + " at " + first.tile.x + ", " + first.tile.y : targets.size() + " buildings") + "."
            + (a.isStopped() ? " The Quartermaster has not been started yet." : "");
    }

    private String undemand(Agent a, Player player, Deque<String> words){
        if("all".equals(words.peek())){
            words.poll();
            int n = a.withdraw(0, 0, Vars.world.width(), Vars.world.height(), null);
            return n + (n == 1 ? " demand withdrawn." : " demands withdrawn.");
        }
        Item item = words.isEmpty() || Strings.canParseInt(words.peek()) ? null : item(words);
        int[] p = place(words);
        if(p == null) return pick(player, "undemand" + (item == null ? "" : " " + item.name), false);
        int n = a.withdraw(p[0], p[1], p[2], p[3], item);
        return n == 0 ? "There is no demand." : n + (n == 1 ? " demand withdrawn." : " demands withdrawn.");
    }

    private String value(Agent a, boolean price, Deque<String> words){
        Item item = item(words);
        double[] v = price ? a.fixedPrices : a.reserve;
        if(v == null){
            v = new double[Vars.content.items().size];
            Arrays.fill(v, price ? Double.NaN : 0);
        }else{
            v = v.clone();
        }
        boolean auto = price && "auto".equals(words.peek());
        double x = auto ? Double.NaN : number(words, price ? "the price, or 'auto'" : "the amount");
        if(x < 0 || x > 1e6) throw new Refusal("That is not possible.");
        v[item.id] = x;
        if(price) a.fixedPrices = v;
        else a.reserve = v;
        a.changed();
        return price ? Agent.name(item) + (auto ? " has its usual price again." : " is worth " + Strings.autoFixed((float)x, 3) + " now.") : x == 0 ? "All of the " + Agent.name(item) + " may be used." : (int)x + " " + Agent.name(item) + " will be left in the core.";
    }

    private static Item item(Deque<String> words){
        if(words.isEmpty()) throw new Refusal("Which item?");
        String w = words.poll().toLowerCase(Locale.ROOT);
        for(Item i : Vars.content.items()) if(i.name.equals(w)) return i;
        for(Item i : Vars.content.items()) if(!i.isHidden() && (i.name.startsWith(w) || Strings.stripColors(i.localizedName).toLowerCase(Locale.ROOT).replace(' ', '-').startsWith(w))) return i;
        throw new Refusal("There is no item '" + w + "'.");
    }

    private static double number(Deque<String> words, String what){
        String w = words.poll();
        try{
            return Double.parseDouble(w == null ? "" : w);
        }catch(NumberFormatException e){
            throw new Refusal("Please give " + what + ".");
        }
    }

    /** Reads one or two corners: smaller x and y, larger x and y, then the last corner as it was given. Null if there are none. */
    private static int[] place(Deque<String> words){
        List<Integer> n = new ArrayList<>();
        while(n.size() < 4 && !words.isEmpty() && Strings.canParseInt(words.peek())) n.add(Strings.parseInt(words.poll()));
        if(n.isEmpty()) return null;
        if(n.size() % 2 == 1) throw new Refusal("A place needs two numbers: x and y.");
        int x1 = n.get(0), y1 = n.get(1), x2 = n.size() > 2 ? n.get(2) : x1, y2 = n.size() > 2 ? n.get(3) : y1;
        int w = Vars.world.width() - 1, h = Vars.world.height() - 1;
        return new int[]{Math.max(0, Math.min(x1, x2)), Math.max(0, Math.min(y1, y2)), Math.min(w, Math.max(x1, x2)), Math.min(h, Math.max(y1, y2)), x2, y2};
    }

    //region pointing

    private String pick(Player player, String command, boolean corners){
        if(player == null) throw new Refusal("Please add the coordinates.");
        Pick k = new Pick();
        k.command = command;
        k.corners = corners;
        picks.put(player, k);
        return corners ? "Tap two opposite corners." : "Tap the places. Say 'done' when you have finished.";
    }

    /** A player has tapped a tile. Returns what to tell them, or null if that had nothing to do with the Quartermaster. */
    public String tapped(Player player, Tile tile){
        Pick k = picks.get(player);
        if(k == null || tile == null) return null;
        if(!k.corners) return run(player.team(), player, insert(k.command, tile.x + " " + tile.y));
        if(k.first == null){
            k.first = tile;
            return "Now the opposite corner.";
        }
        picks.remove(player);
        return run(player.team(), player, k.command + " " + k.first.x + " " + k.first.y + " " + tile.x + " " + tile.y);
    }

    /** Coordinates come behind the item, before rate and priority. */
    private static String insert(String command, String place){
        String[] w = command.split(" ", 3);
        return w[0] + (w.length > 1 ? " " + w[1] : "") + " " + place + (w.length > 2 ? " " + w[2] : "");
    }

    public void forget(Player player){
        picks.remove(player);
    }

    public void clear(){
        picks.clear();
    }

    //endregion

    private static String report(Agent a){
        StringBuilder sb = new StringBuilder(a.status());
        double[] income = a.income();
        if(income != null){
            StringBuilder per = new StringBuilder();
            for(Item i : Vars.content.items()) if(Math.abs(income[i.id]) * 60 >= 0.5) per.append(per.length() == 0 ? "" : ", ").append(Math.round(income[i.id] * 60)).append(' ').append(Agent.name(i));
            if(per.length() > 0) sb.append("\nPer minute: ").append(per);
        }
        for(Customer c : a.customers) sb.append("\n").append(Agent.name(c.item)).append(" to ").append(c.x).append(", ").append(c.y).append(": ").append(c.status(a));
        return sb.toString();
    }
}
