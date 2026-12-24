package qm.bench;

import mindustry.*;
import mindustry.game.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import qm.game.*;
import qm.layout.*;
import qm.model.*;

import javax.imageio.*;
import java.awt.*;
import java.awt.image.*;
import java.io.*;
import java.util.*;
import java.util.List;

/** Runs only the layout search on a map and draws the result. */
public final class LayoutDemo{
    public static void main(String[] args){
        String map = args[0];
        int radius = Integer.parseInt(args[1]);
        long millis = Long.parseLong(args[2]);
        String out = args.length > 3 ? args[3] : null;
        Headless.run(() -> {
            Headless.loadMap(map, 1);
            CoreBuild core = Team.sharded.core();
            Catalog cat = CatalogReader.read(Team.sharded, Vars.state.rules);
            Grid g = WorldScanner.scan(Team.sharded, Inspect.around(core, radius), core, null, null);
            int[] ore = Inspect.oreTiles(g, cat);
            double[] p = Prices.derive(cat, ore, null);
            for(String level : new String[]{"mechanical-drill", "pneumatic-drill"}){
                List<Catalog.Drill> allowed = new ArrayList<>();
                for(Catalog.Drill d : cat.drills) if(d.size == 2 && d.tier <= cat.byName(cat.drills, level).tier) allowed.add(d);
                Sites sites = new Sites(g, cat, allowed, null);
                LayoutSearch.Params prm = new LayoutSearch.Params();
                prm.price = p;
                prm.target = cat.zero();
                Arrays.fill(prm.target, 1e9);
                prm.target[cat.item("sand")] = 4;
                prm.capacity = level.startsWith("mech") ? cat.belts.get(0).capacity : cat.belts.get(1).capacity;
                prm.iterations = 100000;
                prm.millis = millis;
                LayoutSearch ls = new LayoutSearch(g, cat, sites, prm);
                Layout base = new Layout(g, sites);
                long t0 = System.nanoTime();
                Layout l = ls.run(base, List.of(), List.of());
                double sec = (System.nanoTime() - t0) / 1e9;
                StringBuilder sb = new StringBuilder();
                double potential = 0, got = 0;
                for(int i = 0; i < 16; i++){
                    if(ore[i] == 0) continue;
                    double best = 0;
                    for(Catalog.Drill d : allowed) if(d.canMine(i)) best = Math.max(best, d.rate(i, 1));
                    sb.append(String.format(" %s %.2f/%.2f", cat.items[i].name, l.out[i], best * ore[i]));
                    if(!cat.items[i].name.equals("sand")){
                        potential += best * ore[i] * p[i];
                        got += l.out[i] * p[i];
                    }
                }
                System.out.printf("%-26s %-16s score %.3f iterations %d in %.1fs lines %d drills %d belts %d value %.0f%% of ore potential |%s%n", map, level, ls.bestScore, ls.iterationsDone, sec, l.lines.size(), l.drills.size(), l.beltCount(), 100 * got / potential, sb);
                if(out != null) render(l, null, cat, new File(out + "-" + level + ".png"));
            }
        });
    }

    static final Map<String, Color> COLORS = Map.of("copper", new Color(0xd99d73), "lead", new Color(0x8c7fa9), "sand", new Color(0xf7cba4), "coal", new Color(0x272727), "titanium", new Color(0x8da1e3), "thorium", new Color(0xf9a3c7), "scrap", new Color(0x777777));

