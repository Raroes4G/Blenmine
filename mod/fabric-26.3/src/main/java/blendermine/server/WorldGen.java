package blendermine.server;

import blendermine.BlenderMine;
import blendermine.Creations;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.scene.Voxels;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Scenes that appear by themselves in the new parts of the world (extra "worldgen", see {@code worldgen.py}), as the villages of the
 * game do: one place at the most in each square of so many chunks, always the same for a seed; then it depends on the biome and on the
 * ground. They are scenes like the others, that share what they show, or blocks.
 */
public final class WorldGen {
    /** Blocks around a player in which they live. */
    private static final double NEAR = 176, FAR = 240;
    private static final int PER_TICK = 2, KEPT = 4000;

    /** @param of see {@link SceneServer#generate} */
    private record Kind(String of, String name, float scale, boolean playing, int spacing, double chance, String dimension, List<String> biomes, String where, int low, int high, int offset, int slope,
                        boolean turn, boolean blocks, boolean clear, boolean foundation) {}

    private record Made(String of, String dimension, int x, int y, int z) {}

    /** What is to be made once the ground around is there. */
    private record Waiting(Kind kind, String dimension, int x, int y, int z, float yaw, long since) {}

    private static final Deque<Object[]> fresh = new ArrayDeque<>();
    private static final List<Waiting> waiting = new ArrayList<>();
    private static final List<Made> made = new ArrayList<>();
    private static List<Kind> kinds = List.of();
    private static final Map<String, Kind> mods = new HashMap<>();
    /** What each turned template is made of: blocks around its place. */
    private static final Map<String, List<Voxels.Voxel>> shapes = new HashMap<>();
    private static final Set<String> asked = new HashSet<>();
    private static Path file;
    private static boolean unwritten, modsRead;

    private WorldGen() {}

    private static Kind kind(String of, String name, float scale, boolean playing, Message w) {
        List<String> biomes = new ArrayList<>();
        w.json.getAsJsonArray("biomes").forEach(b -> biomes.add(b.getAsString()));
        return new Kind(of, name, scale, playing, Math.clamp(w.integer("spacing"), 1, 512), w.number("chance", 1), w.string("dimension"), biomes, w.string("where"), w.integer("low"), w.integer("high"),
                w.integer("offset"), Math.max(0, w.integer("slope")), w.flag("turn"), w.flag("blocks"), w.flag("clear"), w.flag("foundation"));
    }

    private static void look(SceneServer scenes) {
        if (!modsRead) {
            modsRead = true;
            for (Creations.Creation creation : Creations.all()) {
                Message w = creation.model() == null ? null : creation.model().extra("worldgen");
                if (w != null) {
                    String of = SceneServer.MOD + creation.id;
                    mods.put(of, kind(of, creation.name, 1, true, w));
                }
            }
        }
        List<Kind> found = new ArrayList<>(mods.values());
        scenes.extras("worldgen", (entry, model) -> {
            if (!entry.generated() && entry.revision() > 0) {
                found.add(kind(entry.id(), entry.name(), entry.scale(), entry.playing(), model.extra("worldgen")));
            }
        });
        if (!found.equals(kinds)) {
            shapes.clear();
            asked.clear();
        }
        kinds = found;
    }

    private static String name(ServerLevel level) {
        return level.dimension().identifier().toString();
    }

    /** A chunk that was never there before. On the thread of the server. */
    static void fresh(ServerLevel level, LevelChunk chunk) {
        if (!kinds.isEmpty() || !modsRead) {
            fresh.add(new Object[] {level, chunk.getPos()});
        }
    }

    /** The chunk of a square where one may be. */
    private static ChunkPos place(long seed, Kind kind, int rx, int rz) {
        long salt = kind.of.hashCode() * 341873128712L;
        Random random = new Random(seed ^ salt ^ rx * 132897987541L ^ rz * 4392871243L);
        random.nextLong();
        int room = Math.max(1, kind.spacing - Math.max(1, kind.spacing / 4)); // never side by side
        return new ChunkPos(rx * kind.spacing + random.nextInt(room), rz * kind.spacing + random.nextInt(room));
    }

    private static Random random(long seed, Kind kind, ChunkPos chunk) {
        return new Random(seed * 31 + kind.of.hashCode() + chunk.x() * 73428767L + chunk.z() * 912931L);
    }

