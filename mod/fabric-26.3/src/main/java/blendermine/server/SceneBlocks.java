package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.scene.Voxels;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import blendermine.water.Wrecks;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.state.BlockState;

/** What scenes do to the blocks of the world: meshes become blocks, and the lamps of Blender give light. */
final class SceneBlocks {
    /** The average colours of blocks without a pattern. */
    private static final String[] NAMES = {"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue",
            "brown", "green", "red", "black"};
    private static final int[] CONCRETE = {0xCFD5D6, 0xE06101, 0xA9309F, 0x2489C7, 0xF1AF15, 0x5EA918, 0xD6658F, 0x373A3E, 0x7D7D73, 0x157788, 0x64209C, 0x2D2F8F,
            0x603C20, 0x495B24, 0x8E2121, 0x080A0F};
    private static final int[] TERRACOTTA = {0xD2B2A1, 0xA25426, 0x96586D, 0x716D8A, 0xBA8523, 0x677635, 0xA24E4F, 0x3A2A24, 0x876B62, 0x575B5B, 0x764656, 0x4A3C5B,
            0x4D3324, 0x4C532A, 0x8F3D2F, 0x251710};

    private final MinecraftServer server;
    /** A file for each conversion that can be taken back. */
    private final Path steps;
    /** Scene -> its lamps: x, y, z in Blender, level. */
    private final Map<String, List<double[]>> lamps = new HashMap<>();
    /** Scene -> where there is a light block because of it, as "dimension x y z". */
    private final Map<String, Set<String>> lit = new HashMap<>();
    private final Path file;

