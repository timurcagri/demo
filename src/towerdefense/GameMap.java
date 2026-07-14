package towerdefense;

import java.awt.Point;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;

/**
 * The game grid and the path enemies walk along.
 * The path is a list of waypoints in tile coordinates; enemies interpolate
 * between them in pixel space.
 */
public class GameMap {

    public static final int TILE = 40;
    public static final int COLS = 20;
    public static final int ROWS = 14;

    /** Waypoints in tile coordinates, entry to exit. */
    private final List<Point> waypoints = new ArrayList<>();
    private final boolean[][] pathTiles = new boolean[COLS][ROWS];

    public GameMap() {
        // A winding S-shaped path across the board.
        addWaypoint(0, 2);
        addWaypoint(6, 2);
        addWaypoint(6, 7);
        addWaypoint(2, 7);
        addWaypoint(2, 11);
        addWaypoint(11, 11);
        addWaypoint(11, 4);
        addWaypoint(15, 4);
        addWaypoint(15, 9);
        addWaypoint(19, 9);
        markPathTiles();
    }

    private void addWaypoint(int col, int row) {
        waypoints.add(new Point(col, row));
    }

    private void markPathTiles() {
        for (int i = 0; i < waypoints.size() - 1; i++) {
            Point a = waypoints.get(i);
            Point b = waypoints.get(i + 1);
            int dx = Integer.signum(b.x - a.x);
            int dy = Integer.signum(b.y - a.y);
            int x = a.x, y = a.y;
            pathTiles[x][y] = true;
            while (x != b.x || y != b.y) {
                x += dx;
                y += dy;
                pathTiles[x][y] = true;
            }
        }
    }

    public boolean isPath(int col, int row) {
        return inBounds(col, row) && pathTiles[col][row];
    }

    public boolean inBounds(int col, int row) {
        return col >= 0 && col < COLS && row >= 0 && row < ROWS;
    }

    /** Waypoints converted to pixel centers, for enemy movement. */
    public List<Point2D.Double> pixelWaypoints() {
        List<Point2D.Double> pts = new ArrayList<>();
        for (Point p : waypoints) {
            pts.add(new Point2D.Double(p.x * TILE + TILE / 2.0, p.y * TILE + TILE / 2.0));
        }
        return pts;
    }
}