    static void tick(MinecraftServer server, SceneServer scenes) {
        if (server.getTickCount() % 20 == 1 || !modsRead) {
            look(scenes);
            scenes.wake(entry -> {
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    double reach = scenes.shown(entry.id()) != null ? FAR : NEAR;
                    if (name(player.level()).equals(entry.dimension()) && Math.abs(player.getX() - entry.x()) < reach && Math.abs(player.getZ() - entry.z()) < reach) {
                        return true;
                    }
                }
                return false;
            });
        }
        for (int i = 0; i < 60 && !fresh.isEmpty(); i++) {
            Object[] one = fresh.poll();
            ServerLevel level = (ServerLevel) one[0];
            ChunkPos chunk = (ChunkPos) one[1];
            for (Kind kind : kinds) {
                if (!kind.dimension.equals(name(level)) || !place(level.getSeed(), kind, Math.floorDiv(chunk.x(), kind.spacing), Math.floorDiv(chunk.z(), kind.spacing)).equals(chunk)) {
                    continue;
                }
                Random random = random(level.getSeed(), kind, chunk);
                if (random.nextDouble() >= kind.chance) {
                    continue;
                }
                Waiting found = find(level, kind, chunk, random, true);
                if (found != null) {
                    waiting.add(found);
                    unwritten = true;
                }
            }
        }
        if (!waiting.isEmpty() && server.getTickCount() % 4 == 0) {
            int left = PER_TICK;
            for (Waiting one : List.copyOf(waiting)) {
                if (left > 0 && make(server, scenes, one)) {
                    waiting.remove(one);
                    unwritten = true;
                    left--;
                }
            }
        }
        if (unwritten && server.getTickCount() % 300 == 0) {
            store();
        }
    }

    private static boolean suits(ServerLevel level, Kind kind, BlockPos at) {
        if (kind.biomes.isEmpty()) {
            return true;
        }
        Holder<Biome> biome = level.getBiome(at);
        for (String one : kind.biomes) {
            Identifier id = Identifier.tryParse(one.startsWith("#") ? one.substring(1) : one);
            if (id != null && (one.startsWith("#") ? biome.is(TagKey.create(Registries.BIOME, id)) : biome.is(id))) {
                return true;
            }
        }
        return false;
    }

    /** The ground under trees and flowers, or the lowest place. */
    private static int ground(ServerLevel level, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        while (y > level.getMinY() && !Grounds.natural(level.getBlockState(pos.set(x, y, z)))) {
            y--;
        }
        return y;
    }

    /** A place in this chunk, or null. */
    private static Waiting find(ServerLevel level, Kind kind, ChunkPos chunk, Random random, boolean strict) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int attempt = 0; attempt < (strict ? 4 : 12); attempt++) {
            int x = chunk.getMinBlockX() + 3 + random.nextInt(10), z = chunk.getMinBlockZ() + 3 + random.nextInt(10), y;
            float yaw = kind.turn ? random.nextInt(4) * 90 : 0;
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE, sum = 0, count = 0;
            boolean wet = false;
            for (int dx = -3; dx <= 3; dx += 3) {
                for (int dz = -3; dz <= 3; dz += 3) {
                    int g = ground(level, x + dx, z + dz);
                    wet |= !level.getFluidState(pos.set(x + dx, g + 1, z + dz)).isEmpty();
                    low = Math.min(low, g);
                    high = Math.max(high, g);
                    sum += g;
                    count++;
                }
            }
            switch (kind.where) {
                case "WATER" -> {
                    int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                    if (level.getFluidState(pos.set(x, top, z)).isEmpty() && strict) {
                        continue;
                    }
                    y = top + 1;
                }
                case "FLOOR" -> { // of the sea
                    if (!wet && strict) {
                        continue;
                    }
                    y = Math.round((float) sum / count) + 1;
                }
                case "UNDERGROUND" -> {
                    int most = Math.min(kind.high, low - 6);
                    if (most <= kind.low) {
                        continue;
                    }
                    y = kind.low + random.nextInt(most - kind.low + 1);
                    for (int d = 0; d < 24 && y - d > level.getMinY() + 2; d++) { // the floor of a cave, if there is one
                        if (level.getBlockState(pos.set(x, y - d, z)).isAir() && level.getBlockState(pos.set(x, y - d - 1, z)).isSolidRender()) {
                            y -= d;
                            break;
                        }
                    }
                }
                case "SKY" -> y = high + kind.low + random.nextInt(Math.max(1, kind.high - kind.low + 1));
                default -> {
                    if (wet || high - low > kind.slope && strict) {
                        continue;
                    }
                    y = Math.round((float) sum / count) + 1;
                }
            }
            if (!suits(level, kind, new BlockPos(x, y, z)) && strict) {
                return null;
            }
            return new Waiting(kind, name(level), x, y + kind.offset, z, yaw, level.getGameTime());
        }
        return null;
    }

    /** False while something of the place is missing. */
    private static boolean make(MinecraftServer server, SceneServer scenes, Waiting one) {
        ServerLevel level = Wreckers.level(server, one.dimension);
        if (level == null || !level.isLoaded(new BlockPos(one.x, one.y, one.z))) {
            return false; // when someone comes back
        }
        Kind kind = one.kind;
        List<Voxels.Voxel> blocks = List.of();
        if (kind.blocks || kind.clear || kind.foundation) {
            String key = kind.of + " " + one.yaw;
            blocks = shapes.get(key);
            if (blocks == null) {
                if (asked.add(key)) {
                    scenes.template(kind.of, model -> {
                        List<Voxels.Voxel> found = List.of();
                        try {
                            found = model == null ? found : Voxels.of(model, new SceneEntry("shape", "", "", 0.5, 0, 0.5, one.yaw, kind.scale, "", false, false, false, "", 1, -1, ""));
                        } catch (IllegalStateException e) {
                            BlenderMine.LOG.warn("{} is too large to be blocks", kind.name);
                        }
                        List<Voxels.Voxel> all = found;
                        server.execute(() -> shapes.put(key, all));
                    });
                }
                return false;
            }
            int x0 = one.x - 1, x1 = one.x + 1, z0 = one.z - 1, z1 = one.z + 1;
            for (Voxels.Voxel v : blocks) {
                x0 = Math.min(x0, one.x + v.x() - 1);
                x1 = Math.max(x1, one.x + v.x() + 1);
                z0 = Math.min(z0, one.z + v.z() - 1);
                z1 = Math.max(z1, one.z + v.z() + 1);
            }
            for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
                for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                    if (level.getChunkSource().getChunkNow(cx, cz) == null) {
                        return false;
                    }
                }
            }
            prepare(level, one, blocks);
        }
        if (kind.blocks) {
            WorldScenes.blocks().grow(level, blocks.stream().map(v -> new Voxels.Voxel(one.x + v.x(), one.y + v.y(), one.z + v.z(), v.color(), v.material())).toList());
        } else {
            scenes.generate(kind.of, kind.name, one.dimension, one.x + 0.5, one.y, one.z + 0.5, one.yaw, kind.scale, kind.playing);
        }
        made.add(new Made(kind.of, one.dimension, one.x, one.y, one.z));
        if (made.size() > KEPT) {
            made.removeFirst();
        }
        BlenderMine.LOG.info("{} appears at {} {} {}", kind.name, one.x, one.y, one.z);
        return true;
    }

    /** Room for it, and something under it. */
    private static void prepare(ServerLevel level, Waiting one, List<Voxels.Voxel> blocks) {
        Map<Long, int[]> columns = new HashMap<>(); // lowest and highest of each
        for (Voxels.Voxel v : blocks) {
            columns.merge(BlockPos.asLong(v.x(), 0, v.z()), new int[] {v.y(), v.y()}, (a, b) -> new int[] {Math.min(a[0], b[0]), Math.max(a[1], b[1])});
        }
        int floor = columns.values().stream().mapToInt(c -> c[0]).min().orElse(0);
        int quiet = net.minecraft.world.level.block.Block.UPDATE_CLIENTS;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        columns.forEach((column, span) -> {
            int x = one.x + BlockPos.getX(column), z = one.z + BlockPos.getZ(column);
            if (one.kind.clear) {
                for (int y = one.y + Math.max(span[0], 0); y <= one.y + span[1] + 1; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (!state.isAir() && state.getFluidState().isEmpty() && state.getDestroySpeed(level, pos) >= 0) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), quiet);
                    }
                }
                for (int y = one.y + span[1] + 2; y < one.y + span[1] + 24; y++) { // the tree that stood there
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), quiet);
                    }
                }
            }
            if (one.kind.foundation && span[0] <= floor + 1) {
                BlockState fill = null;
                int bottom = one.y + Math.min(span[0], 0) - 1, down = 0;
                while (down < 24 && bottom - down > level.getMinY() && !Grounds.natural(level.getBlockState(pos.set(x, bottom - down, z)))) {
                    down++;
                }
                fill = level.getBlockState(pos.set(x, bottom - down - 1, z));
                fill = Grounds.natural(fill) ? fill : Blocks.STONE.defaultBlockState();
                for (int d = 0; d < down && down < 24; d++) {
                    level.setBlock(pos.set(x, bottom - d, z), fill, quiet);
                }
            }
        });
    }

    // ---------------------------------------------------------------- commands

    private static Kind of(SceneServer scenes, SceneEntry scene) {
        look(scenes);
        String of = scene.generated() ? scene.of() : scene.id();
        return kinds.stream().filter(kind -> kind.of.equals(of)).findFirst().orElse(null);
    }

    /** One appears near a place, whatever chance says; null if it cannot. */
    static int[] now(ServerLevel level, SceneServer scenes, SceneEntry scene, BlockPos at) {
        Kind kind = of(scenes, scene);
        Waiting found = kind == null ? null : find(level, kind, ChunkPos.containing(at), new Random(), false);
        if (found == null) {
            return null;
        }
        waiting.add(found);
        return new int[] {found.x, found.y, found.z};
    }

    /** The nearest that has appeared (and 1), or where the next one may (and 0); or null. */
    static int[] nearest(ServerLevel level, SceneServer scenes, SceneEntry scene, BlockPos at) {
        Kind kind = of(scenes, scene);
        if (kind == null) {
            return null;
        }
        Made best = null;
        for (Made one : made) {
            if (one.of.equals(kind.of) && one.dimension.equals(name(level)) && (best == null || at.distSqr(new BlockPos(one.x, at.getY(), one.z)) < at.distSqr(new BlockPos(best.x, at.getY(), best.z)))) {
                best = one;
            }
        }
        if (best != null) {
            return new int[] {best.x, best.y, best.z, 1};
        }
        int rx = Math.floorDiv(at.getX() >> 4, kind.spacing), rz = Math.floorDiv(at.getZ() >> 4, kind.spacing);
        for (int ring = 0; ring < 40; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    ChunkPos chunk = Math.max(Math.abs(dx), Math.abs(dz)) == ring ? place(level.getSeed(), kind, rx + dx, rz + dz) : null;
                    if (chunk != null && level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null && random(level.getSeed(), kind, chunk).nextDouble() < kind.chance
                            && suits(level, kind, new BlockPos(chunk.getMinBlockX() + 8, level.getSeaLevel(), chunk.getMinBlockZ() + 8))) {
                        return new int[] {chunk.getMinBlockX() + 8, level.getSeaLevel(), chunk.getMinBlockZ() + 8, 0};
                    }
                }
            }
        }
        return null;
    }

    /** Where the last one that appeared is, or null. For the tests. */
    public static int[] newest() {
        return made.isEmpty() ? null : new int[] {made.getLast().x, made.getLast().y, made.getLast().z};
    }

    /** For the tests. */
    public static int made() {
        return made.size();
    }

    // ---------------------------------------------------------------- what is kept

    static void start(MinecraftServer server, Path folder) {
        file = folder.resolve("worldgen.json");
        clear();
        file = folder.resolve("worldgen.json");
        try {
            if (Files.exists(file)) {
                JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                for (JsonElement element : json.getAsJsonArray("made")) {
                    JsonArray v = element.getAsJsonArray();
                    made.add(new Made(v.get(0).getAsString(), v.get(1).getAsString(), v.get(2).getAsInt(), v.get(3).getAsInt(), v.get(4).getAsInt()));
                }
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("Where the scenes appeared is forgotten", e);
        }
    }

    static void store() {
        if (file == null || !unwritten) {
            return;
        }
        unwritten = false;
        JsonObject json = new JsonObject();
        JsonArray all = new JsonArray();
        for (Made one : made) {
            JsonArray v = new JsonArray();
            v.add(one.of);
            v.add(one.dimension);
            v.add(one.x);
            v.add(one.y);
            v.add(one.z);
            all.add(v);
        }
        json.add("made", all);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, json.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("Where the scenes appeared is not remembered", e);
        }
    }

    static void clear() {
        fresh.clear();
        waiting.clear();
        made.clear();
        kinds = List.of();
        mods.clear();
        shapes.clear();
        asked.clear();
        modsRead = false;
        file = null;
    }
}
