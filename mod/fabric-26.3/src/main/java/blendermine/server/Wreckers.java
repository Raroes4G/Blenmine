package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.solid.SolidScene;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import blendermine.water.Wrecks;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Objects of Blender that break the blocks they meet (extra "wreckers", see {@code wreck.py}): a wrecking ball, a meteorite, a drill.
 * One that falls spends its energy on it; one that an animation or a script moves breaks all that is not too hard. What was there is
 * remembered: it comes back after a while, or with a command.
 */
public final class Wreckers {
    /** Joules for a block of hardness 1, and for one that holds by nothing; blocks in one tick; and remembered for each dimension. */
    private static final double JOULES = 3000, LEAST = 300;
    private static final int PER_TICK = 600, KEPT = 60_000, FLYING = 10;

    /**
     * @param force how much stronger than its weight tells
     * @param hard  the hardest block it breaks, as the game counts: 1.5 for stone, 50 for obsidian
     * @param mends seconds after which the blocks are back, or 0
     * @param boom  the strength of its explosion when it lands, or 0 (4 is TNT)
     */
    public record How(String name, Set<String> keys, double force, double hard, boolean rubble, boolean drops, double mends, double boom) {}

    private record Gone(BlockPos at, Wrecks.Broken what, String scene, long due) {}

    private static final Map<SceneModel, Map<String, How>> read = new WeakHashMap<>();
    /** By dimension; the last one broken is the last. */
    private static final Map<String, LinkedHashMap<Long, Gone>> journal = new HashMap<>();
    private static Path file;
    private static boolean unwritten;
    private static int left, flying;
    /** Blocks broken since the world started: for the tests. */
    public static int broken;

    private Wreckers() {}

    static Map<String, How> of(SceneModel model) {
        Message extra = model == null ? null : model.extra("wreckers");
        if (extra == null) {
            return Map.of();
        }
        return read.computeIfAbsent(model, m -> {
            Map<String, How> out = new HashMap<>();
            for (JsonElement element : extra.json.getAsJsonArray("objects")) {
                JsonObject o = element.getAsJsonObject();
                Set<String> keys = new LinkedHashSet<>();
                o.getAsJsonArray("keys").forEach(key -> keys.add(key.getAsString()));
                String name = o.get("name").getAsString();
                out.put(name, new How(name, keys, Math.max(0, o.get("force").getAsDouble()), o.get("hard").getAsDouble(), o.get("rubble").getAsBoolean(), o.get("drops").getAsBoolean(),
                        o.get("mends").getAsDouble(), Math.clamp(o.get("boom").getAsDouble(), 0, 20)));
            }
            return out;
        });
    }

    /** The one that a body is, or null. */
    static How body(SceneServer scenes, String scene, String name) {
        return of(scenes.shown(scene)).get(name);
    }

    /** What a block takes to break, in joules; infinite if it does not. */
    private static double cost(ServerLevel level, BlockPos pos, BlockState state, How how) {
        float hardness = state.getDestroySpeed(level, pos);
        return hardness < 0 || hardness > how.hard ? Double.POSITIVE_INFINITY : (LEAST + hardness * JOULES) / Math.max(how.force, 1e-3);
    }

    /**
     * Something that falls meets a block.
     *
     * @return the energy it took, 0 if there is nothing to break, infinite if it holds
     */
    static double meet(ServerLevel level, String scene, How how, int x, int y, int z, double energy, double[] speed) {
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = level.isLoaded(pos) ? level.getBlockState(pos) : null;
        if (state == null || state.isAir() || !state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty()) {
            return 0;
        }
        double cost = state.getCollisionShape(level, pos).isEmpty() ? 0 : cost(level, pos, state, how);
        if (cost > energy || left <= 0) {
            return Double.POSITIVE_INFINITY;
        }
        smash(level, scene, how, pos, state, speed);
        return cost;
    }

    private static void smash(ServerLevel level, String scene, How how, BlockPos pos, BlockState state, double[] speed) {
        left--;
        broken++;
        boolean drops = how.drops && how.mends <= 0;
        if (drops) {
            Block.dropResources(state, level, pos, state.hasBlockEntity() ? level.getBlockEntity(pos) : null);
        }
        Wrecks.Broken was = Wrecks.take(level, pos);
        if (was == null) {
            return;
        }
        LinkedHashMap<Long, Gone> gone = journal.computeIfAbsent(name(level), d -> new LinkedHashMap<>());
        gone.putIfAbsent(pos.asLong(), new Gone(pos.immutable(), was, scene, how.mends <= 0 ? Long.MAX_VALUE : level.getGameTime() + (long) (how.mends * 20)));
        if (gone.size() > KEPT) {
            gone.remove(gone.keySet().iterator().next());
        }
        unwritten = true;
        if (flying > 0 && how.rubble && state.isSolidRender() && level.getRandom().nextFloat() < 0.45F) {
            flying--;
            FallingBlockEntity piece = FallingBlockEntity.fall(level, pos, state);
            double v = Math.sqrt(speed[0] * speed[0] + speed[1] * speed[1] + speed[2] * speed[2]) / 20, throw_ = Math.min(v * 0.5, 0.9);
            var random = level.getRandom();
            piece.setDeltaMovement(speed[0] / 20 * 0.45 + (random.nextDouble() - 0.5) * throw_, Math.abs(speed[1]) / 20 * 0.25 + random.nextDouble() * throw_ * 0.7 + 0.05,
                    speed[2] / 20 * 0.45 + (random.nextDouble() - 0.5) * throw_);
            piece.dropItem = false;
            if (how.mends > 0) {
                piece.disableDrop(); // it would lie where the block comes back
            }
        }
        if (level.getRandom().nextInt(4) == 0 || left > PER_TICK - 6) {
            level.levelEvent(LevelEvent.PARTICLES_DESTROY_BLOCK, pos, Block.getId(state));
        }
        level.updateNeighborsAt(pos, state.getBlock());
    }

