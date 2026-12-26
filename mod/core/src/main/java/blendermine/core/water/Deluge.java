package blendermine.core.water;

import blendermine.core.water.Water.Key;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * What high waves do to a square of the world, from the beginning to the end of their {@link Story}: where the water gets in
 * and when, where it stays once the wave is gone, what breaks and when. Worked out once, from the blocks and the meshes as
 * they are without any wave; the state at a moment is then only a matter of comparing times, so that to go back in the
 * timeline undoes everything.
 *
 * <p>Water goes from a block to the next if nothing is between them and if the wave is high enough there at that moment.
 * What has no way in stays dry.
 */
public final class Deluge {
    private static final int N = Ground.N, CORE = Ground.CORE, MARGIN = Ground.MARGIN, LAYER = N * N;
    /** Times are counted in parts of a second. */
    private static final int TICK = 64, NEVER = Short.MAX_VALUE;
    /** The waves are looked at every so many blocks. */
    private static final int GRID = 4, G = N / GRID + 1;
    /** Less water than this over the ground is none, in blocks. */
    static final double FILM = 0.1;
    /** Once a hollow is full, the water over it catches up with the wave this fast, in blocks per second. */
    public static final double AFTER = 24;
    /** The surface of still water in its block. */
    public static final double STILL = 8 / 9.0;
    /** Shallower than this, a hollow does not keep its water, in blocks. */
    private static final double SHALLOW = 0.35;
    /** For a hold that keeps nothing; and the ceiling of what has none. */
    public static final float NONE = -1e6F, OPEN = 1e6F;
    /** How high a wave has to be to break what is weak (glass, plants), what is light (wool, leaves), and wood, in blocks. */
    private static final double[] NEED = {0, 4.5, 6, 8};
    private static final int[][] WAYS = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}, {0, 1, 0}};
    /** For {@link Result#walls}: which way the dry side is. The order of {@link #WAYS}. */
    public static final int EAST = 0, WEST = 1, SOUTH = 2, NORTH = 3, DOWN = 4, UP = 5;

    /** How far the sea is, and how high: for the square of the {@link Ground}, counted from its corner. */
    public interface Sea {
        /** In blocks; less than 0 beyond its reach. */
        double far(double x, double z);

        /** The highest block of its water in the world, or {@link Flood#NONE}. */
        int level(int x, int z);
    }

    // ---------------------------------------------------------------- what is found

    /**
     * The places the water gets to, in the middle square. In a column, from {@code first[column]}: each is the room between a
     * floor and a ceiling. Its water is at {@code min(max(wave, stays), risen)}: see {@link #risen}.
     */
    public static final class Result {
        /** The corner of the middle square, in the world. */
        public final int x0, z0;
        public final int[] first = new int[CORE * CORE + 1];
        public int count;
        /** Heights in the world. */
        public float[] floor = new float[1024], ceiling = new float[1024];
        /** Where the water stays, from where it rises, when it starts (in seconds), how fast; then the same at the corners (-x -z, -x +z, +x +z, +x -z). */
        public float[] hold = new float[1024 * 20];
        /** Parts of the block, where a mesh cuts it: row by row along x, 8 by 8; 0 for all of it. And the ground under them. */
        public long[] part = new long[1024];
        public float[][] under = new float[1024][];
        /** Not a place of its own: the rest of one, cut by a mesh. */
        public boolean[] rest = new boolean[1024];
        /** The column of each place. */
        public int[] columns = new int[1024];
        /** Section of the world -> its walls: where they are in {@link #walls}. */
        private java.util.Map<Long, int[]> wallsIn;
        /** Columns where the water of the world at the height of the sea is the sea, and follows its waves. */
        public final boolean[] sea = new boolean[CORE * CORE];
        /** What one sees the water through: place, way, height of the block, three by three. */
        public int[] walls = new int[0];
        /** What breaks, the first first: when (in seconds), and where in the world. */
        public float[] when = new float[0];
        public int[] broken = new int[0];
        /** How long it took, in milliseconds. */
        public long spent;

        Result(int x0, int z0) {
            this.x0 = x0;
            this.z0 = z0;
        }

        /** Where no wave comes. */
        public static Result nothing(int x0, int z0) {
            return new Result(x0, z0);
        }

        /** Nobody sees a difference. */
        public boolean same(Result other) {
            return count == other.count && Arrays.equals(sea, other.sea) && Arrays.equals(when, other.when) && Arrays.equals(broken, other.broken) && Arrays.equals(hold, other.hold)
                    && Arrays.equals(floor, other.floor) && Arrays.equals(ceiling, other.ceiling) && Arrays.equals(walls, other.walls) && Arrays.equals(part, other.part)
                    && Arrays.deepEquals(under, other.under);
        }

        /** Nothing but the open sea. */
        public static Result sea(int x0, int z0) {
            Result out = new Result(x0, z0);
            Arrays.fill(out.sea, true);
            return out;
        }

        public boolean empty() {
            return count == 0 && when.length == 0;
        }

        /** How many blocks are broken at a moment: the first ones. */
        public int broken(double time) {
            int low = 0, high = when.length;
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (when[middle] <= time) {
                    low = middle + 1;
                } else {
                    high = middle;
                }
            }
            return low;
        }

        public int column(int worldX, int worldZ) {
            int x = worldX - x0, z = worldZ - z0;
            return x < 0 || z < 0 || x >= CORE || z >= CORE ? -1 : z * CORE + x;
        }

        /** The place that has this height, or whose floor is just over it; or -1. */
        public int at(int worldX, double y, int worldZ) {
            int column = column(worldX, worldZ);
            for (int i = column < 0 ? 0 : first[column]; column >= 0 && i < first[column + 1]; i++) {
                if (!rest[i] && y >= floor[i] - 0.6 && y < ceiling[i]) {
                    return i;
                }
            }
            return -1;
        }

        /** The waves go over the water whose highest block is this one: a pond on their way. */
        public boolean over(int worldX, int y, int worldZ) {
            int column = column(worldX, worldZ);
            for (int i = column < 0 || sea[column] ? count : first[column]; i < count && i < first[column + 1]; i++) {
                if (!rest[i] && Math.abs(floor[i] - y - STILL) < 0.15) {
                    return true;
                }
            }
            return false;
        }

        /** The height of the water of a place under a wave of this height. */
        public double level(int place, double wave, double time) {
            int h = place * 20;
            return Math.min(Math.max(wave, hold[h]), risen(place, time));
        }

        /**
         * How high the water of a place may be at a moment: it comes from its bottom, at its own speed until the hollow is
         * full. That speed says nothing of the waves that go over it later. The same as in {@code water.vsh} and {@code water.py}.
         */
        public double risen(int place, double time) {
            int h = place * 20;
            double comes = hold[h + 1] + hold[h + 3] * (time - hold[h + 2]), over = comes - hold[h];
            return hold[h] == NONE || over <= 0 ? comes : hold[h] + over * Math.max(1, AFTER / hold[h + 3]);
        }

        /** The walls of the section from the blocks {@code 16 * x, 16 * y, 16 * z}: where they start in {@link #walls}. */
        public synchronized int[] walls(int x, int y, int z) {
            if (wallsIn == null) {
                Map<Long, Ints> found = new HashMap<>();
                for (int i = 0; i < walls.length; i += 3) {
                    int column = columns[walls[i]];
                    found.computeIfAbsent(section(x0 + column % CORE >> 4, walls[i + 2] >> 4, z0 + column / CORE >> 4), key -> new Ints(16)).add(i);
                }
                wallsIn = new HashMap<>();
                found.forEach((key, list) -> wallsIn.put(key, Arrays.copyOf(list.data, list.size)));
            }
            return wallsIn.getOrDefault(section(x, y, z), NOTHING);
        }

        /** The sections of a chunk, counted from {@code lowest}, that have some of it to draw: a bit for each. */
        public synchronized long sections(int cx, int cz, int lowest) {
            if (sections == null) {
                sections = new long[CORE * CORE / 256];
                base = lowest;
                for (int i = 0; i < count; i++) {
                    float anchor = hold[i * 20] != NONE ? hold[i * 20] : levels[columns[i]];
                    if (anchor != Flood.NONE) {
                        mark(columns[i], (int) Math.floor(anchor));
                    }
                }
                for (int i = 0; i < walls.length; i += 3) {
                    mark(columns[walls[i]], walls[i + 2]);
                }
            }
            int x = cx - (x0 >> 4), z = cz - (z0 >> 4);
            return x < 0 || z < 0 || x >= CORE / 16 || z >= CORE / 16 ? 0 : sections[z * (CORE / 16) + x];
        }

        private void mark(int column, int y) {
            int bit = (y >> 4) - base;
            if (bit >= 0 && bit < 64) {
                sections[column / CORE / 16 * (CORE / 16) + column % CORE / 16] |= 1L << bit;
            }
        }

        private long[] sections;
        private int base;
        /** The highest block of the sea for each column, in the world. */
        final short[] levels = new short[CORE * CORE];
        private static final int[] NOTHING = {};

        private static long section(int x, int y, int z) {
            return (long) x << 40 ^ (long) (z & 0xFFFFFF) << 16 ^ y & 0xFFFF;
        }

        /** It stays for long, and there are many. */
        private void trim() {
            columns = Arrays.copyOf(columns, count);
            floor = Arrays.copyOf(floor, count);
            ceiling = Arrays.copyOf(ceiling, count);
            hold = Arrays.copyOf(hold, count * 20);
            part = Arrays.copyOf(part, count);
            under = Arrays.copyOf(under, count);
            rest = Arrays.copyOf(rest, count);
        }

        private int add(int column, float floor, float ceiling) {
            if (count == this.floor.length) {
                int more = count * 2;
                columns = Arrays.copyOf(columns, more);
                this.floor = Arrays.copyOf(this.floor, more);
                this.ceiling = Arrays.copyOf(this.ceiling, more);
                hold = Arrays.copyOf(hold, more * 20);
                part = Arrays.copyOf(part, more);
                under = Arrays.copyOf(under, more);
                rest = Arrays.copyOf(rest, more);
            }
            columns[count] = column;
            this.floor[count] = floor;
            this.ceiling[count] = ceiling;
            return count++;
        }
    }

    // ---------------------------------------------------------------- the waves

    /** A list of numbers that grows. */
    private static final class Ints {
        int[] data;
        int size;

        Ints(int size) {
            data = new int[size];
        }

        void add(int value) {
            if (size == data.length) {
                data = Arrays.copyOf(data, size * 2);
            }
            data[size++] = value;
        }
    }

    private final Ground ground;
    private final short[] cells;
    private final MeshWalls walls;
    private final int height, size;
    private final Sea sea;
    private final float strength;
    private final boolean keeps;
    private final int steps, end;
    private final double perStep, rise;
    /** The wave over the sea at each point of the grid, at each step; how high it is from hollow to crest. */
    private final float[][] up, hit;
    private final float[] most;
    /** The highest block of the sea, counted from the lowest one. */
    private final short[] level = new short[LAYER];
    /** When the water gets somewhere, and when what is there is gone. */
    private short[] time;
    private final short[] gone;
    /** The highest block of each column that covers what is under it. */
    private final short[] cover = new short[LAYER];
    /** Nothing but the sea: no need to look at what is over it. */
    private final boolean[] plain = new boolean[LAYER];
    private final boolean onlySea;
    private Ints[] queue;
    private final Ints breaks = new Ints(256);

    private Deluge(Ground ground, Story story, Sea sea) {
        this.ground = ground;
        this.sea = sea;
        cells = ground.cells;
        walls = ground.walls == null || ground.walls.empty() ? null : ground.walls;
        height = ground.height;
        size = cells.length;
        strength = story.most(Key.BREAK);
        keeps = story.most(Key.KEEP) >= 0.5F;
        steps = story.steps();
        perStep = story.step() * TICK;
        end = (int) Math.min(NEVER - 1, story.length * TICK);
        up = new float[steps][];
        hit = new float[steps][];
        most = new float[G * G];
        rise = 6 + 0.5 * Math.min(60, story.most(Key.WAVE_HEIGHT));
        gone = new short[size];
        Arrays.fill(gone, (short) NEVER);
        boolean all = walls == null;
        for (int column = 0; column < LAYER; column++) {
            int x = column % N, z = column / N, sea0 = sea.level(x, z) == Flood.NONE ? Flood.NONE : sea.level(x, z) - ground.y0;
            level[column] = (short) (sea0 < 0 || sea0 >= height ? Flood.NONE : sea0);
            int top = height - 1;
            while (top > 0 && (cells[top * LAYER + column] & Ground.WALL_Y) == 0) {
                top--;
            }
            cover[column] = (short) top;
            boolean open = isSea(column);
            for (int y = level[column] + 1; open && y < height; y++) {
                open = cells[y * LAYER + column] == 0;
            }
            plain[column] = open;
            all &= open;
        }
        onlySea = all;
        if (!all) {
            waves(story);
        }
    }

    /** The water at the height of the sea, where the sea may come. */
    private boolean isSea(int column) {
        return level[column] != Flood.NONE && sea.far(column % N + 0.5, column / N + 0.5) >= 0 && (cells[level[column] * LAYER + column] & Ground.WATER) != 0;
    }

    /** What the waves of a story do to a square. Any thread; takes a while. */
    public static Result work(Ground ground, Story story, Sea sea) {
        long begin = System.nanoTime();
        Deluge work = new Deluge(ground, story, sea);
        Result out = new Result(ground.x0 + MARGIN, ground.z0 + MARGIN);
        boolean any = false;
        if (work.onlySea) { // no land in sight
            Arrays.fill(out.sea, true);
            return out;
        }
        for (float one : work.most) {
            any |= one > FILM;
        }
        if (any) {
            work.spread();
            if (work.breaks.size > 0 && work.fall()) {
                work.spread(); // what fell has opened new ways
                work.fall();
            }
            work.places(out);
            work.debris(out);
        }
        out.spent = (System.nanoTime() - begin) / 1_000_000;
        return out;
    }

    private void waves(Story story) {
        for (int k = 0; k < steps; k++) {
            WaterState state = story.at(k);
            boolean on = state.on(Key.ENABLED) && state.surge > 0;
            up[k] = new float[G * G];
            hit[k] = new float[G * G];
            for (int i = 0; i < G * G; i++) {
                int x = i % G * GRID, z = i / G * GRID;
                double far = sea.far(x, z), wx = ground.x0 + x, wz = ground.z0 + z;
                if (!on || far < 0 || !state.covers(wx, wz)) {
                    up[k][i] = -1000;
                    continue;
                }
                double open = state.open(0, far);
                up[k][i] = (float) state.offset(wx, wz, open);
                hit[k][i] = (float) (state.get(Key.WAVE_HEIGHT) * open);
                most[i] = Math.max(most[i], up[k][i]);
            }
        }
    }

    private static double between(float[] grid, int x, int z) {
        int gx = x / GRID, gz = z / GRID, i = gz * G + gx;
        double fx = (x - gx * GRID + 0.5) / GRID, fz = (z - gz * GRID + 0.5) / GRID;
        return (grid[i] * (1 - fx) + grid[i + 1] * fx) * (1 - fz) + (grid[i + G] * (1 - fx) + grid[i + G + 1] * fx) * fz;
    }

    /** The highest the waves get around a column, over the sea. */
    private double highest(int column) {
        int g = column / N / GRID * G + column % N / GRID;
        return Math.max(Math.max(most[g], most[g + 1]), Math.max(most[g + G], most[g + G + 1]));
    }

    /** The first moment, from this one, when the wave is as high as this over a column, and strong enough; or {@link #NEVER}. */
    private int reaches(int column, double y, int from, double need) {
        if (level[column] == Flood.NONE) {
            return NEVER;
        }
        double wanted = y - level[column] - STILL;
        if (highest(column) < wanted) {
            return NEVER;
        }
        int x = column % N, z = column / N;
        double before = Double.NaN;
        for (int k = (int) (from / perStep); k < steps; k++) {
            double here = between(up[k], x, z);
            if (here >= wanted && (need <= 0 || between(hit[k], x, z) * strength >= need)) {
                double late = before < wanted ? (here - wanted) / (here - before) : 0; // it was so a little before this step
                return Math.min(end, Math.max(from, (int) Math.ceil((k - late) * perStep)));
            }
            before = here;
        }
        return NEVER;
    }

    // ---------------------------------------------------------------- the water gets in

    /** Some things hold a little longer than others of the same kind. */
    private static int chance(int cell, int below) {
        int h = cell * 0x9E3779B1;
        return ((h ^ h >>> 15) * 0x85EBCA6B >>> 16 & 0xFFFF) * below >> 16;
    }

    /** When the wave that touches something at this moment breaks it. */
    private int strike(int cell, int from, boolean outside) {
        int tough = Ground.tough(cells[cell]);
        if (tough == 0 || strength <= 0) {
            return NEVER;
        }
        int column = cell % LAYER, y = cell / LAYER;
        if (!outside && y < level[column] - 2) {
            return NEVER; // deep under the ground, the water comes slowly
        }
        int found = reaches(column, y + 0.25, from, NEED[tough] * (outside ? 1 : 1.6));
        return found == NEVER ? NEVER : Math.min(end, found + 2 + chance(cell, 16 * tough));
    }

    private void push(int cell, int when) {
        if (when < time[cell]) {
            time[cell] = (short) when;
            if (queue[when] == null) {
                queue[when] = new Ints(16);
            }
            queue[when].add(cell);
        }
    }

    private void breaks(int cell, int when) {
        if (when < gone[cell]) {
            if (gone[cell] == NEVER) {
                breaks.add(cell);
            }
            gone[cell] = (short) when;
        }
    }

    /** From the sea, block by block, the earliest first. */
    private void spread() {
        time = new short[size];
        Arrays.fill(time, (short) NEVER);
        queue = new Ints[end + 1];
        for (int column = 0; column < LAYER; column++) {
            if (isSea(column) && (sea.far(column % N + 0.5, column / N + 0.5) < NEAR || enters(column))) {
                push(level[column] * LAYER + column, 0);
            }
        }
        for (int now = 0; now <= end; now++) {
            for (int i = 0; queue[now] != null && i < queue[now].size; i++) { // it may grow meanwhile
                int cell = queue[now].data[i];
                if (time[cell] == now) {
                    from(cell, now);
                }
            }
            queue[now] = null;
        }
        queue = null;
    }

    /** The sea begins this near of its middle, in blocks: that of a river may be a few blocks wide. */
    private static final double NEAR = 1;

    /** On the side of the square, water that comes from the sea outside of it: further inside, the sea is farther. */
    private boolean enters(int column) {
        int x = column % N, z = column / N, ix = x == 0 ? 3 : x == N - 1 ? N - 4 : x, iz = z == 0 ? 3 : z == N - 1 ? N - 4 : z;
        if (ix == x && iz == z) {
            return false;
        }
        double inside = sea.far(ix + 0.5, iz + 0.5);
        return isSea(iz * N + ix) && inside > sea.far(x + 0.5, z + 0.5);
    }

    private void from(int cell, int now) {
        int column = cell % LAYER, x = column % N, z = column / N, y = cell / LAYER, here = cells[cell];
        boolean outside = y > cover[column];
        if ((here & Ground.THERE) != 0 && gone[cell] > now) {
            int when = strike(cell, now, outside);
            if (when != NEVER) {
                breaks(cell, when);
            }
        }
        boolean open = plain[column] && time[level[column] * LAYER + column] == 0 && !shore(x, z); // nothing but the sea around, not a pond as high as it
        for (int way = 0; way < (open ? 4 : 6); way++) {
            int nx = x + WAYS[way][0], ny = y + WAYS[way][1], nz = z + WAYS[way][2];
            if (nx < 0 || nz < 0 || ny < 0 || nx >= N || nz >= N || ny >= height) {
                continue;
            }
            int above = nz * N + nx, next = ny * LAYER + above, axis = way < 2 ? 0 : way < 4 ? 2 : 1, bit = 1 << axis, there = cells[next], when = now;
            if (walls != null && walls.between(way == WEST || way == NORTH || way == DOWN ? next : cell, axis)) {
                continue;
            }
            if ((there & Ground.WATER) != 0) {
                if (ny == level[above] && ny == y && (here & Ground.WATER) != 0 && isSea(above)) {
                    push(next, now); // the sea goes on
                }
                continue;
            }
            if (open) {
                continue;
            }
            if ((here & bit) != 0 && gone[cell] > when) {
                if (gone[cell] == NEVER) {
                    continue;
                }
                when = gone[cell];
            }
            boolean under = ny <= cover[above];
            if ((there & bit) != 0 || (there & Ground.SOLID) == Ground.SOLID) {
                if (gone[next] > when) {
                    int broken = strike(next, when, outside || !under);
                    if (broken != NEVER) {
                        breaks(next, broken);
                    }
                }
                if (gone[next] == NEVER) {
                    continue;
                }
                when = Math.max(when, gone[next]);
            }
            when = reaches(above, ny + FILM + 0.02, when, 0);
            if (when != NEVER) {
                push(next, Math.min(end, when + (outside && !under ? 1 : way == DOWN ? 2 : way == UP ? 3 : 5)));
            }
        }
    }

    /** Something else than the sea is next to it. */
    private boolean shore(int x, int z) {
        for (int i = 0; i < 9; i++) {
            int nx = Math.clamp(x + i % 3 - 1, 0, N - 1), nz = Math.clamp(z + i / 3 - 1, 0, N - 1);
            if (!plain[nz * N + nx]) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- what falls

    /** What nothing holds any more goes too. True if some of it was not broken by the wave itself. */
    private boolean fall() {
        // what the ground holds: hard blocks, from one to the next
        byte[] held = new byte[size]; // 1 ground, 2 held for good, 3 was held before the wave
        Ints list = new Ints(1 << 16);
        for (int column = 0; column < LAYER; column++) {
            int x = column % N, z = column / N;
            boolean side = x == 0 || z == 0 || x == N - 1 || z == N - 1;
            for (int y = 0; y < (side ? height : 1); y++) {
                int cell = y * LAYER + column;
                if ((cells[cell] & Ground.THERE) != 0 && (y == 0 || Ground.tough(cells[cell]) == 0)) {
                    held[cell] = 1;
                    list.add(cell);
                }
            }
        }
        for (int i = 0; i < list.size; i++) {
            around(list.data[i], true, next -> {
                if (held[next] == 0 && (cells[next] & Ground.THERE) != 0 && Ground.tough(cells[next]) == 0) {
                    held[next] = 1;
                    list.add(next);
                }
            });
        }
        // then what is on it, as long as it does not break
        int hard = list.size;
        Ints late = new Ints(1024);
        for (int i = 0; i < list.size; i++) {
            around(list.data[i], i < hard, next -> {
                if (held[next] == 0 && (cells[next] & Ground.THERE) != 0) {
                    if (gone[next] == NEVER) {
                        held[next] = 2;
                        list.add(next);
                    } else {
                        held[next] = 3;
                        late.add(next);
                    }
                }
            });
        }
        // the rest holds as long as its best support, the one that goes last
        short[] until = new short[size];
        Arrays.fill(until, (short) -1);
        Ints[] byTime = new Ints[end + 1];
        for (int i = 0; i < late.size; i++) {
            until(late.data[i], gone[late.data[i]], until, byTime);
        }
        boolean[] any = new boolean[1];
        for (int now = end; now >= 0; now--) {
            int moment = now;
            for (int i = 0; byTime[now] != null && i < byTime[now].size; i++) {
                int cell = byTime[now].data[i];
                if (until[cell] != now) {
                    continue;
                }
                if (gone[cell] > now + 24) {
                    any[0] |= gone[cell] == NEVER;
                    breaks(cell, Math.min(end, now + 3 + chance(cell, 20)));
                }
                around(cell, false, next -> {
                    if ((cells[next] & Ground.THERE) != 0 && (held[next] == 0 || held[next] == 3)) {
                        int holds = Math.min(moment, gone[next]);
                        if (holds > until[next]) {
                            held[next] = 3;
                            until(next, holds, until, byTime);
                        }
                    }
                });
            }
            byTime[now] = null;
        }
        return any[0];
    }

    private static void until(int cell, int when, short[] until, Ints[] byTime) {
        until[cell] = (short) when;
        if (byTime[when] == null) {
            byTime[when] = new Ints(16);
        }
        byTime[when].add(cell);
    }

    private void around(int cell, boolean sides, IntConsumer found) {
        int x = cell % N, z = cell / N % N, y = cell / LAYER;
        if (sides) {
            for (int[] way : WAYS) {
                int nx = x + way[0], ny = y + way[1], nz = z + way[2];
                if (nx >= 0 && nz >= 0 && ny >= 0 && nx < N && nz < N && ny < height) {
                    found.accept((ny * N + nz) * N + nx);
                }
            }
            return;
        }
        for (int ny = Math.max(0, y - 1); ny <= Math.min(height - 1, y + 1); ny++) {
            for (int nz = Math.max(0, z - 1); nz <= Math.min(N - 1, z + 1); nz++) {
                for (int nx = Math.max(0, x - 1); nx <= Math.min(N - 1, x + 1); nx++) {
                    int next = (ny * N + nz) * N + nx;
                    if (next != cell) {
                        found.accept(next);
                    }
                }
            }
        }
    }

    private void debris(Result out) {
        long[] sorted = new long[breaks.size];
        int n = 0;
        for (int i = 0; i < breaks.size; i++) {
            int cell = breaks.data[i], x = cell % N - MARGIN, z = cell / N % N - MARGIN;
            if (x >= 0 && z >= 0 && x < CORE && z < CORE) {
                sorted[n++] = (long) gone[cell] << 32 | cell;
            }
        }
        Arrays.sort(sorted, 0, n);
        out.when = new float[n];
        out.broken = new int[n * 3];
        for (int i = 0; i < n; i++) {
            int cell = (int) sorted[i];
            out.when[i] = (sorted[i] >> 32) / (float) TICK;
            out.broken[i * 3] = ground.x0 + cell % N;
            out.broken[i * 3 + 1] = ground.y0 + cell / LAYER;
            out.broken[i * 3 + 2] = ground.z0 + cell / N % N;
        }
    }

    // ---------------------------------------------------------------- the rooms between floors and ceilings

    /** What a place is. */
    private static final byte INSIDE = 0, SEA = 1, SKY = 2;

    /** The places of each column; the lowest block of each, the first over it, when water comes, its floor. */
    private final int[] first = new int[LAYER + 1];
    private int[] low = new int[LAYER * 2], high = new int[LAYER * 2], start = new int[LAYER * 2], columnOf = new int[LAYER * 2];
    private float[] bottom = new float[LAYER * 2];
    private byte[] kind = new byte[LAYER * 2];
    private int places;
    /** The hollow each place is in, and what each is: see {@link Result#hold}. 0 for none. */
    private int[] basin;
    private final List<float[]> basins = new ArrayList<>();

    /** What is left of a block once everything is broken. */
    private int after(int cell) {
        return gone[cell] == NEVER ? cells[cell] : 0;
    }

    private void place(int column, int from, int to, float floor, byte kind) {
        if (places == low.length) {
            int more = places * 2;
            low = Arrays.copyOf(low, more);
            high = Arrays.copyOf(high, more);
            start = Arrays.copyOf(start, more);
            columnOf = Arrays.copyOf(columnOf, more);
            bottom = Arrays.copyOf(bottom, more);
            this.kind = Arrays.copyOf(this.kind, more);
        }
        int soon = NEVER;
        for (int y = from; y < to; y++) {
            soon = Math.min(soon, time[y * LAYER + column]);
        }
        low[places] = from;
        high[places] = to;
        start[places] = soon;
        columnOf[places] = column;
        bottom[places] = floor;
        this.kind[places++] = kind;
    }

    private void places(Result out) {
        for (int column = 0; column < LAYER; column++) {
            first[column] = places;
            int from = -1;
            float floor = 0;
            boolean water = false;
            for (int y = 0; y <= height; y++) {
                int cell = y * LAYER + column, now = y == height ? Ground.SOLID : after(cell);
                boolean cut = walls != null && y > 0 && y < height && walls.between(cell - LAYER, 1), closed = (now & (Ground.WATER | Ground.WALL_Y)) != 0;
                if (from >= 0 && (closed || cut)) {
                    place(column, from, y, floor, water ? SEA : y == height ? SKY : INSIDE);
                    from = -1;
                }
                if (closed) {
                    water = y < height && (now & Ground.WATER) != 0 && y == level[column] && time[cell] == 0;
                    floor = y + (float) ((now & Ground.WATER) != 0 ? STILL : Ground.top(now));
                } else if (from < 0) {
                    from = y;
                    if (cut) {
                        water = false;
                        floor = walls.floor(cell - LAYER); // between the middles of the two blocks
                        floor = Float.isNaN(floor) ? y : floor;
                    }
                }
            }
        }
        first[LAYER] = places;
        basin = new int[places];
        basins.add(null);
        if (keeps) {
            hollows(narrow(spill(true)));
        }
        write(out);
    }

    private interface Neighbour {
        /** @param sill what the water has to be over to go through */
        void at(int place, float sill);
    }

    /** The lowest block through which water goes from a place to one next to it, or -1. */
    private int passage(int a, int b) {
        int columnA = columnOf[a], columnB = columnOf[b], lower = Math.min(columnA, columnB);
        boolean alongX = Math.abs(columnA - columnB) == 1;
        int bit = alongX ? Ground.WALL_X : Ground.WALL_Z;
        for (int y = Math.max(low[a], low[b]), to = Math.min(high[a], high[b]); y < to; y++) {
            if ((after(y * LAYER + columnA) & bit) == 0 && (after(y * LAYER + columnB) & bit) == 0
                    && (walls == null || !walls.between(y * LAYER + lower, alongX ? 0 : 2))) {
                return y;
            }
        }
        return -1;
    }

    private void neighbours(int place, Neighbour found) {
        int x = columnOf[place] % N, z = columnOf[place] / N;
        for (int way = 0; way < 4; way++) {
            int nx = x + WAYS[way][0], nz = z + WAYS[way][2];
            if (nx < 0 || nz < 0 || nx >= N || nz >= N) {
                continue;
            }
            int other = nz * N + nx;
            for (int b = first[other]; b < first[other + 1]; b++) {
                int y = low[b] < high[place] && high[b] > low[place] ? passage(place, b) : -1;
                if (y >= 0) {
                    float sill = Math.max(bottom[place], bottom[b]);
                    double mesh = walls == null ? Double.NaN : walls.sill(y * LAYER + Math.min(other, columnOf[place]), way < 2 ? 0 : 2, y);
                    found.at(b, !Double.isNaN(mesh) ? Math.max(sill, (float) mesh) : y > low[place] && y > low[b] ? Math.max(sill, y) : sill);
                }
            }
        }
    }

    // ---------------------------------------------------------------- where it stays

    private static final int UNIT = 16;

    /** Most places of a hollow on the side of the square that it may go on beyond: a ditch, not a valley. */
    private static final int NARROW = 16;

    /** On the side of the square, open to the sky. */
    private boolean side(int place) {
        int x = columnOf[place] % N, z = columnOf[place] / N;
        return kind[place] == SKY && (x == 0 || z == 0 || x == N - 1 || z == N - 1);
    }

    /**
     * A long ditch goes on beyond the side of the square, and the water would seem to leave by it: it stays if the ditch is
     * narrow there and holds no water of its own (a river goes somewhere). Otherwise its far end, out of reach of the waves,
     * stayed dry under a full one.
     */
    private float[] narrow(float[] spill) {
        float[] closed = spill(false);
        int[] group = new int[places];
        Ints list = new Ints(256);
        int number = 0;
        for (int i = 0; i < places; i++) {
            if (group[i] != 0 || kind[i] == SEA || Float.isInfinite(closed[i]) || closed[i] <= spill[i] + 0.02F) {
                continue;
            }
            float top = closed[i];
            int sides = 0, mark = ++number;
            boolean river = false;
            list.size = 0;
            list.add(i);
            group[i] = mark;
            for (int k = 0; k < list.size; k++) {
                int place = list.data[k];
                if (side(place)) {
                    sides++;
                    river |= low[place] > 0 && (cells[(low[place] - 1) * LAYER + columnOf[place]] & Ground.WATER) != 0;
                }
                neighbours(place, (next, sill) -> {
                    if (group[next] == 0 && kind[next] != SEA && Math.abs(closed[next] - top) < 0.07F && sill < top - 0.02F) {
                        group[next] = mark;
                        list.add(next);
                    }
                });
            }
            if (sides > 0 && sides <= NARROW && !river) {
                for (int k = 0; k < list.size; k++) {
                    spill[list.data[k]] = Math.max(spill[list.data[k]], closed[list.data[k]]);
                }
            }
        }
        return spill;
    }

    /** The height above which the water of each place finds a way to the sea, or out of the square if it may. */
    private float[] spill(boolean out) {
        float[] spill = new float[places];
        Arrays.fill(spill, Float.POSITIVE_INFINITY);
        Ints[] levels = new Ints[(height + 2) * UNIT];
        for (int i = 0; i < places; i++) {
            if (kind[i] == SEA || out && side(i)) {
                spill(i, bottom[i], spill, levels);
            }
        }
        for (int h = 0; h < levels.length; h++) {
            for (int k = 0; levels[h] != null && k < levels[h].size; k++) {
                int place = levels[h].data[k];
                float from = spill[place];
                if ((int) (Math.max(0, from) * UNIT) == h) {
                    neighbours(place, (next, sill) -> {
                        float over = Math.max(from, sill);
                        if (over < spill[next] - 1e-3F) {
                            spill(next, over, spill, levels);
                        }
                    });
                }
            }
            levels[h] = null;
        }
        return spill;
    }

    private static void spill(int place, float value, float[] spill, Ints[] levels) {
        spill[place] = value;
        int h = (int) (Math.max(0, value) * UNIT);
        if (levels[h] == null) {
            levels[h] = new Ints(64);
        }
        levels[h].add(place);
    }

    private void hollows(float[] spill) {
        Ints list = new Ints(256);
        for (int i = 0; i < places; i++) {
            if (basin[i] != 0 || kind[i] == SEA || Float.isInfinite(spill[i]) || spill[i] - bottom[i] < SHALLOW) {
                continue;
            }
            int number = basins.size();
            float top = spill[i];
            list.size = 0;
            list.add(i);
            basin[i] = number;
            double room = 0;
            float deepest = bottom[i];
            int soonest = NEVER, inlet = -1;
            for (int k = 0; k < list.size; k++) {
                int place = list.data[k];
                room += Math.max(0, Math.min(top, high[place]) - bottom[place]);
                deepest = Math.min(deepest, bottom[place]);
                if (start[place] < soonest) {
                    soonest = start[place];
                    inlet = columnOf[place];
                }
                neighbours(place, (next, sill) -> {
                    if (basin[next] == 0 && kind[next] != SEA && Math.abs(spill[next] - top) < 0.07F && sill < top - 0.02F) {
                        basin[next] = number;
                        list.add(next);
                    }
                });
            }
            if (inlet < 0) {
                basins.add(null); // no wave gets there
                continue;
            }
            // it fills as long as the wave is higher than where it spills, and much faster once the wave is over all of it
            int[] under = new int[Math.min(24, list.size)];
            int covered = 0;
            for (int k = 0; k < under.length; k++) {
                int place = list.data[(int) ((long) k * list.size / under.length)];
                if (kind[place] == SKY && level[columnOf[place]] != Flood.NONE && start[place] != NEVER) {
                    under[covered++] = place;
                }
            }
            double needed = Math.clamp(0.3 + 0.14 * Math.cbrt(room), 0.4, 15) * TICK, fed = 0, last = soonest;
            for (int k = (int) (soonest / perStep); k < steps && fed < needed; k++) {
                double head = 0;
                for (int j = 0; j < covered; j++) {
                    int column = columnOf[under[j]];
                    head = start[under[j]] > k * perStep ? head : Math.max(head, level[column] + STILL + between(up[k], column % N, column / N) - top);
                }
                if (head > 0 || level[inlet] + STILL + between(up[k], inlet % N, inlet / N) > top - 0.25) {
                    double rate = 1 + head * Math.sqrt(head), takes = Math.min(perStep, (needed - fed) / rate);
                    fed += takes * rate;
                    last = k * perStep + takes;
                }
            }
            double full = Math.clamp(fed / needed, 0.1, 1), takes = Math.max(0.25 * TICK, last - soonest);
            double stays = deepest + (top - 1 / 9.0 - deepest) * full;
            basins.add(new float[] {(float) stays, deepest, soonest / (float) TICK, (float) ((stays - deepest) / takes * TICK)});
        }
    }

    // ---------------------------------------------------------------- the result

    /** What the water of a place does, or null if none comes; heights counted from the lowest block. */
    private float[] holdOf(int place) {
        float[] hold = basins.get(basin[place]);
        return hold != null ? hold : start[place] == NEVER || kind[place] == SEA ? null
                : new float[] {NONE, bottom[place], start[place] / (float) TICK, (float) rise};
    }

    private void write(Result out) {
        Map<Integer, MeshWalls.Patch> patches = walls == null ? Map.of() : patches();
        Map<Integer, Ints> rests = new HashMap<>(); // column -> places of hollows cut by a mesh next to it
        for (int i = 0; i < places && !patches.isEmpty(); i++) {
            if (patches.containsKey(basin[i])) {
                for (int way = 0; way < 4; way++) {
                    int next = columnOf[i] + WAYS[way][0] + WAYS[way][2] * N;
                    if (next >= 0 && next < LAYER) {
                        rests.computeIfAbsent(next, key -> new Ints(4)).add(i);
                    }
                }
            }
        }
        Ints faces = new Ints(64);
        for (int cz = 0; cz < CORE; cz++) {
            for (int cx = 0; cx < CORE; cx++) {
                int column = (cz + MARGIN) * N + cx + MARGIN;
                out.first[cz * CORE + cx] = out.count;
                out.levels[cz * CORE + cx] = (short) (level[column] == Flood.NONE ? Flood.NONE : level[column] + ground.y0);
                out.sea[cz * CORE + cx] = isSea(column) && time[level[column] * LAYER + column] == 0;
                Set<Integer> here = new HashSet<>();
                for (int i = first[column]; i < first[column + 1]; i++) {
                    float[] hold = holdOf(i);
                    if (hold == null) {
                        continue;
                    }
                    int place = out.add(cz * CORE + cx, bottom[i] + ground.y0, kind[i] == SKY ? OPEN : high[i] + ground.y0);
                    corners(out, place, i, hold);
                    MeshWalls.Patch patch = patches.get(basin[i]);
                    if (patch != null && near(column, hold[0])) {
                        here.add(basin[i]);
                        long part = patch.of(column % N, column / N);
                        out.part[place] = part == 0 ? 1L << 27 : part; // 0 would be all of it
                        out.under[place] = world(patch.ground(column % N, column / N), bottom[i]);
                        int outside = part == -1L ? -1 : outside(i); // the mesh goes through this block: the rest of it has the water of the other side
                        if (outside >= 0) {
                            float[] other = holdOf(outside);
                            int rest = out.add(cz * CORE + cx, bottom[outside] + ground.y0, kind[outside] == SKY ? OPEN : high[outside] + ground.y0);
                            for (int corner = 0; corner < 5; corner++) {
                                hold(out, rest, corner, other);
                            }
                            out.part[rest] = ~part;
                            out.under[rest] = world(patch.ground(column % N, column / N), bottom[outside]);
                            out.rest[rest] = true;
                        }
                    }
                    faces(faces, place, i, column);
                }
                Ints next = rests.get(column);
                for (int k = 0; next != null && k < next.size; k++) { // the mesh goes through this block: a part of it is inside
                    int i = next.data[k];
                    MeshWalls.Patch patch = patches.get(basin[i]);
                    boolean member = false;
                    for (int own = first[column]; own < first[column + 1]; own++) {
                        member |= basin[own] == basin[i];
                    }
                    long part = member || !here.add(basin[i]) ? 0 : patch.of(column % N, column / N);
                    if (part != 0) {
                        float[] hold = basins.get(basin[i]);
                        int place = out.add(cz * CORE + cx, hold[1] + ground.y0, kind[i] == SKY ? OPEN : high[i] + ground.y0);
                        for (int corner = 0; corner < 5; corner++) {
                            hold(out, place, corner, hold);
                        }
                        out.part[place] = part;
                        out.under[place] = world(patch.ground(column % N, column / N), hold[1]);
                        out.rest[place] = true;
                    }
                }
            }
        }
        out.first[CORE * CORE] = out.count;
        out.trim();
        out.walls = Arrays.copyOf(faces.data, faces.size);
    }

    /** A place next to one of a hollow that is not in the same one, and gets water; or -1. */
    private int outside(int place) {
        int x = columnOf[place] % N, z = columnOf[place] / N;
        for (int way = 0; way < 4; way++) {
            int nx = x + WAYS[way][0], nz = z + WAYS[way][2];
            for (int b = nx < 0 || nz < 0 || nx >= N || nz >= N ? 0 : first[nz * N + nx], end = nx < 0 || nz < 0 || nx >= N || nz >= N ? 0 : first[nz * N + nx + 1]; b < end; b++) {
                if (basin[b] != basin[place] && low[b] < high[place] && high[b] > low[place] && holdOf(b) != null) {
                    return b;
                }
            }
        }
        return -1;
    }

    private float[] world(float[] heights, float otherwise) {
        for (int i = 0; i < heights.length; i++) {
            heights[i] = (Float.isInfinite(heights[i]) ? otherwise : heights[i]) + ground.y0;
        }
        return heights;
    }

    private void hold(Result out, int place, int corner, float[] hold) {
        int h = (place * 5 + corner) * 4;
        out.hold[h] = hold[0] == NONE ? NONE : hold[0] + ground.y0;
        out.hold[h + 1] = hold[1] + ground.y0;
        out.hold[h + 2] = hold[2];
        out.hold[h + 3] = hold[3];
    }

    /** Places that share a corner have the same water there. */
    private void corners(Result out, int place, int i, float[] own) {
        hold(out, place, 0, own);
        for (int corner = 0; corner < 4; corner++) {
            int dx = corner < 2 ? -1 : 1, dz = corner == 0 || corner == 3 ? -1 : 1;
            float[] hold = own.clone();
            for (int way = 0; way < 2; way++) {
                int side = beside(i, way == 0 ? dx : 0, way == 0 ? 0 : dz);
                if (side >= 0) {
                    boolean near = joins(i, side);
                    if (near) {
                        join(hold, holdOf(side));
                    }
                    int far = beside(side, way == 0 ? 0 : dx, way == 0 ? dz : 0);
                    if (far >= 0 && (near && basin[side] == basin[far] || joins(i, far))) {
                        join(hold, holdOf(far));
                    }
                }
            }
            hold(out, place, corner + 1, hold);
        }
    }

    /** The water of a hollow ends at its wall, if one sees the other side of it lower down: that of a pool over the ground. */
    private boolean joins(int place, int other) {
        float[] hold = basins.get(basin[other]);
        if (hold == null || basin[place] == basin[other] || bottom[place] > hold[0] - 0.25F) {
            return true;
        }
        boolean[] open = new boolean[1];
        neighbours(place, (next, sill) -> open[0] |= next == other && sill < hold[0]);
        return open[0];
    }

    /** Hollows first, then what is wet first. */
    private static void join(float[] hold, float[] other) {
        if (other == null) {
            return;
        }
        boolean mine = hold[0] != NONE, theirs = other[0] != NONE;
        if (theirs && (!mine || other[0] > hold[0] || other[0] == hold[0] && other[2] < hold[2])) {
            System.arraycopy(other, 0, hold, 0, 4);
        } else if (!mine && !theirs) {
            hold[1] = Math.min(hold[1], other[1]);
            hold[2] = Math.min(hold[2], other[2]);
        }
    }

    /** The place next to it that water goes to; of several, the one that is as open. */
    private int beside(int place, int dx, int dz) {
        int x = columnOf[place] % N + dx, z = columnOf[place] / N + dz, best = -1;
        if (x < 0 || z < 0 || x >= N || z >= N) {
            return -1;
        }
        int other = z * N + x;
        for (int b = first[other]; b < first[other + 1]; b++) {
            if (low[b] < high[place] && high[b] > low[place] && (best < 0 || kind[b] == kind[place]) && passage(place, b) >= 0) {
                best = b;
            }
        }
        return best;
    }

    /** The walls of a place that one sees through. */
    private void faces(Ints faces, int place, int i, int column) {
        int x = column % N, z = column / N;
        double wave = Math.max(level[column] == Flood.NONE ? 0 : level[column] + 1 + highest(column), basin[i] == 0 ? 0 : basins.get(basin[i])[0]);
        for (int y = low[i]; y < high[i] && y < wave; y++) {
            int here = after(y * LAYER + column);
            for (int way = 0; way < 6; way++) {
                int nx = x + WAYS[way][0], ny = y + WAYS[way][1], nz = z + WAYS[way][2], bit = way < 2 ? Ground.WALL_X : way < 4 ? Ground.WALL_Z : Ground.WALL_Y;
                if (nx < 0 || nz < 0 || ny < 0 || nx >= N || nz >= N || ny >= height) {
                    continue;
                }
                int there = after((ny * N + nz) * N + nx), wall = (here & bit) != 0 ? here : (there & bit) != 0 ? there : 0;
                if ((wall & Ground.CLEAR) != 0) {
                    faces.add(place);
                    faces.add(way);
                    faces.add(y + ground.y0);
                }
            }
        }
    }

    // ---------------------------------------------------------------- hollows of meshes

    /** A mesh goes through the block where the surface of a hollow is, or next to it. */
    private boolean near(int column, float top) {
        int x = column % N, z = column / N, y = Math.clamp((int) Math.floor(top), 1, height - 1);
        for (int ny = y - 1; ny <= y; ny++) {
            if (walls.any((ny * N + z) * N + x) || x > 0 && walls.any((ny * N + z) * N + x - 1) || z > 0 && walls.any((ny * N + z - 1) * N + x)) {
                return true;
            }
        }
        return false;
    }

    private Map<Integer, MeshWalls.Patch> patches() {
        Map<Integer, Ints> members = new HashMap<>();
        Set<Integer> cut = new HashSet<>();
        for (int i = 0; i < places; i++) {
            float[] hold = basins.get(basin[i]);
            if (hold != null) {
                Ints list = members.computeIfAbsent(basin[i], key -> new Ints(64));
                list.add(columnOf[i] % N);
                list.add(columnOf[i] / N);
                if (near(columnOf[i], hold[0])) {
                    cut.add(basin[i]);
                }
            }
        }
        Map<Integer, MeshWalls.Patch> found = new HashMap<>();
        for (int number : cut) {
            Ints list = members.get(number);
            int x0 = N, z0 = N, x1 = 0, z1 = 0;
            boolean[] inside = new boolean[LAYER];
            for (int k = 0; k < list.size; k += 2) {
                x0 = Math.min(x0, list.data[k]);
                x1 = Math.max(x1, list.data[k]);
                z0 = Math.min(z0, list.data[k + 1]);
                z1 = Math.max(z1, list.data[k + 1]);
                inside[list.data[k + 1] * N + list.data[k]] = true;
            }
            x0 = Math.max(0, x0 - 1);
            z0 = Math.max(0, z0 - 1);
            x1 = Math.min(N - 1, x1 + 1);
            z1 = Math.min(N - 1, z1 + 1);
            if (x1 - x0 > 96 || z1 - z0 > 96) {
                continue; // a whole valley: its edges are blocks
            }
            float top = basins.get(number)[0];
            int y = Math.clamp((int) Math.floor(top), 0, height - 1);
            MeshWalls.Patch patch = walls.new Patch(x0, z0, x1 - x0 + 1, z1 - z0 + 1, top);
            patch.spread(Arrays.copyOf(list.data, list.size), (x, z) -> inside[z * N + x] || (after((y * N + z) * N + x) & Ground.SOLID) == 0);
            found.put(number, patch);
        }
        return found;
    }
}
