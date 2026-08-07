package towerdefense;

import java.awt.Color;
import java.util.List;

public class Tower {

    public enum Type {
        GUNNER("Gunner", 50, 90, 8, 3.5, new Color(0x4C9BE8), "Cheap, fast-firing"),
        CANNON("Cannon", 120, 110, 26, 1.0, new Color(0xE8874C), "Splash damage"),
        FROST("Frost", 80, 100, 4, 1.6, new Color(0x63D3E0), "Slows enemies"),
        SNIPER("Sniper", 150, 220, 55, 0.6, new Color(0x7BC96F), "Long range, big hits");

        final String label;
        final int cost;
        final double range;
        final double damage;
        final double fireRate; // shots per second
        final Color color;
        final String blurb;

        Type(String label, int cost, double range, double damage, double fireRate,
             Color color, String blurb) {
            this.label = label;
            this.cost = cost;
            this.range = range;
            this.damage = damage;
            this.fireRate = fireRate;
            this.color = color;
            this.blurb = blurb;
        }
    }

    public static final int MAX_LEVEL = 3;

    public final Type type;
    public final int col, row;
    public final double x, y;
    public int level = 1;
    private double cooldown = 0;
    private int invested;

    public Tower(Type type, int col, int row) {
        this.type = type;
        this.col = col;
        this.row = row;
        this.x = col * GameMap.TILE + GameMap.TILE / 2.0;
        this.y = row * GameMap.TILE + GameMap.TILE / 2.0;
        this.invested = type.cost;
    }

    public double range() {
        return type.range * (1 + 0.15 * (level - 1));
    }

    public double damage() {
        return type.damage * (1 + 0.5 * (level - 1));
    }

    public double fireRate() {
        return type.fireRate * (1 + 0.2 * (level - 1));
    }

    public int upgradeCost() {
        return (int) (type.cost * 0.8 * level);
    }

    public boolean canUpgrade() {
        return level < MAX_LEVEL;
    }

    public void upgrade() {
        invested += upgradeCost();
        level++;
    }

    public int sellValue() {
        return (int) (invested * 0.7);
    }

    /** Fires at most one shot per update; returns the projectile or null. */
    public Projectile update(double dt, List<Enemy> enemies) {
        cooldown -= dt;
        if (cooldown > 0) {
            return null;
        }
        Enemy target = pickTarget(enemies);
        if (target == null) {
            return null;
        }
        cooldown = 1.0 / fireRate();
        return new Projectile(this, target);
    }

    private Enemy pickTarget(List<Enemy> enemies) {
        Enemy best = null;
        double bestProgress = -1;
        double r = range();
        for (Enemy e : enemies) {
            if (e.isDead() || e.reachedEnd) {
                continue;
            }
            double dist = Math.hypot(e.x - x, e.y - y);
            if (dist <= r && e.progress() > bestProgress) {
                bestProgress = e.progress();
                best = e;
            }
        }
        return best;
    }
}