    SceneBlocks(MinecraftServer server, Path folder) {
        this.server = server;
        file = folder.resolve("lights.json");
        steps = folder.resolve("undo");
        try {
            if (Files.exists(file)) {
                JsonParser.parseString(Files.readString(file)).getAsJsonObject().entrySet().forEach(scene -> {
                    Set<String> places = new HashSet<>();
                    scene.getValue().getAsJsonArray().forEach(place -> places.add(place.getAsString()));
                    lit.put(scene.getKey(), places);
                });
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The lights of the scenes are forgotten", e);
        }
    }

    // ---------------------------------------------------------------- meshes

    /** @param block its name, or "" to follow the colours. Returns how many were placed. */
    int build(ServerLevel level, SceneEntry scene, List<Voxels.Voxel> voxels, String block) throws IOException {
        return build(level, scene, voxels, List.of(), block);
    }

    /** @param dug blocks deleted in Blender, which become air unless the mesh puts something there */
    int build(ServerLevel level, SceneEntry scene, List<Voxels.Voxel> voxels, List<int[]> dug, String block) throws IOException {
        BlockState same = block.isEmpty() ? null : named(block);
        if (!block.isEmpty() && same == null) {
            throw new IllegalArgumentException(block);
        }
        Wrecks.undo(level); // what a wave has broken is there for who builds
        Map<String, BlockState> materials = new HashMap<>();
        Map<BlockPos, BlockState> old = new LinkedHashMap<>(), next = new LinkedHashMap<>();
        for (Voxels.Voxel voxel : voxels) {
            BlockPos pos = new BlockPos(voxel.x(), voxel.y(), voxel.z());
            if (level.isOutsideBuildHeight(pos) || !level.isLoaded(pos)) {
                continue;
            }
            BlockState state = same != null ? same : stateOf(voxel, materials), there = level.getBlockState(pos);
            if (there != state) {
                old.put(pos, there);
                next.put(pos, state);
            } else {
                next.remove(pos); // the last one wins
                old.remove(pos);
            }
        }
        Set<BlockPos> placed = new HashSet<>();
        for (Voxels.Voxel voxel : voxels) {
            placed.add(new BlockPos(voxel.x(), voxel.y(), voxel.z()));
        }
        for (int[] cell : dug) {
            BlockPos pos = new BlockPos(cell[0], cell[1], cell[2]);
            BlockState there = level.isLoaded(pos) && !level.isOutsideBuildHeight(pos) ? level.getBlockState(pos) : null;
            if (there != null && !placed.contains(pos) && !there.isAir()) {
                old.put(pos, there);
                next.put(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            }
        }
        if (!next.isEmpty()) {
            remember(level, scene, old);
            next.forEach((pos, state) -> level.setBlock(pos, state, QUIET));
        }
        return next.size();
    }

    /** A scene that appears in a new part of the world as blocks: nothing there is remembered. Returns how many. */
    int grow(ServerLevel level, List<Voxels.Voxel> voxels) {
        Map<String, BlockState> materials = new HashMap<>();
        int count = 0;
        for (Voxels.Voxel voxel : voxels) {
            BlockPos pos = new BlockPos(voxel.x(), voxel.y(), voxel.z());
            if (!level.isOutsideBuildHeight(pos) && level.isLoaded(pos)) {
                level.setBlock(pos, stateOf(voxel, materials), QUIET);
                count++;
            }
        }
        return count;
    }

    /** Other blocks at these places; the old ones can be taken back. */
    void replace(ServerLevel level, SceneEntry scene, Map<BlockPos, BlockState> old, Map<BlockPos, BlockState> next) throws IOException {
        remember(level, scene, old);
        next.forEach((pos, state) -> level.setBlock(pos, state, QUIET));
    }

    /**
     * The blocks the scene would become, as a structure of the game: in the world for structure blocks and
     * {@code /place template minecraft:<name>}, and in a data pack that another world can take
     * ({@code /place template blendermine:<name>}). Returns the name, and how many blocks.
     */
    Object[] export(String name, List<Voxels.Voxel> voxels, String block) throws java.io.IOException {
        BlockState same = block.isEmpty() ? null : named(block);
        if (!block.isEmpty() && same == null) {
            throw new IllegalArgumentException(block);
        }
        if (voxels.isEmpty()) {
            return new Object[] {"", 0};
        }
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Voxels.Voxel v : voxels) {
            minX = Math.min(minX, v.x());
            minY = Math.min(minY, v.y());
            minZ = Math.min(minZ, v.z());
            maxX = Math.max(maxX, v.x());
            maxY = Math.max(maxY, v.y());
            maxZ = Math.max(maxZ, v.z());
        }
        Map<String, BlockState> materials = new HashMap<>();
        Map<BlockState, Integer> palette = new java.util.LinkedHashMap<>();
        ListTag blocks = new ListTag();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (Voxels.Voxel voxel : voxels) {
            if (!seen.add(BlockPos.asLong(voxel.x(), voxel.y(), voxel.z()))) {
                continue;
            }
            BlockState state = same != null ? same : stateOf(voxel, materials);
            CompoundTag entry = new CompoundTag();
            entry.put("pos", ints(voxel.x() - minX, voxel.y() - minY, voxel.z() - minZ));
            entry.putInt("state", palette.computeIfAbsent(state, s -> palette.size()));
            blocks.add(entry);
        }
        ListTag states = new ListTag();
        palette.keySet().forEach(state -> states.add(NbtUtils.writeBlockState(state)));
        CompoundTag structure = new CompoundTag();
        structure.put("size", ints(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1));
        structure.put("palette", states);
        structure.put("blocks", blocks);
        structure.put("entities", new ListTag());
        NbtUtils.addCurrentDataVersion(structure);
        String file = slug(name);
        Path generated = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.GENERATED_DIR).resolve("minecraft/structure/" + file + ".nbt");
        java.nio.file.Files.createDirectories(generated.getParent());
        NbtIo.writeCompressed(structure, generated);
        Path pack = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).resolve("blendermine_structures");
        Path packed = pack.resolve("data/blendermine/structure/" + file + ".nbt");
        java.nio.file.Files.createDirectories(packed.getParent());
        NbtIo.writeCompressed(structure, packed);
        var format = net.minecraft.SharedConstants.getCurrentVersion().packVersion(net.minecraft.server.packs.PackType.SERVER_DATA);
        java.nio.file.Files.writeString(pack.resolve("pack.mcmeta"), "{\n  \"pack\": {\n    \"description\": \"Structures made in Blender with Blenmine\",\n"
                + "    \"min_format\": [" + format.major() + ", " + format.minor() + "],\n    \"max_format\": [" + format.major() + ", " + format.minor() + "]\n  }\n}\n");
        return new Object[] {file, blocks.size()};
    }

    /** A name a structure can have: lower case letters, digits, _ and -. */
    static String slug(String name) {
        String plain = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        return plain.isEmpty() ? "scene" : plain.substring(0, Math.min(plain.length(), 48));
    }

    private static ListTag ints(int... values) {
        ListTag list = new ListTag();
        for (int v : values) {
            list.add(net.minecraft.nbt.IntTag.valueOf(v));
        }
        return list;
    }

    private BlockState stateOf(Voxels.Voxel voxel, Map<String, BlockState> materials) {
        BlockState state = materials.computeIfAbsent(voxel.material(), name -> {
            BlockState found = named(name);
            return found == null ? Blocks.AIR.defaultBlockState() : found; // air: no block is called so
        });
        return state.isAir() ? nearest(voxel.color()) : state;
    }

    // ---------------------------------------------------------------- undo

    private static final int MAX_STEPS = 20;
    /** What a chest holds is in the step: it must not also fall on the ground. */
    private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;

    /** The conversions that can be taken back, the last one first. They outlive the world being closed. */
    List<Path> steps() {
        if (!Files.isDirectory(steps)) {
            return List.of();
        }
        try (var files = Files.list(steps)) {
            return files.filter(file -> file.getFileName().toString().matches("\\d+\\.nbt")).sorted(Comparator.comparing((Path file) -> file.getFileName().toString()).reversed())
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** The blocks that are about to be replaced, with what they contain, in a file of the world. */
    private void remember(ServerLevel level, SceneEntry scene, Map<BlockPos, BlockState> old) throws IOException {
        Map<BlockState, Integer> palette = new LinkedHashMap<>();
        long[] places = new long[old.size()];
        int[] states = new int[old.size()];
        ListTag entities = new ListTag();
        int i = 0;
        for (Map.Entry<BlockPos, BlockState> block : old.entrySet()) {
            places[i] = block.getKey().asLong();
            states[i++] = palette.computeIfAbsent(block.getValue(), s -> palette.size());
            BlockEntity entity = block.getValue().hasBlockEntity() ? level.getBlockEntity(block.getKey()) : null;
            if (entity != null) {
                entities.add(entity.saveWithFullMetadata(level.registryAccess()));
            }
        }
        ListTag names = new ListTag();
        palette.keySet().forEach(state -> names.add(NbtUtils.writeBlockState(state)));
        CompoundTag step = new CompoundTag();
        step.putString("dimension", level.dimension().identifier().toString());
        step.putString("scene", scene.id());
        step.putString("name", scene.name());
        step.put("palette", names);
        step.putLongArray("places", places);
        step.putIntArray("states", states);
        step.put("entities", entities);
        NbtUtils.addCurrentDataVersion(step);
        List<Path> known = steps();
        long number = known.isEmpty() ? 0 : Long.parseLong(known.getFirst().getFileName().toString().replace(".nbt", ""));
        Files.createDirectories(steps);
        NbtIo.writeCompressed(step, steps.resolve(String.format(Locale.ROOT, "%014d.nbt", Math.max(number + 1, System.currentTimeMillis()))));
        for (Path file : known.subList(Math.min(known.size(), MAX_STEPS - 1), known.size())) {
            Files.deleteIfExists(file);
        }
    }

    /** Puts back what the last conversion replaced, and shows the scene again. Returns its name and how many blocks; null if there is none. */
    Object[] undo(SceneServer scenes) throws IOException {
        List<Path> known = steps();
        if (known.isEmpty()) {
            return null;
        }
        CompoundTag step = NbtIo.readCompressed(known.getFirst(), NbtAccounter.unlimitedHeap());
        ServerLevel level = null;
        for (ServerLevel one : server.getAllLevels()) {
            level = one.dimension().identifier().toString().equals(step.getStringOr("dimension", "")) ? one : level;
        }
        long[] places = step.getLongArray("places").orElse(new long[0]);
        int[] states = step.getIntArray("states").orElse(new int[0]);
        if (level != null) {
            Wrecks.undo(level);
            List<BlockState> palette = new ArrayList<>();
            for (net.minecraft.nbt.Tag name : step.getListOrEmpty("palette")) {
                palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK, (CompoundTag) name));
            }
            for (int i = 0; i < places.length; i++) {
                level.setBlock(BlockPos.of(places[i]), palette.get(states[i]), QUIET);
            }
            for (net.minecraft.nbt.Tag tag : step.getListOrEmpty("entities")) {
                CompoundTag saved = (CompoundTag) tag;
                BlockPos pos = new BlockPos(saved.getIntOr("x", 0), saved.getIntOr("y", 0), saved.getIntOr("z", 0));
                BlockState state = level.getBlockState(pos);
                BlockEntity entity = BlockEntity.loadStatic(pos, state, saved, level.registryAccess());
                if (entity != null) {
                    level.setBlockEntity(entity);
                    entity.setChanged();
                    level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
                }
            }
        }
        Files.deleteIfExists(known.getFirst());
        SceneEntry entry = scenes.get(step.getStringOr("scene", ""));
        if (entry != null) {
            scenes.update(entry.hidden(false));
        }
        return new Object[] {step.getStringOr("name", ""), places.length};
    }

    /** "Oak Planks", "oak_planks.001" and "minecraft:oak_planks" are the same; or null. */
    private static BlockState named(String name) {
        String plain = name.toLowerCase(Locale.ROOT).strip().replaceAll("\\.\\d+$", "").replace(' ', '_');
        Identifier id = plain.isEmpty() ? null : Identifier.tryParse(plain);
        return id == null || !BuiltInRegistries.BLOCK.containsKey(id) ? null : BuiltInRegistries.BLOCK.getValue(id).defaultBlockState();
    }

    private static BlockState nearest(int color) {
        int best = 0;
        double closest = Double.MAX_VALUE;
        for (int i = 0; i < 32; i++) {
            int other = i < 16 ? CONCRETE[i] : TERRACOTTA[i - 16];
            double dr = (color >> 16 & 255) - (other >> 16 & 255), dg = (color >> 8 & 255) - (other >> 8 & 255), db = (color & 255) - (other & 255);
            double middle = ((color >> 16 & 255) + (other >> 16 & 255)) / 512.0; // the eye is not the same for each
            double distance = (2 + middle) * dr * dr + 4 * dg * dg + (3 - middle) * db * db;
            if (distance < closest) {
                closest = distance;
                best = i;
            }
        }
        return named(NAMES[best % 16] + (best < 16 ? "_concrete" : "_terracotta"));
    }

    // ---------------------------------------------------------------- lamps

    void lamps(String scene, List<double[]> now) {
        lamps.put(scene, now);
    }

    /** Where a lamp should be and is not, where one is and should not be: as far as the world is loaded. */
    void light(SceneServer scenes) {
        boolean changed = false;
        Set<String> all = new HashSet<>(lamps.keySet());
        all.addAll(lit.keySet());
        for (String id : all) {
            SceneEntry entry = scenes.get(id);
            if (entry != null && !lamps.containsKey(id)) {
                continue; // not read yet
            }
            Map<String, Integer> wanted = new HashMap<>();
            if (entry != null && entry.placed()) {
                for (double[] lamp : lamps.getOrDefault(id, List.of())) {
                    double[] at = Motion.world(entry, lamp);
                    wanted.merge(entry.dimension() + " " + (int) Math.floor(at[0]) + " " + (int) Math.floor(at[1]) + " " + (int) Math.floor(at[2]), (int) lamp[3], Math::max);
                }
            }
            Set<String> placed = lit.computeIfAbsent(id, key -> new HashSet<>());
            for (String place : List.copyOf(placed)) {
                if (!wanted.containsKey(place) && set(place, 0)) {
                    placed.remove(place);
                    changed = true;
                }
            }
            for (Map.Entry<String, Integer> place : wanted.entrySet()) {
                if (set(place.getKey(), place.getValue()) && placed.add(place.getKey())) {
                    changed = true;
                }
            }
            if (placed.isEmpty()) {
                lit.remove(id);
                if (entry == null) {
                    lamps.remove(id);
                }
            }
        }
        if (changed) {
            store();
        }
    }

    /** True if it is done: the place is loaded. Only touches the air, and its own light. */
    private boolean set(String place, int brightness) {
        String[] parts = place.split(" ");
        for (ServerLevel level : server.getAllLevels()) {
            if (!level.dimension().identifier().toString().equals(parts[0])) {
                continue;
            }
            BlockPos pos = new BlockPos(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
            if (!level.isLoaded(pos) || level.isOutsideBuildHeight(pos)) {
                return false;
            }
            BlockState old = level.getBlockState(pos);
            if (old.isAir() || old.is(Blocks.LIGHT)) {
                BlockState state = brightness == 0 ? Blocks.AIR.defaultBlockState() : Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, brightness);
                if (old != state) {
                    level.setBlockAndUpdate(pos, state);
                }
                return true;
            }
            return brightness == 0; // someone built there since
        }
        return false;
    }

    private void store() {
        JsonObject json = new JsonObject();
        lit.forEach((scene, places) -> {
            JsonArray array = new JsonArray();
            places.forEach(array::add);
            json.add(scene, array);
        });
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, json.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("The lights of the scenes are not remembered", e);
        }
    }

    static List<double[]> read(JsonArray items) {
        List<double[]> lamps = new ArrayList<>();
        for (JsonElement element : items) {
            JsonArray item = element.getAsJsonArray();
            lamps.add(new double[] {item.get(0).getAsDouble(), item.get(1).getAsDouble(), item.get(2).getAsDouble(), Math.clamp(item.get(3).getAsInt(), 1, 15)});
        }
        return lamps;
    }
}
