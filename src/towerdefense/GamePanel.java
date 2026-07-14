package towerdefense;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Point2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import javax.swing.JPanel;
import javax.swing.Timer;

public class GamePanel extends JPanel {

    private static final int SIDEBAR_W = 210;
    private static final int BOARD_W = GameMap.COLS * GameMap.TILE;
    private static final int BOARD_H = GameMap.ROWS * GameMap.TILE;
    private static final int FINAL_WAVE = 20;

    private enum State { PLAYING, GAME_OVER, VICTORY }

    private final GameMap map = new GameMap();
    private final List<Point2D.Double> path = map.pixelWaypoints();
    private final List<Enemy> enemies = new ArrayList<>();
    private final List<Tower> towers = new ArrayList<>();
    private final List<Projectile> projectiles = new ArrayList<>();
    private final Deque<Enemy.Type> spawnQueue = new ArrayDeque<>();

    private State state = State.PLAYING;
    private int money = 220;
    private int lives = 20;
    private int wave = 0;
    private boolean waveInProgress = false;
    private double spawnTimer = 0;
    private double breakTimer = 3.0; // countdown to auto-start of next wave

    private Tower.Type selectedType = Tower.Type.GUNNER;
    private Tower selectedTower = null;
    private int hoverCol = -1, hoverRow = -1;

    private long lastNanos;

