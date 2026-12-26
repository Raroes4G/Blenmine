package blendermine.water;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.water.Deluge;
import blendermine.core.water.Ground;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The blocks that waves have broken in the world. Each is kept as it was, with what it contained, until the wave has not
 * come yet: when the animation starts again, when the water is changed or its scene goes. Nothing falls on the ground, or
 * there would be two of it. What is kept is also on the disk: a game cut short does not lose a house.
 */
public final class Wrecks {
    /** A block that comes or goes tells nobody: its neighbours stay as they are, and it keeps what it holds. */
    public static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS
            | Block.UPDATE_SKIP_ON_PLACE;
    private static final int PER_TICK = 6000;

    /** @param inside what it contains, or null */
    public record Broken(BlockState state, CompoundTag inside) {}

    /** What the client knows; set by the client. */
    public static Function<Level, Long2ObjectMap<BlockState>> clientOriginals = level -> new Long2ObjectOpenHashMap<>();
    public static BiPredicate<Level, BlockPos> clientOwn = (level, pos) -> false;

    private static Wrecks now;
    private static boolean working;

    /** What a level has without any wave, where that is something else than what is there. */
    public static Long2ObjectMap<BlockState> originals(Level level) {
        if (level.isClientSide()) {
            return clientOriginals.apply(level);
        }
        Long2ObjectOpenHashMap<BlockState> out = new Long2ObjectOpenHashMap<>();
        Map<Long, Long2ObjectOpenHashMap<Broken>> squares = now == null ? null : now.journal.get(name(level));
        if (squares != null) {
            squares.values().forEach(square -> square.forEach((pos, broken) -> out.put((long) pos, broken.state)));
        }
        return out;
    }

    /** This change is the work of a wave. */
    static boolean own(Level level, BlockPos pos) {
        return level.isClientSide() ? clientOwn.test(level, pos) : working;
    }

    private static String name(Level level) {
        return level.dimension().identifier().toString();
    }

    // ---------------------------------------------------------------- one block

