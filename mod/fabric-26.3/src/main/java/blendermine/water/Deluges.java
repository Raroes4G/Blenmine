package blendermine.water;

import blendermine.BlenderMine;
import blendermine.core.scene.SceneModel;
import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.water.Ground;
import blendermine.core.water.MeshWalls;
import blendermine.core.water.Story;
import blendermine.core.water.Water.Key;
import blendermine.core.water.WaterState;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * What the high waves do to a level ({@link Deluge}), square by square, worked out aside from the blocks as they are without
 * them, and again when those change. The client and the server each have theirs, and find the same.
 */
public final class Deluges {
    private static final int CORE = Ground.CORE, MARGIN = Ground.MARGIN, N = Ground.N;
    /** How far under the sea caves fill, and over the highest wave things still fall, in blocks. */
    private static final int UNDER = 40, OVER = 30, HIGHEST = 170;
    /** Ticks without a change before it is worked out again; and at least so many between two times. */
    private static final int REST = 12, APART = 30;

    /** A square. */
    static final class Region {
        final int rx, rz;
        Story story;
        long asked, meshes, began = Long.MIN_VALUE / 2, changed = Long.MIN_VALUE / 2;
        int chunks, coming;
        long came, moved;
        List<Flood.Tile> seen = List.of();
        List<Flood.Tile> tiles = List.of();
        boolean dirty;
        CompletableFuture<Deluge.Result> job;
        Deluge.Result result;

        Region(int rx, int rz) {
            this.rx = rx;
            this.rz = rz;
        }
    }

    /** The blocks that waves have broken, as they were: for those who see a level without them. */
    interface Originals {
        Long2ObjectMap<BlockState> in(Level level);
    }

    /** A square to work out: those of which nothing is known go first, or the waves would stop there. */
    private record Work(boolean again, long number, Runnable task) implements Runnable, Comparable<Work> {
        @Override
        public void run() {
            task.run();
        }

        @Override
        public int compareTo(Work other) {
            return again != other.again ? again ? 1 : -1 : Long.compare(number, other.number);
        }
    }

