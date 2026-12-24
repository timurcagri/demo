package qm.layout;

import org.junit.jupiter.api.*;
import qm.model.*;

import static org.junit.jupiter.api.Assertions.*;

/** Belts are drawn on a grid that is ten tiles wide; a tile is x + 10 * y. */
class LineTest{
    private static final int W = 10;

    /** A line from a list of tiles, and the tile or constant where it ends. Steps of more than one tile are bridges. */
    private static Line line(int join, int... tiles){
        byte[] dirs = new byte[tiles.length], roles = new byte[tiles.length];
        for(int i = 0; i < tiles.length; i++){
            int to = i + 1 < tiles.length ? tiles[i + 1] : join, dx = to < 0 ? 0 : to % W - tiles[i] % W, dy = to < 0 ? 0 : to / W - tiles[i] / W;
            dirs[i] = to < 0 ? dirs[i - 1] : (byte)Dir.of(dx, dy);
            if(Math.abs(dx) + Math.abs(dy) > 1){
                roles[i] = Line.BRIDGE_IN;
                roles[i + 1] = Line.BRIDGE_OUT;
            }
        }
        return new Line(tiles, dirs, roles, join);
    }

    @Test
    void acceptsOrdinaryLines(){
        assertTrue(line(Line.CORE, 11, 12, 13, 23, 33).isSimple(W));
        assertTrue(line(34, 11, 12, 13, 23, 33).isSimple(W));
        assertTrue(line(Line.CORE, 11, 14, 15, 25).isSimple(W));
    }

    @Test
    void refusesLoops(){
        assertFalse(line(Line.CORE, 11, 12, 22, 21, 11).isSimple(W), "a tile that is passed twice");
        assertFalse(line(11, 11, 12, 22, 21).isSimple(W), "a line that ends in itself");
    }

    @Test
    void refusesToComeBackBesideTheEndOfABridge(){
        //from 11 over a bridge to 14, and back to 24 right above its end, where the items would take a short cut
        assertFalse(line(Line.CORE, 11, 14, 15, 16, 26, 25, 24, 34).isSimple(W));
        //one row further up there is nothing wrong with it
        assertTrue(line(Line.CORE, 11, 14, 15, 16, 26, 36, 35, 34, 44).isSimple(W));
    }

    @Test
    void canBeCutOff(){
        Line l = line(Line.CORE, 11, 14, 15, 16);
        l.only = 3;
        Line rest = l.from(1);
        assertArrayEquals(new int[]{15, 16}, rest.tiles, "the end of a bridge is of no use without its beginning");
        assertEquals(3, rest.only);
        assertNull(l.from(4));
    }
}
