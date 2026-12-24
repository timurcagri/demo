package qm.ui;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.entities.units.*;
import mindustry.graphics.*;
import qm.game.*;

/** Draws the area in which building is allowed, the demands, and what is going to be built on the map. */
final class Overlay{
    private static final float T = Vars.tilesize;

    private Overlay(){}

    static void draw(View v){
        Draw.z(Layer.overlayUI);
        zone(v.zone);
        Seq<BuildPlan> next = Seq.with(v.upcoming);
        for(BuildPlan p : next){
            p.animScale = 1f;
            p.block.drawPlan(p, next, true, 0.5f);
        }
        Draw.reset();
        for(View.Mark m : v.marks){
            float w = m.size * T, x = m.x * T - T / 2, y = m.y * T - T / 2;
            Lines.stroke(1.5f, m.share > 0.98f ? Pal.heal : m.share > 0 ? Pal.accent : Pal.remove);
            Lines.rect(x, y, w, w);
            Draw.color();
            Draw.rect(m.item.fullIcon, x + w / 2, y + w / 2, T * 0.9f, T * 0.9f);
        }
        Draw.reset();
    }

    private static void zone(Zone z){
        Rect cam = Core.camera.bounds(Tmp.r1).grow(T * 2);
        int x1 = Math.max(0, (int)(cam.x / T)), y1 = Math.max(0, (int)(cam.y / T));
        int x2 = Math.min(z.width() - 1, (int)((cam.x + cam.width) / T)), y2 = Math.min(z.height() - 1, (int)((cam.y + cam.height) / T));
        Draw.color(Pal.accent, 0.07f);
        for(int y = y1; y <= y2; y++){
            int from = -1;
            for(int x = x1; x <= x2 + 1; x++){
                boolean in = x <= x2 && z.get(x, y);
                if(in && from == -1) from = x;
                if(!in && from != -1){
                    Fill.crect(from * T - T / 2, y * T - T / 2, (x - from) * T, T);
                    from = -1;
                }
            }
        }
        Lines.stroke(1f);
        Draw.color(Pal.accent, 0.7f);
        for(int y = y1; y <= y2; y++){
            for(int x = x1; x <= x2; x++){
                if(!z.get(x, y)) continue;
                float l = x * T - T / 2, r = l + T, b = y * T - T / 2, t = b + T;
                if(!z.get(x - 1, y)) Lines.line(l, b, l, t);
                if(!z.get(x + 1, y)) Lines.line(r, b, r, t);
                if(!z.get(x, y - 1)) Lines.line(l, b, r, b);
                if(!z.get(x, y + 1)) Lines.line(l, t, r, t);
            }
        }
        Draw.reset();
    }

    /** Rectangle that is being dragged, from corner to corner. */
    static void selection(int x1, int y1, int x2, int y2, Color color){
        Draw.z(Layer.overlayUI + 0.1f);
        float x = Math.min(x1, x2) * T - T / 2, y = Math.min(y1, y2) * T - T / 2, w = (Math.abs(x2 - x1) + 1) * T, h = (Math.abs(y2 - y1) + 1) * T;
        Draw.color(color, 0.2f);
        Fill.crect(x, y, w, h);
        Lines.stroke(1.5f, color);
        Lines.rect(x, y, w, h);
        Draw.reset();
    }
}