    /** @param bp blueprint whose water supply is drawn as well, may be null */
    static void render(Layout l, qm.plan.Blueprint bp, Catalog cat, File file) throws IOException{
        Grid g = l.g;
        int s = 10;
        BufferedImage img = new BufferedImage(g.w * s, g.h * s, BufferedImage.TYPE_INT_RGB);
        Graphics2D c = img.createGraphics();
        c.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        for(int y = 0; y < g.h; y++){
            for(int x = 0; x < g.w; x++){
                int i = g.idx(x, y);
                Color base = !g.free[i] ? new Color(0x30303a) : g.zone[i] ? new Color(0x5a5a62) : new Color(0x45454d);
                if(g.water[i] > 0) base = !g.free[i] ? new Color(0x1f3a70) : g.zone[i] ? new Color(0x3f62a8) : new Color(0x2f4d88);
                int sy = (g.h - 1 - y) * s;
                c.setColor(base);
                c.fillRect(x * s, sy, s, s);
                if(g.ore[i] >= 0 && g.free[i]){
                    c.setColor(COLORS.getOrDefault(cat.items[g.ore[i]].name, Color.MAGENTA));
                    if(cat.items[g.ore[i]].name.equals("sand")) c.fillRect(x * s + 4, sy + 4, 2, 2);
                    else c.fillOval(x * s + 2, sy + 2, s - 4, s - 4);
                }
            }
        }
        c.setColor(new Color(0xffd37f));
        c.fillRect(g.coreX * s, (g.h - g.coreY - g.coreSize) * s, g.coreSize * s, g.coreSize * s);
        for(int[] d : l.drills){
            int id = d[0];
            Sites st = l.sites;
            int px = st.x[id] * s, py = (g.h - st.y[id] - st.size[id]) * s, w = st.size[id] * s;
            Color col = COLORS.getOrDefault(cat.items[st.item[id]].name, Color.MAGENTA);
            c.setColor(new Color(col.getRed(), col.getGreen(), col.getBlue(), 150));
            c.fillRect(px + 1, py + 1, w - 2, w - 2);
            c.setColor(Color.WHITE);
            c.drawRect(px + 1, py + 1, w - 3, w - 3);
        }
        int[] dx = {1, 0, -1, 0}, dy = {0, -1, 0, 1};
        Color[] pal = {new Color(0x7fd5ff), new Color(0x84f491), new Color(0xffd37f), new Color(0xff9d9d), new Color(0xd6a7ff), new Color(0xffffff)};
        int li = 0;
        for(Line line : l.lines){
            c.setColor(pal[li++ % pal.length]);
            c.setStroke(new BasicStroke(2.4f));
            for(int k = 0; k < line.tiles.length; k++){
                int t = line.tiles[k], cx = (t % g.w) * s + s / 2, cy = (g.h - 1 - t / g.w) * s + s / 2;
                int d = line.dirs[k];
                if(line.roles[k] == Line.BRIDGE_IN){
                    int n = line.tiles[k + 1], nx = (n % g.w) * s + s / 2, ny = (g.h - 1 - n / g.w) * s + s / 2;
                    c.drawRect(cx - 3, cy - 3, 6, 6);
                    c.drawLine(cx, cy, nx, ny);
                }else{
                    if(line.roles[k] == Line.BRIDGE_OUT) c.drawRect(cx - 3, cy - 3, 6, 6);
                    c.drawLine(cx - dx[d] * 4, cy - dy[d] * 4, cx + dx[d] * 4, cy + dy[d] * 4);
                    c.drawLine(cx + dx[d] * 4, cy + dy[d] * 4, cx + dx[d] * 1 + dy[d] * 3, cy + dy[d] * 1 + dx[d] * 3);
                    c.drawLine(cx + dx[d] * 4, cy + dy[d] * 4, cx + dx[d] * 1 - dy[d] * 3, cy + dy[d] * 1 - dx[d] * 3);
                }
            }
        }
        if(bp != null) for(qm.plan.Blueprint.Water w : bp.waters){
            c.setColor(new Color(0x3fa7ff));
            for(int i : w.drills){
                qm.plan.Blueprint.Drill d = bp.drills.get(i);
                c.setStroke(new BasicStroke(2));
                c.drawRect(d.x * s + 3, (g.h - d.y - d.size) * s + 3, d.size * s - 7, d.size * s - 7);
            }
            for(qm.plan.Placement p : w.parts){
                int cx = p.x * s + s / 2, cy = (g.h - 1 - p.y) * s + s / 2;
                c.setColor(new Color(0x9fd8ff));
                c.setStroke(new BasicStroke(1.6f));
                if(p.block == cat.pump){
                    c.setColor(new Color(0x00ffe0));
                    c.fillOval(cx - 4, cy - 4, 8, 8);
                }else if(p.block == cat.liquidRouter){
                    c.fillRect(cx - 3, cy - 3, 6, 6);
                }else if(p.block == cat.conduit){
                    int d = p.rotation;
                    c.drawLine(cx - dx[d] * 4, cy - dy[d] * 4, cx + dx[d] * 4, cy + dy[d] * 4);
                    c.fillOval(cx + dx[d] * 3 - 2, cy + dy[d] * 3 - 2, 4, 4);
                }else{
                    c.drawOval(cx - 3, cy - 3, 6, 6);
                    if(p.configKind == qm.plan.Placement.LINK) c.drawLine(cx, cy, cx + p.configA * s, cy - p.configB * s);
                }
            }
        }
        c.dispose();
        ImageIO.write(img, "png", file);
    }
}
