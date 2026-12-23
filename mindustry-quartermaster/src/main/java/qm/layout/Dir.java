package qm.layout;

/** The four directions, numbered like block rotations in the game: right, up, left, down. */
public final class Dir{
    public static final int[] DX = {1, 0, -1, 0}, DY = {0, 1, 0, -1};

    private Dir(){}

    public static int opposite(int d){
        return (d + 2) & 3;
    }

    /** Direction of a unit step. */
    public static int of(int dx, int dy){
        return dx > 0 ? 0 : dy > 0 ? 1 : dx < 0 ? 2 : 3;
    }
}
