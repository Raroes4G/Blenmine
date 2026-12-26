package blendermine.water;

import blendermine.core.water.Flood;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

/** The distances from the sea ({@link Flood}) in a level, worked out a little at a time, and again when chunks come or change. */
public final class Shores {
    /** Ticks after which blocks may have changed; and chunks may have come. */
    private static final int OLD = 600, INCOMPLETE = 40;
    private static final int PER_TICK = 1, SIDE = Flood.TILE / 16, MARGIN = 2 * Flood.REACH / 16;

    private record Known(Flood.Tile tile, long tick, int chunks) {}

    private record Chunk(LevelChunk chunk, Flood.Columns columns, long tick) {}

    private final Long2ObjectOpenHashMap<Known> tiles = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Chunk> chunks = new Long2ObjectOpenHashMap<>();
    private long tick;
    private int done;

    Shores() {}

    void clear() {
        tiles.clear();
        chunks.clear();
    }

    /** Once a tick: nothing is kept of what nobody asks for. */
    void begin(long now) {
        tick = now;
        done = 0;
        if (tiles.size() > 400) {
            clear();
        }
    }

    /** What is known of the tile of a block; null if nothing is yet. */
    public Flood.Tile known(int x, int z) {
        Known known = tiles.get(ChunkPos.pack(Math.floorDiv(x, Flood.TILE), Math.floorDiv(z, Flood.TILE)));
        return known == null ? null : known.tile;
    }

    /** The same, worked out now if this tick has time for it. */
    public Flood.Tile at(Level level, int x, int z) {
        int tx = Math.floorDiv(x, Flood.TILE), tz = Math.floorDiv(z, Flood.TILE);
        long key = ChunkPos.pack(tx, tz);
        Known known = tiles.get(key);
        if (done < PER_TICK && (known == null || tick - known.tick > INCOMPLETE || tick < known.tick)) {
            int there = count(level, tx, tz);
            if (known == null || known.chunks != there || tick - known.tick > OLD + (key & 127)) {
                done++;
                Flood.Tile tile = Flood.tile((cx, cz) -> columns(level, cx, cz), tx, tz);
                known = new Known(known != null && tile.same(known.tile) ? known.tile : tile, tick, there);
            } else if (tick - known.tick <= OLD) {
                return known.tile;
            }
            tiles.put(key, known);
        }
        return known == null ? null : known.tile;
    }

    private static int count(Level level, int tx, int tz) {
        int there = 0;
        for (int x = -MARGIN; x < SIDE + MARGIN; x++) {
            for (int z = -MARGIN; z < SIDE + MARGIN; z++) {
                there += level.getChunkSource().getChunkNow(tx * SIDE + x, tz * SIDE + z) == null ? 0 : 1;
            }
        }
        return there;
    }

    private Flood.Columns columns(Level level, int cx, int cz) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        if (chunk == null) {
            return null;
        }
        long key = ChunkPos.pack(cx, cz);
        Chunk known = chunks.get(key);
        if (known == null || known.chunk != chunk || tick - known.tick > OLD) {
            known = new Chunk(chunk, read(chunk), tick);
            chunks.put(key, known);
        }
        return known.columns;
    }

    private static Flood.Columns read(LevelChunk chunk) {
        int n = Flood.Columns.CELLS, side = (int) Math.sqrt(n), step = 16 / side;
        short[] water = new short[n];
        boolean[] deep = new boolean[n];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            int x = chunk.getPos().getMinBlockX() + i % side * step, z = chunk.getPos().getMinBlockZ() + i / side * step;
            int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15);
            FluidState fluid = chunk.getFluidState(pos.set(x, y, z));
            boolean wet = fluid.is(FluidTags.WATER) && fluid.isSource();
            water[i] = wet ? (short) y : Flood.NONE;
            deep[i] = wet;
            for (int k = 1; k < Flood.DEPTH && deep[i]; k++) {
                deep[i] = chunk.getFluidState(pos.set(x, y - k, z)).is(FluidTags.WATER);
            }
        }
        return new Flood.Columns(water, deep);
    }
}
