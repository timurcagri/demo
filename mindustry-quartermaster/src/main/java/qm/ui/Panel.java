package qm.ui;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.input.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.blocks.*;
import qm.game.*;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** Buttons at the edge of the screen, and the tools to mark places on the map. All that a player does here becomes a command. */
public final class Panel{
    private enum Tool{
        ADD("Drag over the area in which the Quartermaster may build", Pal.accent),
        REMOVE("Drag over the area in which it must not build", Pal.remove),
        DEMAND("Click what should get the item, or drag over several", Pal.heal),
        UNDEMAND("Click or drag over demands to withdraw them", Pal.remove);

        final String hint;
        final Color color;

        Tool(String hint, Color color){
            this.hint = hint;
            this.color = color;
        }
    }

    /** Seconds between updates of what is shown. */
    private static final float REFRESH = 0.25f;

    private final Consumer<String> send;
    private final Supplier<View> source;
    private View view = new View();
    private boolean open;
    private Tool tool;
    private Item item = Items.graphite;
    private String rate = "";
    private float wait;
    /** Corners of the rectangle that is being dragged. */
    private boolean dragging;
    private int x1, y1, x2, y2;

    /**
     * @param send carries out a command
     * @param source what is currently known about the agent of the player's team, or null
     */
    public Panel(Consumer<String> send, Supplier<View> source){
        this.send = send;
        this.source = source;
    }

    public boolean isOpen(){
        return open;
    }

    public void reset(){
        open = false;
        tool = null;
        dragging = false;
        view = new View();
    }

    public void build(Group parent){
        //takes clicks on the map while a tool is selected; it is below everything else, so that all buttons go on working
        Element map = new Element();
        map.setFillParent(true);
        map.touchable = Touchable.enabled;
        map.visible(() -> open && tool != null && !Vars.ui.minimapfrag.shown());
        map.addListener(new Dragging());
        parent.addChildAt(0, map);

        Cons<Table> all = t -> {
            t.name = "quartermaster";
            t.top().left();
            t.update(() -> {
                wait -= Time.delta / 60;
                if(!open || wait > 0) return;
                wait = REFRESH;
                View v = source.get();
                view = v == null ? new View() : v;
            });
            t.table(Styles.black6, b -> b.button(Icon.production, Styles.clearTogglei, 32f, () -> {
                open = !open;
                tool = null;
                wait = 0;
            }).size(48f).checked(x -> open).tooltip("Quartermaster")).left().row();
            t.collapser(this::content, true, () -> open).left();
        };
        //below the display of the waves, in the upper left corner
        if(parent.find("waves") instanceof Table waves) waves.row().table(all).left();
        else parent.fill(all);
    }

    private void content(Table t){
        t.background(Styles.black8);
        t.margin(8f);
        t.defaults().left().padBottom(4f);

        t.table(r -> {
            r.add("Quartermaster", Pal.accent).growX().left();
            r.button(Icon.play, Styles.clearNonei, 28f, () -> run(view.running ? "stop" : "start")).size(40f)
                .update(b -> ((ImageButton.ImageButtonStyle)b.getStyle()).imageUp = view.running ? Icon.pause : Icon.play)
                .tooltip(x -> x.background(Styles.black6).margin(4f).label(() -> view.running ? "Stop" : "Start"));
        }).width(WIDTH).row();

        t.label(() -> tool != null ? tool.hint + "." : view.status).color(Color.lightGray).wrap().width(WIDTH).minHeight(46f).row();

        t.table(r -> {
            r.add("Area").width(80f).left();
            tool(r, Icon.add, Tool.ADD, "Allow building");
            tool(r, Icon.eraser, Tool.REMOVE, "Forbid building");
            r.button(Icon.home, Styles.clearNonei, 24f, () -> run("zone radius 25")).size(38f).tooltip("Allow building around the core");
        }).row();

        t.table(r -> {
            r.add("Demand").width(80f).left();
            tool(r, Icon.add, Tool.DEMAND, "Bring this item somewhere");
            tool(r, Icon.eraser, Tool.UNDEMAND, "Withdraw demands");
            r.image(() -> item.uiIcon).size(24f).padLeft(8f);
            r.field(rate, TextField.TextFieldFilter.floatsOnly, s -> rate = s).width(80f).padLeft(8f).get().setMessageText("auto");
            r.add("/s").padLeft(4f).color(Color.lightGray);
        }).row();

        //which item is only a question when somebody wants to mark a demand
        t.collapser(c -> {
            c.left();
            Seq<Item> items = Vars.content.items();
            int[] n = {0};
            for(Item i : items){
                if(i.isHidden()) continue;
                c.button(new TextureRegionDrawable(i.uiIcon), Styles.clearNoneTogglei, 24f, () -> item = i).size(36f)
                    .checked(b -> item == i).tooltip(i.localizedName);
                if(++n[0] % COLUMNS == 0) c.row();
            }
        }, true, () -> tool == Tool.DEMAND).row();

        t.pane(Styles.smallPane, this::demands).width(WIDTH).maxHeight(180f).scrollX(false).row();
        t.table(this::income).width(WIDTH);
    }

