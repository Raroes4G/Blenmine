package blendermine.core.water;

import java.util.Arrays;

/**
 * How far a place is from the open sea, over water and over land: high waves go past the shore, and lose their height on the
 * way. Worked out from the blocks alone, so that the game, the server and the drawing find the same.
 */
public final class Flood {
    /** Farther than this from the sea, no wave comes, in blocks. Over water, two blocks count for one. */
    public static final int REACH = 96;
    /** Blocks on the side of a tile. */
    public static final int TILE = 64;
    /** No water there, or no sea near. */
    public static final short NONE = Short.MIN_VALUE;
    /** For {@link Tile#far}. */
    public static final int NEVER = 255;

    /** The sea is at least this deep, in blocks. */
    public static final int DEPTH = 5;

    /** Blocks on the side of a cell; and how far the sea is from what is not, in cells. */
    static final int CELL = 2, WIDE = 4;
    private static final int MARGIN = 2 * REACH / CELL, SIDE = TILE / CELL, N = SIDE + 2 * MARGIN, CHUNK = 16 / CELL;
    /** The costs of a step, in fifths of a block: straight and diagonal, over land; half of it over water. */
    private static final int STRAIGHT = 10, DIAGONAL = 14, FAR = 1 << 20;

    /** What a chunk has, for each cell, in rows along x. */
    public record Columns(short[] water, boolean[] deep) {
        public static final int CELLS = CHUNK * CHUNK;

        /** @param deep the water, whose highest block is at {@code water}, is at least {@link #DEPTH} blocks deep */
        public Columns {}
    }

    public interface Chunks {
        /** Null where it is not known. */
        Columns columns(int cx, int cz);
    }

    /** The distances of {@link #TILE} x {@link #TILE} blocks. */
    public static final class Tile {
        public static final Tile EMPTY = new Tile(null, null);
        private final byte[] far;
        private final short[] sea;

        private Tile(byte[] far, short[] sea) {
            this.far = far;
            this.sea = sea;
        }

        public boolean empty() {
            return far == null;
        }

        /** All of it is the open sea, with nothing on it. */
        public boolean open() {
            for (int i = 0; far != null && i < far.length; i++) {
                if (far[i] != 0) {
                    return false;
                }
            }
            return far != null;
        }

        /** At a corner of the blocks, from 0 to {@link #TILE}: from the sea, in half blocks; {@link #NEVER} beyond its reach. */
        public int far(int x, int z) {
            return far == null ? NEVER : far[z * (TILE + 1) + x] & 255;
        }

        /** At a place between 0 and {@link #TILE}, in blocks; less than 0 beyond the reach of the sea. */
        public double distance(double x, double z) {
            int bx = Math.min((int) x, TILE - 1), bz = Math.min((int) z, TILE - 1);
            int a = far(bx, bz), b = far(bx + 1, bz), c = far(bx, bz + 1), d = far(bx + 1, bz + 1);
            return a == NEVER || b == NEVER || c == NEVER || d == NEVER ? -1 : Shore.between(a, b, c, d, x - bx, z - bz) / 2;
        }

        /** The highest block of the sea that is the nearest, for a block from 0 to {@link #TILE} - 1; or {@link #NONE}. */
        public int sea(int x, int z) {
            return sea == null ? NONE : sea[z / CELL * SIDE + x / CELL];
        }

        /** The same for a whole chunk, from 0 to 3; {@link #NONE} if no wave comes there. */
        public int chunk(int cx, int cz) {
            for (int i = 0; far != null && i < 256; i += 2) {
                int x = cx * 16 + (i & 15), z = cz * 16 + (i >> 4);
                if (far(x, z) != NEVER || far(x + 1, z + 1) != NEVER) {
                    return sea(x, z);
                }
            }
            return NONE;
        }

        public boolean same(Tile other) {
            return other != null && Arrays.equals(far, other.far) && Arrays.equals(sea, other.sea);
        }
    }

    private Flood() {}