    public GamePanel() {
        setPreferredSize(new Dimension(BOARD_W + SIDEBAR_W, BOARD_H));
        setBackground(new Color(0x1E2430));
        setFocusable(true);

        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                hoverCol = e.getX() / GameMap.TILE;
                hoverRow = e.getY() / GameMap.TILE;
                if (e.getX() >= BOARD_W) {
                    hoverCol = -1;
                    hoverRow = -1;
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                handleClick(e.getX(), e.getY());
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);

        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                handleKey(e.getKeyCode());
            }
        });

        lastNanos = System.nanoTime();
        new Timer(16, e -> tick()).start();
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    private void handleClick(int px, int py) {
        if (state != State.PLAYING) {
            return;
        }
        if (px >= BOARD_W) {
            int slot = sidebarSlotAt(py);
            if (slot >= 0 && slot < Tower.Type.values().length) {
                selectedType = Tower.Type.values()[slot];
                selectedTower = null;
            }
            return;
        }
        int col = px / GameMap.TILE;
        int row = py / GameMap.TILE;
        if (!map.inBounds(col, row)) {
            return;
        }
        Tower existing = towerAt(col, row);
        if (existing != null) {
            selectedTower = existing;
            return;
        }
        selectedTower = null;
        if (!map.isPath(col, row) && money >= selectedType.cost) {
            towers.add(new Tower(selectedType, col, row));
            money -= selectedType.cost;
        }
    }

    private void handleKey(int code) {
        switch (code) {
            case KeyEvent.VK_SPACE -> {
                if (state == State.PLAYING && !waveInProgress) {
                    startNextWave();
                }
            }
            case KeyEvent.VK_U -> {
                if (selectedTower != null && selectedTower.canUpgrade()
                        && money >= selectedTower.upgradeCost()) {
                    money -= selectedTower.upgradeCost();
                    selectedTower.upgrade();
                }
            }
            case KeyEvent.VK_S -> {
                if (selectedTower != null) {
                    money += selectedTower.sellValue();
                    towers.remove(selectedTower);
                    selectedTower = null;
                }
            }
            case KeyEvent.VK_1, KeyEvent.VK_2, KeyEvent.VK_3, KeyEvent.VK_4 -> {
                selectedType = Tower.Type.values()[code - KeyEvent.VK_1];
                selectedTower = null;
            }
            case KeyEvent.VK_R -> {
                if (state != State.PLAYING) {
                    reset();
                }
            }
            default -> { }
        }
    }

    private void reset() {
        enemies.clear();
        towers.clear();
        projectiles.clear();
        spawnQueue.clear();
        state = State.PLAYING;
        money = 220;
        lives = 20;
        wave = 0;
        waveInProgress = false;
        breakTimer = 3.0;
        selectedTower = null;
    }

    private Tower towerAt(int col, int row) {
        for (Tower t : towers) {
            if (t.col == col && t.row == row) {
                return t;
            }
        }
        return null;
    }

    private int sidebarSlotAt(int py) {
        int top = 150;
        int slotH = 64;
        if (py < top) {
            return -1;
        }
        return (py - top) / slotH;
    }

    // ------------------------------------------------------------------
    // Game loop
    // ------------------------------------------------------------------

    private void tick() {
        long now = System.nanoTime();
        double dt = Math.min((now - lastNanos) / 1e9, 0.05);
        lastNanos = now;
        if (state == State.PLAYING) {
            update(dt);
        }
        repaint();
    }

    private void update(double dt) {
        if (!waveInProgress) {
            breakTimer -= dt;
            if (breakTimer <= 0) {
                startNextWave();
            }
        } else {
            spawnTimer -= dt;
            if (spawnTimer <= 0 && !spawnQueue.isEmpty()) {
                enemies.add(new Enemy(spawnQueue.poll(), wave, path));
                spawnTimer = 0.65;
            }
        }

        for (Enemy e : enemies) {
            e.update(dt);
        }

        for (Tower t : towers) {
            Projectile p = t.update(dt, enemies);
            if (p != null) {
                projectiles.add(p);
            }
        }

        for (Projectile p : projectiles) {
            p.update(dt, enemies);
        }
        projectiles.removeIf(p -> p.done);

        for (Enemy e : enemies) {
            if (e.reachedEnd) {
                lives -= e.type == Enemy.Type.BOSS ? 5 : 1;
            } else if (e.isDead()) {
                money += e.bounty();
            }
        }
        enemies.removeIf(e -> e.isDead() || e.reachedEnd);

        if (lives <= 0) {
            lives = 0;
            state = State.GAME_OVER;
        } else if (waveInProgress && spawnQueue.isEmpty() && enemies.isEmpty()) {
            waveInProgress = false;
            money += 25 + wave * 5; // end-of-wave bonus
            if (wave >= FINAL_WAVE) {
                state = State.VICTORY;
            } else {
                breakTimer = 8.0;
            }
        }
    }

    private void startNextWave() {
        wave++;
        waveInProgress = true;
        spawnTimer = 0;
        spawnQueue.clear();
        int normals = 6 + wave * 2;
        for (int i = 0; i < normals; i++) {
            spawnQueue.add(Enemy.Type.NORMAL);
        }
        if (wave >= 3) {
            for (int i = 0; i < wave; i++) {
                spawnQueue.add(Enemy.Type.FAST);
            }
        }
        if (wave >= 5) {
            for (int i = 0; i < wave / 2; i++) {
                spawnQueue.add(Enemy.Type.TANK);
            }
        }
        if (wave % 5 == 0) {
            spawnQueue.add(Enemy.Type.BOSS);
        }
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        drawBoard(g);
        drawTowers(g);
        drawEnemies(g);
        drawProjectiles(g);
        drawPlacementPreview(g);
        drawSidebar(g);

        if (state == State.GAME_OVER) {
            drawOverlay(g, "GAME OVER", "You survived " + (wave - 1) + " waves. Press R to retry.");
        } else if (state == State.VICTORY) {
            drawOverlay(g, "VICTORY!", "All " + FINAL_WAVE + " waves cleared. Press R to play again.");
        }
    }

    private void drawBoard(Graphics2D g) {
        for (int c = 0; c < GameMap.COLS; c++) {
            for (int r = 0; r < GameMap.ROWS; r++) {
                if (map.isPath(c, r)) {
                    g.setColor(new Color(0x8A7A5C));
                } else {
                    g.setColor((c + r) % 2 == 0 ? new Color(0x2E4A34) : new Color(0x2A4430));
                }
                g.fillRect(c * GameMap.TILE, r * GameMap.TILE, GameMap.TILE, GameMap.TILE);
            }
        }
        // Entry / exit markers
        g.setColor(new Color(0x4C9BE8));
        g.fillRect(0, 2 * GameMap.TILE, 6, GameMap.TILE);
        g.setColor(new Color(0xE05B5B));
        g.fillRect(BOARD_W - 6, 9 * GameMap.TILE, 6, GameMap.TILE);
    }

    private void drawTowers(Graphics2D g) {
        for (Tower t : towers) {
            if (t == selectedTower) {
                g.setColor(new Color(255, 255, 255, 40));
                double r = t.range();
                g.fillOval((int) (t.x - r), (int) (t.y - r), (int) (r * 2), (int) (r * 2));
                g.setColor(new Color(255, 255, 255, 120));
                g.drawOval((int) (t.x - r), (int) (t.y - r), (int) (r * 2), (int) (r * 2));
            }
            int s = 26;
            g.setColor(t.type.color.darker());
            g.fillRoundRect((int) t.x - s / 2 - 2, (int) t.y - s / 2 - 2, s + 4, s + 4, 8, 8);
            g.setColor(t.type.color);
            g.fillRoundRect((int) t.x - s / 2, (int) t.y - s / 2, s, s, 6, 6);
            // Level pips
            g.setColor(Color.WHITE);
            for (int i = 0; i < t.level; i++) {
                g.fillOval((int) t.x - 9 + i * 7, (int) t.y + s / 2 - 4, 4, 4);
            }
        }
    }

    private void drawEnemies(Graphics2D g) {
        for (Enemy e : enemies) {
            int r = e.type.radius;
            g.setColor(e.slowTimer > 0 ? e.type.color.darker() : e.type.color);
            g.fillOval((int) (e.x - r), (int) (e.y - r), r * 2, r * 2);
            if (e.slowTimer > 0) {
                g.setColor(new Color(0x63D3E0));
                g.drawOval((int) (e.x - r), (int) (e.y - r), r * 2, r * 2);
            }
            // Health bar
            double frac = Math.max(0, e.hp / e.maxHp);
            int barW = r * 2;
            g.setColor(new Color(0, 0, 0, 150));
            g.fillRect((int) (e.x - r), (int) (e.y - r - 7), barW, 4);
            g.setColor(frac > 0.5 ? new Color(0x6FCF6F) : frac > 0.25 ? new Color(0xF2B84B)
                    : new Color(0xE05B5B));
            g.fillRect((int) (e.x - r), (int) (e.y - r - 7), (int) (barW * frac), 4);
        }
    }

    private void drawProjectiles(Graphics2D g) {
        for (Projectile p : projectiles) {
            g.setColor(p.color());
            g.fillOval((int) p.x - 4, (int) p.y - 4, 8, 8);
        }
    }

    private void drawPlacementPreview(Graphics2D g) {
        if (state != State.PLAYING || hoverCol < 0 || !map.inBounds(hoverCol, hoverRow)
                || towerAt(hoverCol, hoverRow) != null) {
            return;
        }
        boolean ok = !map.isPath(hoverCol, hoverRow) && money >= selectedType.cost;
        double cx = hoverCol * GameMap.TILE + GameMap.TILE / 2.0;
        double cy = hoverRow * GameMap.TILE + GameMap.TILE / 2.0;
        double r = selectedType.range;
        g.setColor(ok ? new Color(255, 255, 255, 35) : new Color(255, 80, 80, 35));
        g.fillOval((int) (cx - r), (int) (cy - r), (int) (r * 2), (int) (r * 2));
        g.setColor(ok ? new Color(120, 255, 120, 160) : new Color(255, 80, 80, 160));
        g.setStroke(new BasicStroke(2));
        g.drawRect(hoverCol * GameMap.TILE + 2, hoverRow * GameMap.TILE + 2,
                GameMap.TILE - 4, GameMap.TILE - 4);
        g.setStroke(new BasicStroke(1));
    }

    private void drawSidebar(Graphics2D g) {
        int x = BOARD_W;
        g.setColor(new Color(0x161B24));
        g.fillRect(x, 0, SIDEBAR_W, getHeight());

        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
        g.drawString("Tower Defense", x + 16, 30);

        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
        g.setColor(new Color(0xF2D24B));
        g.drawString("$ " + money, x + 16, 60);
        g.setColor(new Color(0xE05B5B));
        g.drawString("Lives: " + lives, x + 100, 60);
        g.setColor(Color.WHITE);
        String waveText = waveInProgress
                ? "Wave " + wave + " / " + FINAL_WAVE
                : wave >= FINAL_WAVE ? "Done!"
                : String.format("Wave %d in %.0fs", wave + 1, Math.max(0, breakTimer));
        g.drawString(waveText, x + 16, 85);
        if (!waveInProgress && state == State.PLAYING && wave < FINAL_WAVE) {
            g.setColor(new Color(0x8FA3BF));
            g.drawString("SPACE to start now", x + 16, 106);
        }

        // Tower shop
        int top = 150;
        int slotH = 64;
        Tower.Type[] types = Tower.Type.values();
        for (int i = 0; i < types.length; i++) {
            Tower.Type t = types[i];
            int sy = top + i * slotH;
            if (t == selectedType && selectedTower == null) {
                g.setColor(new Color(0x2C3B52));
                g.fillRoundRect(x + 8, sy, SIDEBAR_W - 16, slotH - 8, 10, 10);
            }
            g.setColor(t.color);
            g.fillRoundRect(x + 16, sy + 10, 26, 26, 6, 6);
            g.setColor(money >= t.cost ? Color.WHITE : new Color(0x707A8A));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            g.drawString((i + 1) + ". " + t.label + "  $" + t.cost, x + 52, sy + 22);
            g.setColor(new Color(0x8FA3BF));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
            g.drawString(t.blurb, x + 52, sy + 40);
        }

        // Selected tower info
        int infoY = top + types.length * slotH + 16;
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        if (selectedTower != null) {
            g.setColor(Color.WHITE);
            g.drawString(selectedTower.type.label + "  (Lv " + selectedTower.level + ")",
                    x + 16, infoY);
            g.setColor(new Color(0x8FA3BF));
            g.drawString(String.format("Dmg %.0f  Range %.0f", selectedTower.damage(),
                    selectedTower.range()), x + 16, infoY + 20);
            if (selectedTower.canUpgrade()) {
                g.drawString("U: upgrade $" + selectedTower.upgradeCost(), x + 16, infoY + 40);
            } else {
                g.drawString("Max level", x + 16, infoY + 40);
            }
            g.drawString("S: sell for $" + selectedTower.sellValue(), x + 16, infoY + 60);
        } else {
            g.setColor(new Color(0x8FA3BF));
            g.drawString("Click grass to build.", x + 16, infoY);
            g.drawString("Click a tower to select,", x + 16, infoY + 20);
            g.drawString("then U upgrade / S sell.", x + 16, infoY + 40);
        }
    }

    private void drawOverlay(Graphics2D g, String title, String subtitle) {
        g.setColor(new Color(0, 0, 0, 170));
        g.fillRect(0, 0, BOARD_W, getHeight());
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 42));
        int w = g.getFontMetrics().stringWidth(title);
        g.drawString(title, (BOARD_W - w) / 2, getHeight() / 2 - 20);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 18));
        w = g.getFontMetrics().stringWidth(subtitle);
        g.drawString(subtitle, (BOARD_W - w) / 2, getHeight() / 2 + 20);
    }
}