    static void tick(MinecraftServer server, SceneServer scenes) {
        left = PER_TICK;
        flying = FLYING;
        long time = server.overworld().getGameTime() + 1;
        scenes.extras("wreckers", (entry, model) -> {
            if (!entry.placed()) {
                return;
            }
            ServerLevel level = level(server, entry.dimension());
            SolidScene solid = scenes.solid(entry.id());
            if (level == null || solid == null || !level.isPositionEntityTicking(BlockPos.containing(entry.x(), entry.y(), entry.z())) || scenes.looked(entry.id())) {
                return;
            }
            for (How how : of(model).values()) {
                for (String key : how.keys) {
                    if (model.physical() != null && model.physical().part(key) != null && model.physical().part(key).body() >= 0) {
                        continue; // it falls: the simulation asks
                    }
                    Set<Long> cells = new LinkedHashSet<>();
                    double[] speed = solid.sweep(key, time, entry.playing(), 4000, (x, y, z) -> cells.add(BlockPos.asLong(x, y, z)));
                    if (speed == null) {
                        continue;
                    }
                    for (long cell : cells) {
                        BlockPos pos = BlockPos.of(cell);
                        BlockState state = left > 0 && level.isLoaded(pos) ? level.getBlockState(pos) : null;
                        if (state != null && !state.isAir() && state.getFluidState().isEmpty() && cost(level, pos, state, how) < Double.POSITIVE_INFINITY) {
                            smash(level, entry.id(), how, pos, state, speed);
                        }
                    }
                }
            }
        });
        if (server.getTickCount() % 10 == 0) {
            mend(server, null, server.overworld().getGameTime());
        }
        if (unwritten && server.getTickCount() % 600 == 0) {
            store();
        }
    }

    /** Puts back what is due; or all that a scene has broken. Returns how many. */
    static int mend(MinecraftServer server, String scene, long now) {
        int count = 0;
        for (Map.Entry<String, LinkedHashMap<Long, Gone>> one : journal.entrySet()) {
            ServerLevel level = level(server, one.getKey());
            if (level == null) {
                continue;
            }
            for (Iterator<Gone> it = one.getValue().values().iterator(); it.hasNext(); ) {
                Gone gone = it.next();
                if ((scene == null ? gone.due <= now : gone.scene.equals(scene)) && level.isLoaded(gone.at)) {
                    Wrecks.put(level, gone.at, gone.what);
                    it.remove();
                    unwritten = true;
                    count++;
                }
            }
        }
        return count;
    }

    private static String name(Level level) {
        return level.dimension().identifier().toString();
    }

    static ServerLevel level(MinecraftServer server, String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (name(level).equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- what is kept

    static void start(Path folder) {
        file = folder.resolve("wrecked.nbt");
        journal.clear();
        if (!Files.exists(file)) {
            return;
        }
        try {
            CompoundTag all = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            for (Tag tag : all.getListOrEmpty("levels")) {
                CompoundTag level = (CompoundTag) tag;
                List<BlockState> palette = new ArrayList<>();
                for (Tag state : level.getListOrEmpty("palette")) {
                    palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK, (CompoundTag) state));
                }
                LinkedHashMap<Long, Gone> gone = journal.computeIfAbsent(level.getStringOr("dimension", ""), d -> new LinkedHashMap<>());
                for (Tag one : level.getListOrEmpty("blocks")) {
                    CompoundTag block = (CompoundTag) one;
                    long at = block.getLongOr("at", 0);
                    gone.put(at, new Gone(BlockPos.of(at), new Wrecks.Broken(palette.get(block.getIntOr("state", 0)), block.getCompound("inside").orElse(null)),
                            block.getStringOr("scene", ""), block.getLongOr("due", Long.MAX_VALUE)));
                }
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("What the objects of Blender have broken is forgotten", e);
        }
    }

    static void store() {
        if (file == null || !unwritten) {
            return;
        }
        unwritten = false;
        ListTag levels = new ListTag();
        journal.forEach((dimension, gone) -> {
            if (gone.isEmpty()) {
                return;
            }
            Map<BlockState, Integer> palette = new LinkedHashMap<>();
            ListTag blocks = new ListTag();
            for (Gone one : gone.values()) {
                CompoundTag block = new CompoundTag();
                block.putLong("at", one.at.asLong());
                block.putInt("state", palette.computeIfAbsent(one.what.state(), s -> palette.size()));
                block.putString("scene", one.scene);
                block.putLong("due", one.due);
                if (one.what.inside() != null) {
                    block.put("inside", one.what.inside().copy());
                }
                blocks.add(block);
            }
            ListTag names = new ListTag();
            palette.keySet().forEach(state -> names.add(NbtUtils.writeBlockState(state)));
            CompoundTag level = new CompoundTag();
            level.putString("dimension", dimension);
            level.put("palette", names);
            level.put("blocks", blocks);
            levels.add(level);
        });
        CompoundTag all = new CompoundTag();
        all.put("levels", levels);
        NbtUtils.addCurrentDataVersion(all);
        try {
            Files.createDirectories(file.getParent());
            Path part = file.resolveSibling("wrecked.nbt.part");
            NbtIo.writeCompressed(all, part);
            Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            BlenderMine.LOG.warn("What the objects of Blender have broken is not on the disk", e);
        }
    }

    static void clear() {
        journal.clear();
        file = null;
    }

    /** For the tests. */
    public static int remembered() {
        return journal.values().stream().mapToInt(Map::size).sum();
    }
}