    /** The tile from the block {@code tx * TILE, tz * TILE}. */
    public static Tile tile(Chunks chunks, int tx, int tz) {
        short[] sea = new short[N * N];
        byte[] kind = new byte[N * N]; // 0 land, 1 water, 2 deep, 3 not known
        boolean any = false;
        int from = -MARGIN / CHUNK, to = (SIDE + MARGIN) / CHUNK;
        for (int cz = from; cz < to; cz++) {
            for (int cx = from; cx < to; cx++) {
                Columns columns = chunks.columns(tx * (TILE / 16) + cx, tz * (TILE / 16) + cz);
                for (int i = 0; i < Columns.CELLS; i++) {
                    int at = ((cz - from) * CHUNK + i / CHUNK) * N + (cx - from) * CHUNK + i % CHUNK;
                    kind[at] = (byte) (columns == null ? 3 : columns.deep[i] ? 2 : columns.water[i] != NONE ? 1 : 0);
                    sea[at] = columns == null ? NONE : columns.water[i];
                    any |= kind[at] == 2;
                }
            }
        }
        if (!any) {
            return Tile.EMPTY;
        }
        // the sea: deep water, far from what is not
        int[] cost = new int[N * N];
        for (int i = 0; i < cost.length; i++) {
            cost[i] = kind[i] < 2 ? 0 : FAR;
        }
        spread(cost, null, null);
        any = false;
        for (int i = 0; i < cost.length; i++) {
            boolean open = kind[i] == 2 && cost[i] >= WIDE * STRAIGHT;
            cost[i] = open ? 0 : FAR;
            any |= open;
            if (!open) {
                sea[i] = NONE;
            }
        }
        if (!any) {
            return Tile.EMPTY;
        }
        spread(cost, kind, sea);
        spread(cost, kind, sea); // around capes
        byte[] far = new byte[(TILE + 1) * (TILE + 1)];
        any = false;
        for (int z = 0; z <= TILE; z++) {
            for (int x = 0; x <= TILE; x++) {
                // the middle of a cell is at an odd corner
                int x0 = MARGIN + (x + 1) / 2 - 1, x1 = MARGIN + x / 2, z0 = MARGIN + (z + 1) / 2 - 1, z1 = MARGIN + z / 2;
                int most = Math.max(Math.max(cost[z0 * N + x0], cost[z0 * N + x1]), Math.max(cost[z1 * N + x0], cost[z1 * N + x1]));
                double blocks = (cost[z0 * N + x0] + cost[z0 * N + x1] + cost[z1 * N + x0] + cost[z1 * N + x1]) / 20.0;
                boolean near = most < FAR && blocks <= REACH;
                far[z * (TILE + 1) + x] = (byte) (near ? (int) Math.round(blocks * 2) : NEVER);
                any |= near;
            }
        }
        if (!any) {
            return Tile.EMPTY;
        }
        short[] own = new short[SIDE * SIDE];
        for (int z = 0; z < SIDE; z++) {
            System.arraycopy(sea, (z + MARGIN) * N + MARGIN, own, z * SIDE, SIDE);
        }
        return new Tile(far, own);
    }

    /** Each cell gets the cheapest way from one of cost 0, and the height of the sea there. */
    private static void spread(int[] cost, byte[] kind, short[] sea) {
        int[] steps = {-1, -N - 1, -N, -N + 1};
        for (int way = 1; way >= -1; way -= 2) {
            for (int k = 1; k < N - 1; k++) {
                int z = way > 0 ? k : N - 1 - k;
                for (int j = 1; j < N - 1; j++) {
                    int at = z * N + (way > 0 ? j : N - 1 - j), best = cost[at];
                    if (best == 0) {
                        continue;
                    }
                    int half = kind != null && kind[at] != 0 ? 2 : 1, from = -1;
                    for (int s = 0; s < 4; s++) {
                        int next = at + steps[s] * way, sum = cost[next] + ((s & 1) == 0 ? STRAIGHT : DIAGONAL) / half;
                        if (sum < best) {
                            best = sum;
                            from = next;
                        }
                    }
                    if (from >= 0) {
                        cost[at] = best;
                        if (sea != null) {
                            sea[at] = sea[from];
                        }
                    }
                }
            }
        }
    }
}
