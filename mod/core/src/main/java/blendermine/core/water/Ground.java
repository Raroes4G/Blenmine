package blendermine.core.water;

/**
 * The blocks of a square of the world, as water meets them: what it cannot go through, what breaks, what holds. Counted
 * from the corner {@code x0, y0, z0}; rows along x, then z, then y.
 */
public final class Ground {
    /** The blocks on its side: {@link #CORE} in the middle are worked out, the others are there to know what is around. */
    public static final int CORE = 128, MARGIN = 64, N = CORE + 2 * MARGIN;

    /** Nothing goes through it along this axis: its shape covers the whole side of the block. */
    public static final int WALL_X = 1, WALL_Y = 2, WALL_Z = 4, SOLID = 7;
    /** Water of Minecraft; something, not air; one sees through it. */
    public static final int WATER = 8, THERE = 16, CLEAR = 32;
    /** What it takes to break it, from 1 to 3; 0 for what no wave breaks. */
    private static final int TOUGH = 6;
    /** Where its top is, in sixteenths, when it does not fill the height of its block; 0 otherwise. */
    private static final int TOP = 8;

    public final int x0, y0, z0, height;
    final short[] cells;
    /** The middle of some blocks is apart from the next one because of a mesh; null without any. */
    MeshWalls walls;

    public Ground(int x0, int y0, int z0, int height) {
        this.x0 = x0;
        this.y0 = y0;
        this.z0 = z0;
        this.height = height;
        cells = new short[N * N * height];
    }

    /** What to keep of a block, made once for each kind of block. */
    public static short cell(int walls, boolean water, boolean there, boolean clear, int tough, int top) {
        return (short) (walls | (water ? WATER : 0) | (there ? THERE : 0) | (clear ? CLEAR : 0) | tough << TOUGH | top << TOP);
    }

    public static int tough(int cell) {
        return cell >> TOUGH & 3;
    }

    public static double top(int cell) {
        int top = cell >> TOP & 15;
        return top == 0 ? 1 : top / 16.0;
    }

    /** Counted from the corner. */
    public void set(int x, int y, int z, short cell) {
        cells[(y * N + z) * N + x] = cell;
    }

    /** Counted from the corner. */
    public int get(int x, int y, int z) {
        return cells[(y * N + z) * N + x];
    }

    public void walls(MeshWalls walls) {
        this.walls = walls;
    }
}
