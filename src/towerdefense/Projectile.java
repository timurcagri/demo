package towerdefense;

import java.awt.Color;
import java.util.List;

/** A shot in flight. Homes in on its target; applies damage (and effects) on impact. */
public class Projectile {

    private static final double SPEED = 420; // pixels per second
    private static final double SPLASH_RADIUS = 45;

    public double x, y;
    public boolean done = false;

    private final Tower source;
    private final Enemy target;

    public Projectile(Tower source, Enemy target) {
        this.source = source;
        this.target = target;
        this.x = source.x;
        this.y = source.y;
    }

    public Color color() {
        return source.type.color;
    }

    public void update(double dt, List<Enemy> enemies) {
        if (target.isDead() || target.reachedEnd) {
            done = true;
            return;
        }
        double dx = target.x - x;
        double dy = target.y - y;
        double dist = Math.hypot(dx, dy);
        double step = SPEED * dt;
        if (dist <= step) {
            hit(enemies);
            done = true;
        } else {
            x += dx / dist * step;
            y += dy / dist * step;
        }
    }

    private void hit(List<Enemy> enemies) {
        double dmg = source.damage();
        switch (source.type) {
            case CANNON -> {
                for (Enemy e : enemies) {
                    if (!e.isDead() && Math.hypot(e.x - target.x, e.y - target.y) <= SPLASH_RADIUS) {
                        e.hp -= dmg;
                    }
                }
            }
            case FROST -> {
                target.hp -= dmg;
                target.applySlow(2.0, 0.45);
            }
            default -> target.hp -= dmg;
        }
    }
}