    private static final AtomicLong NUMBERS = new AtomicLong();
    private static final ExecutorService WORKERS = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new PriorityBlockingQueue<>(), task -> {
        Thread thread = new Thread(task, "Blenmine flood");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    private final Long2ObjectOpenHashMap<Region> regions = new Long2ObjectOpenHashMap<>();
    private final Originals originals;
    private long tick;
    /** For the tests: how many times a square was worked out, and why the last one was. */
    public static volatile int worked;
    /** The longest it has held the game, in milliseconds. */
    public static volatile double longest;
    public static volatile String why = "";
    private boolean started;

    Deluges(Originals originals) {
        this.originals = originals;
    }

    void clear() {
        regions.clear();
    }

    void begin(long now) {
        tick = now;
        started = false;
        if (now % 100 == 0) { // nothing is kept of what nobody asks for
            regions.values().removeIf(region -> region.job == null && now - region.asked > 600);
        }
    }

    static int region(double at) {
        return Math.floorDiv((int) Math.floor(at), CORE);
    }

    /** A block is another one, for good. */
    void changed(int x, int z) {
        for (int rx = region(x - MARGIN); rx <= region(x + MARGIN); rx++) {
            for (int rz = region(z - MARGIN); rz <= region(z + MARGIN); rz++) {
                Region region = regions.get(ChunkPos.pack(rx, rz));
                if (region != null) {
                    region.dirty = true;
                    region.changed = tick;
                }
            }
        }
    }

    /** What is known of the place of a block; null for nothing. */
    public Deluge.Result known(int x, int z) {
        Region region = regions.get(ChunkPos.pack(region(x), region(z)));
        return region == null ? null : region.result;
    }

    Region of(int rx, int rz) {
        return regions.get(ChunkPos.pack(rx, rz));
    }

    /**
     * The square of a block, worked out if it is not or no longer right, when its turn comes. Call it often.
     *
     * @param still several ticks may go by in the same one of the world: it is paused
     */
    Region want(Level level, Shores shores, WaterState state, int rx, int rz, long now) {
        long key = ChunkPos.pack(rx, rz);
        Region region = regions.get(key);
        if (region == null) {
            region = new Region(rx, rz);
            regions.put(key, region);
        }
        region.asked = now;
        if (region.job != null && region.job.isDone()) {
            try {
                Deluge.Result found = region.job.join();
                region.result = region.result != null && found.same(region.result) ? region.result : found; // what was made of it stays
                BlenderMine.LOG.debug("Flood of {} {}: {} places, {} broken, {} ms", rx, rz, region.result.count, region.result.when.length, region.result.spent);
            } catch (RuntimeException e) {
                BlenderMine.LOG.warn("The flood of a part of the world cannot be worked out", e);
            }
            region.job = null;
        }
        if (state == null || state.story == null) {
            region.result = null;
            region.story = null;
            return region;
        }
        if (started || region.job != null || now - region.began < APART && region.result != null && now >= region.began) {
            return region;
        }
        if (region.result != null && state.story.equals(region.story) && (now + (key & 7)) % 8 != 0) {
            return region; // looked at a little less often
        }
        if (!loaded(level, rx, rz)) {
            return region;
        }
        // the distances to the sea of all that is looked at
        int x0 = rx * CORE - MARGIN, z0 = rz * CORE - MARGIN, side = N / Flood.TILE;
        List<Flood.Tile> tiles = new ArrayList<>(side * side);
        for (int i = 0; i < side * side; i++) {
            tiles.add(shores.at(level, x0 + i % side * Flood.TILE, z0 + i / side * Flood.TILE));
        }
        if (tiles.contains(null)) {
            return region; // a little later
        }
        int chunks = 0;
        for (int i = 0; i < N * N / 256; i++) {
            chunks += level.getChunkSource().getChunkNow((x0 >> 4) + i % (N / 16), (z0 >> 4) + i / (N / 16)) == null ? 0 : 1;
        }
        long meshes = meshes(state);
        boolean changed = region.dirty && now - region.changed > REST;
        if (region.result != null && state.story.equals(region.story) && meshes == region.meshes && chunks == region.chunks && !changed && same(tiles, region.tiles)) {
            return region;
        }
        if (chunks != region.coming) {
            region.coming = chunks;
            region.came = now;
        }
        if (chunks != region.chunks && now - region.came < (region.result == null ? 8 : 40) && (region.result == null || state.story.equals(region.story))) {
            return region; // others are on their way
        }
        if (!same(tiles, region.seen)) {
            region.seen = tiles;
            region.moved = now;
        }
        if (region.result != null && state.story.equals(region.story) && !same(tiles, region.tiles) && now - region.moved < 40 && now - region.began < 200) {
            return region; // the sea is still being found, as chunks come
        }
        started = true;
        why = rx + " " + rz + (region.result == null ? " new" : "") + (state.story.equals(region.story) ? "" : " story") + (meshes == region.meshes ? "" : " meshes")
                + (chunks == region.chunks ? "" : " chunks " + region.chunks + " " + chunks) + (changed ? " changed" : "") + (same(tiles, region.tiles) ? "" : " tiles");
        BlenderMine.LOG.debug("Flood again: {}, {}", level.isClientSide() ? "client" : "server", why);
        worked++;
        region.story = state.story;
        region.meshes = meshes;
        region.chunks = chunks;
        region.tiles = tiles;
        region.began = now;
        region.dirty &= !changed;
        long begin = System.nanoTime();
        region.job = start(level, state, tiles, x0, z0, region.result != null);
        longest = Math.max(longest, (System.nanoTime() - begin) / 1e6);
        return region;
    }

    String why(int rx, int rz, WaterState state) {
        Region region = regions.get(ChunkPos.pack(rx, rz));
        return region == null ? " unknown" : (region.result == null ? " no result" : "") + (region.job == null ? "" : " working") + (region.dirty ? " dirty" : "")
                + (state.story.equals(region.story) ? "" : " another story");
    }

    boolean ready(Level level, WaterState state, int rx, int rz) {
        Region region = regions.get(ChunkPos.pack(rx, rz));
        return region != null && region.result != null && region.job == null && !region.dirty && state.story.equals(region.story) || !loaded(level, rx, rz);
    }

    /** Something of it is there. */
    private static boolean loaded(Level level, int rx, int rz) {
        for (int i = 0; i < CORE * CORE / 256; i++) {
            if (level.getChunkSource().getChunkNow(rx * (CORE / 16) + i % (CORE / 16), rz * (CORE / 16) + i / (CORE / 16)) != null) {
                return true;
            }
        }
        return false;
    }

    private static boolean same(List<Flood.Tile> a, List<Flood.Tile> b) {
        for (int i = 0; i < a.size(); i++) {
            if (b.size() != a.size() || a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    private CompletableFuture<Deluge.Result> start(Level level, WaterState state, List<Flood.Tile> tiles, int x0, int z0, boolean again) {
        int side = N / Flood.TILE, sea = Flood.NONE;
        for (int i = 0; i < N * N; i += 37) {
            Flood.Tile tile = tiles.get(i / N / Flood.TILE * side + i % N / Flood.TILE);
            sea = Math.max(sea, tile.sea(i % N % Flood.TILE, i / N % Flood.TILE));
        }
        if (sea == Flood.NONE) {
            return CompletableFuture.completedFuture(Deluge.Result.nothing(x0 + MARGIN, z0 + MARGIN));
        }
        List<Object[]> bodies = bodies(state);
        if (bodies.isEmpty() && tiles.stream().allMatch(Flood.Tile::open)) {
            return CompletableFuture.completedFuture(Deluge.Result.sea(x0 + MARGIN, z0 + MARGIN));
        }
        int y0 = Math.max(level.getMinY(), sea - UNDER);
        int height = Math.clamp(sea + (int) (state.story.most(Key.WAVE_HEIGHT) * 0.65 + Math.max(0, state.story.most(Key.LEVEL))) + OVER, y0 + 16, level.getMaxY() + 1) - y0;
        Ground ground = new Ground(x0, y0, z0, Math.min(height, HIGHEST));
        // a copy of the blocks, to read them elsewhere
        record Part(int x, int y, int z, PalettedContainer<BlockState> blocks) {}
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < N * N / 256; i++) {
            int cx = (x0 >> 4) + i % (N / 16), cz = (z0 >> 4) + i / (N / 16);
            LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
            for (int sy = y0 >> 4; sy <= y0 + ground.height - 1 >> 4; sy++) {
                if (chunk == null) {
                    parts.add(new Part(cx * 16 - x0, sy * 16 - y0, cz * 16 - z0, null));
                    continue;
                }
                LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sy));
                if (!section.hasOnlyAir()) {
                    parts.add(new Part(cx * 16 - x0, sy * 16 - y0, cz * 16 - z0, section.getStates().copy()));
                }
            }
        }
        Long2ObjectOpenHashMap<BlockState> before = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<BlockState> gone = originals.in(level);
        for (Long2ObjectMap.Entry<BlockState> one : gone.long2ObjectEntrySet()) {
            int x = BlockPos.getX(one.getLongKey()) - x0, z = BlockPos.getZ(one.getLongKey()) - z0;
            if (x >= 0 && z >= 0 && x < N && z < N) {
                before.put(one.getLongKey(), one.getValue());
            }
        }
        Deluge.Sea distances = new Deluge.Sea() {
            @Override
            public double far(double x, double z) {
                int tx = Math.min((int) x / Flood.TILE, side - 1), tz = Math.min((int) z / Flood.TILE, side - 1);
                return tiles.get(tz * side + tx).distance(x - tx * Flood.TILE, z - tz * Flood.TILE);
            }

            @Override
            public int level(int x, int z) {
                return tiles.get(z / Flood.TILE * side + x / Flood.TILE).sea(x % Flood.TILE, z % Flood.TILE);
            }
        };
        Story story = state.story;
        SceneModel.Animation animation = state.scene == null ? null : state.scene.animation();
        return CompletableFuture.supplyAsync(() -> {
            short stone = Ground.cell(Ground.SOLID, false, true, false, 0, 0);
            for (Part part : parts) {
                for (int i = 0; i < 4096; i++) {
                    int y = part.y + (i >> 8);
                    if (y >= 0 && y < ground.height) {
                        ground.set(part.x + (i & 15), y, part.z + (i >> 4 & 15), part.blocks == null ? stone : Kinds.of(part.blocks.get(i & 15, i >> 8, i >> 4 & 15)));
                    }
                }
            }
            before.forEach((pos, block) -> {
                int y = BlockPos.getY(pos) - y0;
                if (y >= 0 && y < ground.height) {
                    ground.set(BlockPos.getX(pos) - x0, y, BlockPos.getZ(pos) - z0, Kinds.of(block));
                }
            });
            if (!bodies.isEmpty()) {
                MeshWalls walls = new MeshWalls(ground);
                for (Object[] body : bodies) {
                    walls.add((SceneModel.Mesh) body[0], (double[]) body[1]);
                }
                ground.walls(walls);
            }
            return Deluge.work(ground, story, distances);
        }, task -> WORKERS.execute(new Work(again, NUMBERS.incrementAndGet(), task)));
    }

    // ---------------------------------------------------------------- the meshes that stay where they are

    private static boolean stays(WaterState.Scene scene, Story story, SceneModel.Instance instance) {
        String key = instance.key();
        SceneModel.Animation baked = scene.model().animation();
        if (key.contains("#flip") || instance.matrix()[15] == 0 || scene.motion() != null && scene.motion().drives(key)) {
            return false;
        }
        if (story.moving() != null) { // Blender knows better than its last bake
            for (String part : key.split(">")) { // the object, and what it is an instance of
                if (story.moving().contains(part)) {
                    return false;
                }
            }
            return true;
        }
        return baked == null || !baked.objects.containsKey(key) && !baked.meshes.containsKey(instance.mesh());
    }

    private WaterState numbered;
    private long number;

    /** Another number when one of them is another, or elsewhere. */
    private long meshes(WaterState state) {
        if (state.scene == null) {
            return 0;
        }
        if (state == numbered) { // asked for each square, in each tick
            return number;
        }
        long sum = 0;
        for (SceneModel.Instance instance : state.scene.model().instances()) {
            SceneModel.Mesh mesh = state.scene.model().mesh(instance.mesh());
            if (mesh != null && mesh.corners() >= 3 && stays(state.scene, state.story, instance)) {
                long one = instance.key().hashCode() * 31L + mesh.revision();
                for (float f : instance.matrix()) {
                    one = one * 0x5DEECE66DL + Math.round(f * 100);
                }
                sum += one ^ one >>> 31;
            }
        }
        numbered = state;
        number = sum;
        return sum;
    }

    private static List<Object[]> bodies(WaterState state) {
        List<Object[]> found = new ArrayList<>();
        if (state.scene != null) {
            for (SceneModel.Instance instance : state.scene.model().instances()) {
                SceneModel.Mesh mesh = state.scene.model().mesh(instance.mesh());
                if (mesh != null && mesh.corners() >= 3 && stays(state.scene, state.story, instance)) {
                    found.add(new Object[] {mesh, blendermine.core.water.Hulls.world(state.entry, instance.matrix())});
                }
            }
        }
        return found;
    }
}