    private static final float WIDTH = 330f;
    private static final int COLUMNS = 9;

    private void tool(Table t, Drawable icon, Tool which, String tip){
        t.button(icon, Styles.clearNoneTogglei, 24f, () -> tool = tool == which ? null : which).size(38f).checked(b -> tool == which).tooltip(tip);
    }

    private void income(Table t){
        String[] shown = {null};
        t.left();
        t.update(() -> {
            StringBuilder key = new StringBuilder();
            for(Item i : Vars.content.items()) if(view.income.containsKey(i)) key.append(i.id).append(':').append(Math.round(view.income.get(i, 0))).append(' ');
            if(key.toString().equals(shown[0])) return;
            shown[0] = key.toString();
            t.clearChildren();
            if(view.income.isEmpty()) return;
            t.add("Income per minute", Color.gray).colspan(8).left().row();
            int n = 0;
            for(Item i : Vars.content.items()){
                if(!view.income.containsKey(i)) continue;
                t.image(i.uiIcon).size(18f).padRight(3f);
                t.add(String.valueOf(Math.round(view.income.get(i, 0)))).padRight(12f).left();
                if(++n % 4 == 0) t.row();
            }
        });
    }

    private void demands(Table t){
        String[] shown = {null};
        t.left().top();
        t.update(() -> {
            StringBuilder key = new StringBuilder();
            for(View.Mark m : view.marks) key.append(m.x).append(',').append(m.y).append(m.item.name).append(m.status).append(';');
            if(key.toString().equals(shown[0])) return;
            shown[0] = key.toString();
            t.clearChildren();
            for(View.Mark m : view.marks){
                t.image(m.item.uiIcon).size(20f).padRight(6f);
                t.add(m.status, m.share > 0.98f ? Pal.heal : m.share > 0 ? Pal.accent : Color.lightGray).wrap().growX().left();
                t.button(Icon.cancel, Styles.clearNonei, 18f, () -> run("undemand " + m.item.name + " " + m.x + " " + m.y)).size(30f).tooltip("Withdraw").row();
            }
        });
    }

    private void run(String command){
        send.accept(command);
        wait = 0;
    }

    /** Draws on the map; to be called when the game draws. */
    public void draw(){
        if(!open) return;
        Overlay.draw(view);
        if(tool == null || Core.scene.hasMouse() && !dragging && !overMap()) return;
        if(!dragging) here();
        Overlay.selection(x1, y1, x2, y2, tool.color);
    }

    private boolean overMap(){
        Element e = Core.scene.hit(Core.input.mouseX(), Core.input.mouseY(), true);
        return e != null && !e.getListeners().isEmpty() && e.getListeners().first() instanceof Dragging;
    }

    /** Puts both corners where the pointer is. */
    private void here(){
        Vec2 v = Core.input.mouseWorld();
        x1 = x2 = Math.round(v.x / Vars.tilesize);
        y1 = y2 = Math.round(v.y / Vars.tilesize);
    }

    private final class Dragging extends InputListener{
        @Override
        public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
            if(pointer != 0) return false;
            if(button == KeyCode.mouseRight){
                if(dragging) dragging = false;
                else tool = null;
                return false;
            }
            if(button != KeyCode.mouseLeft) return false;
            here();
            return dragging = true;
        }

        @Override
        public void touchDragged(InputEvent event, float x, float y, int pointer){
            Vec2 v = Core.input.mouseWorld();
            x2 = Math.round(v.x / Vars.tilesize);
            y2 = Math.round(v.y / Vars.tilesize);
        }

        @Override
        public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
            if(!dragging || tool == null) return;
            dragging = false;
            String place = " " + x1 + " " + y1 + " " + x2 + " " + y2;
            double r = Strings.parseDouble(rate, 0);
            run(switch(tool){
                case ADD -> "zone add" + place;
                case REMOVE -> "zone remove" + place;
                case DEMAND -> "demand " + item.name + place + (r > 0 ? " rate " + r : "");
                case UNDEMAND -> "undemand" + place;
            });
        }
    }
}
