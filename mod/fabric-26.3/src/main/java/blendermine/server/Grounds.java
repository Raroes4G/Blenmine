package blendermine.server;

import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import blendermine.water.Wrecks;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import it.unimi.dsi.fastutil.shorts.ShortSet;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * The ground of the world dug and filled as {@code ground.py} says. What is filled is made of what the place is made of: grass or sand
 * on top when it is under the sky, earth under it, then stone.
 */
public final class Grounds {
    private static final int MOST = 1_000_000;

    private Grounds() {}

    /** A block of the ground, and not of a tree or of a house. */
    public static boolean natural(BlockState state) {
        return state.isSolidRender() && !state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS) && !state.is(BlockTags.PLANKS) && !state.is(BlockTags.WOOL) && !state.hasBlockEntity();
    }

    /** What lies on the ground, by layer: the one on top, the three under it, and the rest. */
    private record Layers(BlockState top, BlockState under, BlockState deep, int height) {}

    private static boolean soil(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.SNOW_BLOCK) || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.NETHERRACK) || state.is(BlockTags.NYLIUM);
    }

    private static Layers layers(ServerLevel level, int x, int z, int from) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int y = Math.min(from, level.getMaxY());
        while (y > level.getMinY() && !natural(level.getBlockState(pos.set(x, y, z)))) {
            y--;
        }
        if (y <= level.getMinY()) {
            return null;
        }
        BlockState top = level.getBlockState(pos), under = top, deep = null;
        for (int d = 1; d < 40 && y - d > level.getMinY(); d++) {
            BlockState state = level.getBlockState(pos.set(x, y - d, z));
            if (!natural(state)) {
                continue;
            }
            if (d == 1) {
                under = state;
            }
            if (!soil(state) && d >= 2) {
                deep = state;
                break;
            }
        }
        return new Layers(top, under, deep == null ? under : deep, y);
    }

    static void receive(ServerPlayer player, SceneServer scenes, Message message) {
        SceneEntry entry = scenes.get(message.string("id"));
        ServerLevel level = Wreckers.level(player.level().getServer(), message.string("dimension"));
        int removed = message.integer("removed"), added = message.integer("added");
        ByteBuffer data = message.blob();
        if (entry == null || level == null || !WorldScenes.peer(player).canEdit() || removed < 0 || added < 0 || (long) removed + added > MOST || data.remaining() < (removed + added) * 12L) {
            return;
        }
        List<BlockPos> dug = new ArrayList<>(removed), filled = new ArrayList<>(added);
        for (int i = 0; i < removed + added; i++) {
            BlockPos pos = new BlockPos(data.getInt(), data.getInt(), data.getInt());
            if (level.isLoaded(pos) && !level.isOutsideBuildHeight(pos)) {
                (i < removed ? dug : filled).add(pos);
            }
        }
        try {
            int[] done = shape(level, entry, dug, filled, message.flag("grass"));
            JsonObject json = Message.json("scene_ground_done");
            json.addProperty("removed", done[0]);
            json.addProperty("added", done[1]);
            WorldScenes.peer(player).send(Message.of(json));
        } catch (IOException e) {
            blendermine.BlenderMine.LOG.warn("The ground is not changed: it could not be taken back", e);
        }
    }

    /** Returns how many blocks were dug, and filled. */
    static int[] shape(ServerLevel level, SceneEntry entry, List<BlockPos> dug, List<BlockPos> filled, boolean grass) throws IOException {
        Wrecks.undo(level);
        Map<BlockPos, BlockState> old = new LinkedHashMap<>(), next = new LinkedHashMap<>();
        Set<Long> columns = new LinkedHashSet<>();
        for (BlockPos pos : dug) {
            columns.add(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        }
        for (BlockPos pos : filled) {
            columns.add(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        }
        // what each place is made of, before anything changes
        Map<Long, Layers> known = new HashMap<>();
        for (long column : columns) {
            int x = BlockPos.getX(column), z = BlockPos.getZ(column);
            known.put(column, layers(level, x, z, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z)));
        }
        BlockState air = Blocks.AIR.defaultBlockState();
        for (BlockPos pos : dug) {
            BlockState state = level.getBlockState(pos);
            if (!state.isAir() && state.getDestroySpeed(level, pos) >= 0 && state.getFluidState().isEmpty()) {
                old.put(pos, state);
                next.put(pos, air);
            }
        }
        int removed = next.size(), added = 0;
        Set<BlockPos> fill = new LinkedHashSet<>(filled);
        for (BlockPos pos : fill) {
            BlockState state = level.getBlockState(pos);
            if (natural(state) && !next.containsKey(pos)) {
                continue;
            }
            Layers layers = known.get(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
            for (int ring = 1; layers == null && ring < 6; ring++) {
                layers = layers(level, pos.getX() + ring, pos.getZ(), pos.getY() + 24);
            }
            int over = 0;
            while (over < 4 && (fill.contains(pos.above(over + 1)) || natural(level.getBlockState(pos.above(over + 1))) && next.get(pos.above(over + 1)) != air)) {
                over++;
            }
            BlockState made = layers == null ? Blocks.STONE.defaultBlockState() : over == 0 && grass ? layers.top : over < 4 ? layers.under : layers.deep;
            old.putIfAbsent(pos, state);
            next.put(pos, made);
            added++;
        }
        if (grass) { // what was dug from the sky down has its skin again
            for (long column : columns) {
                Layers layers = known.get(column);
                if (layers == null || !soil(layers.top)) {
                    continue;
                }
                int x = BlockPos.getX(column), z = BlockPos.getZ(column), y = layers.height;
                BlockPos at = new BlockPos(x, y, z);
                while (y > level.getMinY() && next.get(at) == air) {
                    at = new BlockPos(x, --y, z);
                }
                if (y == layers.height || fill.contains(at)) {
                    continue;
                }
                for (int d = 0; d < 4; d++) {
                    BlockPos under = at.below(d);
                    BlockState state = next.getOrDefault(under, level.getBlockState(under));
                    if (!natural(state) || state.getDestroySpeed(level, under) < 0) {
                        break;
                    }
                    BlockState made = d == 0 ? layers.top : layers.under;
                    if (made != state) {
                        old.putIfAbsent(under, level.getBlockState(under));
                        next.put(under, made);
                    }
                }
            }
        }
        // the flowers and the snow that stood on it
        for (BlockPos pos : List.copyOf(next.keySet())) {
            BlockPos above = pos.above();
            BlockState state = level.getBlockState(above);
            if (next.get(pos) == air && !next.containsKey(above) && !state.isAir() && state.getFluidState().isEmpty() && state.getCollisionShape(level, above).isEmpty()) {
                old.put(above, state);
                next.put(above, air);
            }
        }
        if (next.isEmpty()) {
            return new int[] {0, 0};
        }
        WorldScenes.blocks().replace(level, entry, old, next);
        // the game may be paused behind Blender: the players see it now
        Map<SectionPos, ShortSet> sections = new HashMap<>();
        next.keySet().forEach(pos -> sections.computeIfAbsent(SectionPos.of(pos), key -> new ShortOpenHashSet()).add(SectionPos.sectionRelativePos(pos)));
        sections.forEach((section, changed) -> {
            var chunk = level.getChunk(section.x(), section.z());
            var packet = new ClientboundSectionBlocksUpdatePacket(section, changed, chunk.getSection(chunk.getSectionIndexFromSectionY(section.y())));
            for (ServerPlayer player : level.getChunkSource().chunkMap.getPlayers(chunk.getPos(), false)) {
                player.connection.send(packet);
            }
        });
        // water beside a hole flows in
        for (BlockPos pos : next.keySet()) {
            for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                var fluid = level.getFluidState(pos.relative(side));
                if (!fluid.isEmpty()) {
                    level.scheduleTick(pos.relative(side), fluid.getType(), 5);
                }
            }
        }
        return new int[] {removed, added};
    }
}