    /** What is there goes; null if there was nothing, or nothing that breaks. Any side. */
    public static Broken take(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return null;
        }
        BlockEntity entity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
        Broken broken = new Broken(state, entity == null ? null : entity.saveWithFullMetadata(level.registryAccess()));
        level.setBlock(pos, state.getFluidState().createLegacyBlock(), QUIET);
        return broken;
    }

    /** It is back, unless someone has built there since. Any side. */
    public static void put(Level level, BlockPos pos, Broken broken) {
        BlockState there = level.getBlockState(pos);
        if (!there.isAir() && !there.equals(broken.state.getFluidState().createLegacyBlock()) && !there.canBeReplaced()) {
            return;
        }
        level.setBlock(pos, broken.state, QUIET);
        if (broken.inside != null) {
            BlockEntity entity = BlockEntity.loadStatic(pos, broken.state, broken.inside, level.registryAccess());
            if (entity != null) {
                level.setBlockEntity(entity);
                if (level instanceof ServerLevel) {
                    entity.setChanged();
                }
                level.sendBlockUpdated(pos, broken.state, broken.state, Block.UPDATE_CLIENTS);
            }
        }
    }

    // ---------------------------------------------------------------- the server

    /** Up to where a square is broken: the first blocks of a result. */
    private record Done(Deluge.Result result, int count) {}

    private final MinecraftServer server;
    private final Path file;
    private final Consumer<Message> everyone;
    /** Dimension, square, place -> what was there. */
    private final Map<String, Map<Long, Long2ObjectOpenHashMap<Broken>>> journal = new HashMap<>();
    private final Map<String, Map<Long, Done>> done = new HashMap<>();
    private boolean unwritten;
    private int ticks, left;
    private CompletableFuture<Void> writing = CompletableFuture.completedFuture(null);
    /** Since the last message. */
    private final Map<String, LongArrayList> gone = new HashMap<>(), back = new HashMap<>();

    private Wrecks(MinecraftServer server, Path folder, Consumer<Message> everyone) {
        this.server = server;
        this.everyone = everyone;
        file = folder.resolve("flood.nbt");
        read();
    }

    public static void start(MinecraftServer server, Path folder, Consumer<Message> everyone) {
        now = new Wrecks(server, folder, everyone);
    }

    /** The world closes: everything is put back where it can be, so that it is whole without this mod too. */
    public static void stop() {
        if (now != null) {
            now.restore(null);
            now.write();
            now.writing.join();
            now = null;
        }
    }

    /** Before something changes the blocks of a level as if no wave were there. */
    public static void undo(ServerLevel level) {
        if (now != null) {
            now.restore(level);
            now.tell();
        }
    }

    /** All that is broken, for a player who comes. */
    public static List<Message> all() {
        List<Message> out = new ArrayList<>();
        if (now != null) {
            now.journal.forEach((dimension, squares) -> {
                LongArrayList places = new LongArrayList();
                squares.values().forEach(square -> places.addAll(square.keySet()));
                out.add(now.message(dimension, places, new LongArrayList(), true));
            });
        }
        return out;
    }

    /** How many blocks are broken now, in all the world. */
    public static int count() {
        int[] sum = new int[1];
        if (now != null) {
            now.journal.values().forEach(squares -> squares.values().forEach(square -> sum[0] += square.size()));
        }
        return sum[0];
    }

    public static void tick() {
        if (now != null) {
            now.follow();
        }
    }

    private void follow() {
        ticks++;
        left = PER_TICK;
        for (ServerLevel level : server.getAllLevels()) {
            String name = name(level);
            Map<Long, Long2ObjectOpenHashMap<Broken>> squares = journal.get(name);
            LongSet wanted = new LongOpenHashSet();
            if (Waters.states(level).stream().anyMatch(state -> state.story != null)) {
                double reach = Math.min(160, server.getPlayerList().getViewDistance() * 16);
                for (ServerPlayer player : level.players()) {
                    Waters.prepare(level, player.getX(), player.getZ(), reach);
                    for (int rx = Deluges.region(player.getX() - reach); rx <= Deluges.region(player.getX() + reach); rx++) {
                        for (int rz = Deluges.region(player.getZ() - reach); rz <= Deluges.region(player.getZ() + reach); rz++) {
                            wanted.add(ChunkPos.pack(rx, rz));
                        }
                    }
                }
            }
            if (squares != null) {
                wanted.addAll(squares.keySet());
            }
            for (long square : wanted) {
                square(level, name, square);
            }
        }
        tell();
        if (unwritten && ticks % 40 == 0 && writing.isDone()) {
            write();
        }
    }

    private void square(ServerLevel level, String name, long square) {
        int rx = ChunkPos.getX(square), rz = ChunkPos.getZ(square);
        Deluges.Region region = Waters.region(level, rx, rz);
        Map<Long, Done> known = done.computeIfAbsent(name, key -> new HashMap<>());
        Done before = known.get(square);
        Deluge.Result result = region.result;
        if (result == null) {
            if (region.story == null && (before != null || journal.containsKey(name) && journal.get(name).containsKey(square))) { // no wave any more
                if (sync(level, name, square, null, 0)) {
                    known.remove(square);
                }
            }
            return;
        }
        double clock = Waters.clock(level, rx, rz);
        int count = Double.isNaN(clock) ? 0 : result.broken(clock);
        boolean again = ticks % 100 == (square & 63); // what was not loaded may be now
        if (before != null && before.result == result && !again) {
            for (int i = before.count; i < count && left > 0; i++) {
                take(level, name, square, place(result, i));
            }
            for (int i = before.count - 1; i >= count && left > 0; i--) {
                back(level, name, square, place(result, i));
            }
            if (left <= 0) {
                return; // the rest, all at once, in the next tick
            }
        } else if (!sync(level, name, square, result, count)) {
            return;
        }
        known.put(square, new Done(result, count));
    }

    private static long place(Deluge.Result result, int i) {
        return BlockPos.asLong(result.broken[i * 3], result.broken[i * 3 + 1], result.broken[i * 3 + 2]);
    }

    /** Makes a square what it should be, whatever it is. False if there was not enough time for all of it. */
    private boolean sync(ServerLevel level, String name, long square, Deluge.Result result, int count) {
        LongSet wanted = new LongOpenHashSet();
        for (int i = 0; i < count; i++) {
            wanted.add(place(result, i));
        }
        Long2ObjectOpenHashMap<Broken> broken = journal.getOrDefault(name, Map.of()).get(square);
        for (long place : broken == null ? new long[0] : broken.keySet().toLongArray()) {
            if (left > 0 && !wanted.contains(place)) {
                back(level, name, square, place);
            }
        }
        for (long place : wanted) {
            if (left > 0 && (broken == null || !broken.containsKey(place))) {
                take(level, name, square, place);
            }
        }
        return left > 0;
    }

    private void take(ServerLevel level, String name, long square, long place) {
        BlockPos pos = BlockPos.of(place);
        Map<Long, Long2ObjectOpenHashMap<Broken>> squares = journal.computeIfAbsent(name, key -> new HashMap<>());
        Long2ObjectOpenHashMap<Broken> broken = squares.computeIfAbsent(square, key -> new Long2ObjectOpenHashMap<>());
        if (broken.containsKey(place) || !level.isLoaded(pos)) {
            return;
        }
        working = true;
        try {
            Broken was = take(level, pos);
            if (was != null) {
                left--;
                unwritten = true;
                broken.put(place, was);
                gone.computeIfAbsent(name, key -> new LongArrayList()).add(place);
            }
        } finally {
            working = false;
        }
    }

    private void back(ServerLevel level, String name, long square, long place) {
        BlockPos pos = BlockPos.of(place);
        Long2ObjectOpenHashMap<Broken> broken = journal.getOrDefault(name, Map.of()).get(square);
        if (broken == null || !broken.containsKey(place) || !level.isLoaded(pos)) {
            return;
        }
        working = true;
        try {
            put(level, pos, broken.remove(place));
        } finally {
            working = false;
        }
        left--;
        unwritten = true;
        back.computeIfAbsent(name, key -> new LongArrayList()).add(place);
        if (broken.isEmpty()) {
            journal.get(name).remove(square);
        }
    }

    /** @param only a level, or null for all */
    private void restore(ServerLevel only) {
        for (ServerLevel level : server.getAllLevels()) {
            String name = name(level);
            if (only != null && only != level || !journal.containsKey(name)) {
                continue;
            }
            left = Integer.MAX_VALUE;
            for (long square : List.copyOf(journal.get(name).keySet())) {
                sync(level, name, square, null, 0);
            }
            done.remove(name);
        }
    }

    // ---------------------------------------------------------------- for the players

    private void tell() {
        for (Map<String, LongArrayList> one : List.of(gone, back)) {
            for (String dimension : List.copyOf(one.keySet())) {
                LongArrayList out = gone.remove(dimension), in = back.remove(dimension);
                everyone.accept(message(dimension, out == null ? new LongArrayList() : out, in == null ? new LongArrayList() : in, false));
            }
        }
    }

    private Message message(String dimension, LongArrayList gone, LongArrayList back, boolean all) {
        JsonObject json = Message.json("flood_broken");
        json.addProperty("dimension", dimension);
        json.addProperty("gone", gone.size());
        json.addProperty("back", back.size());
        json.addProperty("all", all);
        ByteBuffer out = ByteBuffer.allocate(gone.size() * 12 + back.size() * 8).order(ByteOrder.LITTLE_ENDIAN);
        Map<Long, Long2ObjectOpenHashMap<Broken>> squares = journal.getOrDefault(dimension, Map.of());
        for (long place : gone) {
            long square = ChunkPos.pack(Deluges.region(BlockPos.getX(place)), Deluges.region(BlockPos.getZ(place)));
            Broken broken = squares.containsKey(square) ? squares.get(square).get(place) : null;
            out.putLong(place).putInt(broken == null ? 0 : Block.getId(broken.state));
        }
        for (long place : back) {
            out.putLong(place);
        }
        return Message.of(json, out.array());
    }

    // ---------------------------------------------------------------- on the disk

    private void write() {
        unwritten = false;
        ListTag levels = new ListTag();
        journal.forEach((dimension, squares) -> {
            Map<BlockState, Integer> palette = new LinkedHashMap<>();
            LongArrayList places = new LongArrayList();
            List<Integer> states = new ArrayList<>();
            ListTag inside = new ListTag();
            squares.values().forEach(square -> square.forEach((place, broken) -> {
                places.add((long) place);
                states.add(palette.computeIfAbsent(broken.state, s -> palette.size()));
                if (broken.inside != null) {
                    inside.add(broken.inside.copy());
                }
            }));
            if (places.isEmpty()) {
                return;
            }
            ListTag names = new ListTag();
            palette.keySet().forEach(state -> names.add(NbtUtils.writeBlockState(state)));
            CompoundTag level = new CompoundTag();
            level.putString("dimension", dimension);
            level.put("palette", names);
            level.putLongArray("places", places.toLongArray());
            level.putIntArray("states", states.stream().mapToInt(i -> i).toArray());
            level.put("entities", inside);
            levels.add(level);
        });
        CompoundTag all = new CompoundTag();
        all.put("levels", levels);
        NbtUtils.addCurrentDataVersion(all);
        writing = writing.thenRunAsync(() -> {
            try {
                if (levels.isEmpty()) {
                    Files.deleteIfExists(file);
                    return;
                }
                Files.createDirectories(file.getParent());
                Path part = file.resolveSibling("flood.nbt.part");
                NbtIo.writeCompressed(all, part);
                Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                BlenderMine.LOG.warn("What the waves have broken is not on the disk", e);
            }
        });
    }

    private void read() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            CompoundTag all = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            for (Tag tag : all.getListOrEmpty("levels")) {
                CompoundTag level = (CompoundTag) tag;
                long[] places = level.getLongArray("places").orElse(new long[0]);
                int[] states = level.getIntArray("states").orElse(new int[0]);
                List<BlockState> palette = new ArrayList<>();
                for (Tag name : level.getListOrEmpty("palette")) {
                    palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK, (CompoundTag) name));
                }
                Map<Long, CompoundTag> inside = new HashMap<>();
                for (Tag one : level.getListOrEmpty("entities")) {
                    CompoundTag saved = (CompoundTag) one;
                    inside.put(BlockPos.asLong(saved.getIntOr("x", 0), saved.getIntOr("y", 0), saved.getIntOr("z", 0)), saved);
                }
                Map<Long, Long2ObjectOpenHashMap<Broken>> squares = journal.computeIfAbsent(level.getStringOr("dimension", ""), key -> new HashMap<>());
                for (int i = 0; i < places.length; i++) {
                    long square = ChunkPos.pack(Deluges.region(BlockPos.getX(places[i])), Deluges.region(BlockPos.getZ(places[i])));
                    squares.computeIfAbsent(square, key -> new Long2ObjectOpenHashMap<>()).put(places[i], new Broken(palette.get(states[i]), inside.get(places[i])));
                }
            }
            BlenderMine.LOG.info("{} blocks broken by waves are to be put back", count(journal));
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("What the waves have broken cannot be read", e);
            try {
                Files.copy(file, file.resolveSibling("flood.damaged.nbt"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // it stays where it is until the next time
            }
        }
    }

    private static int count(Map<String, Map<Long, Long2ObjectOpenHashMap<Broken>>> journal) {
        return journal.values().stream().flatMap(squares -> squares.values().stream()).mapToInt(Map::size).sum();
    }

    static {
        assert Ground.CORE % 16 == 0; // a chunk is in one square
    }
}
