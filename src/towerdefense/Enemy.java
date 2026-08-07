package towerdefense;

import java.awt.Color;
import java.awt.geom.Point2D;
import java.util.List;

public class Enemy {

    public enum Type {
        NORMAL(30, 70, 8, new Color(0xE05B5B), 11),
        FAST(18, 130, 10, new Color(0xF2B84B), 8),
        TANK(110, 45, 20, new Color(0x8E6CC0), 14),
        BOSS(600, 38, 100, new Color(0x3E3A52), 18);

        final double baseHp;
        final double speed;      // pixels per second
        final int bounty;
        final Color color;
        final int radius;

        Type(double baseHp, double speed, int bounty, Color color, int radius) {
            this.baseHp = baseHp;
            this.speed = speed;
            this.bounty = bounty;
            this.color = color;
            this.radius = radius;
        }
    }

    public final Type type;
    public final double maxHp;
    public double hp;
    public double x, y;
    public boolean reachedEnd = false;
    /** Remaining slow effect: seconds left and speed multiplier. */
    public double slowTimer = 0;
    public double slowFactor = 1.0;

    private final List<Point2D.Double> path;
    private int nextWaypoint = 1;

    public Enemy(Type type, int wave, List<Point2D.Double> path) {
        this.type = type;
        // Enemies get tougher every wave.
        this.maxHp = type.baseHp * (1 + 0.22 * (wave - 1));
        this.hp = maxHp;
        this.path = path;
        this.x = path.get(0).x;
        this.y = path.get(0).y;
    }

    public boolean isDead() {
        return hp <= 0;
    }

    public int bounty() {
        return type.bounty;
    }

    public void applySlow(double seconds, double factor) {
        slowTimer = Math.max(slowTimer, seconds);
        slowFactor = Math.min(slowFactor, factor);
    }

    public void update(double dt) {
        if (slowTimer > 0) {
            slowTimer -= dt;
            if (slowTimer <= 0) {
                slowFactor = 1.0;
            }
        }
        double remaining = type.speed * slowFactor * dt;
        while (remaining > 0 && nextWaypoint < path.size()) {
            Point2D.Double target = path.get(nextWaypoint);
            double dx = target.x - x;
            double dy = target.y - y;
            double dist = Math.hypot(dx, dy);
            if (dist <= remaining) {
                x = target.x;
                y = target.y;
                remaining -= dist;
                nextWaypoint++;
            } else {
                x += dx / dist * remaining;
                y += dy / dist * remaining;
                remaining = 0;
            }
        }
        if (nextWaypoint >= path.size()) {
            reachedEnd = true;
        }
    }

    /** How far along the path this enemy is, used for "target the front-most" logic. */
    public double progress() {
        return nextWaypoint * 100000.0 - distanceToNextWaypoint();
    }

    private double distanceToNextWaypoint() {
        if (nextWaypoint >= path.size()) {
            return 0;
        }
        Point2D.Double target = path.get(nextWaypoint);
        return Math.hypot(target.x - x, target.y - y);
    }
}
