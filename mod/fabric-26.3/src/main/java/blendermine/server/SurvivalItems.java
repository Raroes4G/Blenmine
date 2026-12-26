package blendermine.server;

import blendermine.BlenderMine;
import blendermine.Creations;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.Vec3;

/**
 * A scene as an item of survival (extra "item", see {@code gameplay.py}): it is crafted with the recipe that Blender gives
 * it, placed with a right click (a copy of the scene, its own), and taken back by sneaking and right clicking it with an
 * empty hand. The recipes are those of a data pack of the world, written again when one changes.
 */
public final class SurvivalItems {
    static final String KEY = "blendermine_scene";
    private static final String PACK = "blendermine";
    /** Before the name of its item: it comes from a mod, not from a scene of this world. */
    private static final String MOD = "mod:";

    /** The copies placed from an item, and the scene they come from: only those are taken back. */
    private static final Map<String, String> placed = new LinkedHashMap<>();
    private static Path file;
    private static String written = "";

    private SurvivalItems() {}

    static void register() {
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (level.isClientSide() || !(player instanceof ServerPlayer server) || !(level instanceof ServerLevel serverLevel) || hand != InteractionHand.MAIN_HAND) {
                return InteractionResult.PASS;
            }
            SceneServer scenes = WorldScenes.get();
            if (scenes == null) {
                return InteractionResult.PASS;
            }
            ItemStack held = player.getItemInHand(hand);
            Creations.Creation creation = Creations.of(held.getItem());
            if (creation != null) {
                return place(server, serverLevel, scenes, creation, held, hit.getBlockPos().relative(hit.getDirection()));
            }
            String id = scene(held);
            if (Weapons.weapon(held) != null) {
                return InteractionResult.PASS;
            }
            if (id != null) {
                return place(server, serverLevel, scenes, id, held, hit.getBlockPos().relative(hit.getDirection()), hit.getLocation());
            }
            if (player.isShiftKeyDown() && held.isEmpty()) {
                return take(server, scenes, hit.getLocation());
            }
            BlenderMine.LOG.debug("Use on a block: sneaking {}, empty hand {}", player.isShiftKeyDown(), held.isEmpty());
            return InteractionResult.PASS;
        });
    }

    /** The scene of an item, or null. */
    static String scene(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) {
            return null;
        }
        CompoundTag tag = data.copyTag();
        return tag.getString(KEY).filter(s -> !s.isEmpty()).orElse(null);
    }

    static ItemStack stack(SceneEntry entry, int count) {
        ItemStack stack = new ItemStack(Items.PAPER, Math.clamp(count, 1, 64));
        CompoundTag tag = new CompoundTag();
        tag.putString(KEY, entry.id());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.translatable("blendermine.item.name", entry.name()));
        stack.set(DataComponents.LORE, new ItemLore(List.of(Component.translatable("blendermine.item.lore"))));
        return stack;
    }

    private static InteractionResult place(ServerPlayer player, ServerLevel level, SceneServer scenes, String id, ItemStack held, BlockPos at, Vec3 hit) {
        SceneEntry source = scenes.get(id);
        if (source == null) {
            player.sendSystemMessage(Component.translatable("blendermine.item.gone"));
            return InteractionResult.FAIL;
        }
        // facing who places it, on the ground of the block that was clicked
        float yaw = Math.round((player.getYRot() + 180) / 90F) * 90F;
        SceneEntry copy = scenes.copy(id, level.dimension().identifier().toString(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, yaw);
        if (copy == null) {
            return InteractionResult.FAIL;
        }
        placed.put(copy.id(), id);
        store();
        if (!player.isCreative()) {
            held.shrink(1);
        }
        return InteractionResult.SUCCESS;
    }

    /** What came with a mod of its own (see {@link Creations}). */
    private static InteractionResult place(ServerPlayer player, ServerLevel level, SceneServer scenes, Creations.Creation creation, ItemStack held, BlockPos at) {
        byte[] display = creation.display();
        if (display.length == 0) {
            return InteractionResult.FAIL;
        }
        float yaw = Math.round((player.getYRot() + 180) / 90F) * 90F;
        SceneEntry copy = scenes.fromDisplay(creation.name, level.dimension().identifier().toString(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, yaw, display);
        placed.put(copy.id(), MOD + creation.id);
        store();
        if (!player.isCreative()) {
            held.shrink(1);
        }
        return InteractionResult.SUCCESS;
    }

    private static InteractionResult take(ServerPlayer player, SceneServer scenes, Vec3 hit) {
        String best = null;
        double nearest = Double.MAX_VALUE;
        for (Map.Entry<String, String> one : placed.entrySet()) {
            SceneEntry entry = scenes.get(one.getKey());
            SceneModel model = entry == null ? null : scenes.shown(entry.id());
            if (entry == null || model == null || !entry.shownIn(player.level().dimension().identifier().toString())) {
                continue;
            }
            double distance = entry.distanceTo(hit.x, hit.y, hit.z);
            BlenderMine.LOG.debug("Taking back {}: {} blocks from it, it reaches {}", entry.name(), distance, radius(model) * entry.scale());
            if (distance <= radius(model) * entry.scale() + 0.75 && distance < nearest) {
                nearest = distance;
                best = one.getKey();
            }
        }
        if (best == null) {
            return InteractionResult.PASS;
        }
        String source = placed.remove(best);
        SceneEntry from = scenes.get(source);
        SceneEntry copy = scenes.get(best);
        scenes.delete(best);
        store();
        Creations.Creation creation = source.startsWith(MOD) ? Creations.of(source.substring(MOD.length())) : null;
        ItemStack back = creation != null ? new ItemStack(creation.item) : stack(from != null ? from : copy, 1);
        if (!player.getInventory().add(back)) {
            player.spawnAtLocation((net.minecraft.server.level.ServerLevel) player.level(), back);
        }
        return InteractionResult.SUCCESS;
    }

    private static final Map<SceneModel, Double> radii = new java.util.WeakHashMap<>();

    /** How far from its origin the scene goes, in blocks. */
    static double radius(SceneModel model) {
        return radii.computeIfAbsent(model, m -> {
            double most = 0.5;
            for (SceneModel.Instance instance : m.instances()) {
                SceneModel.Mesh mesh = m.mesh(instance.mesh());
                if (mesh == null) {
                    continue;
                }
                float[] t = instance.matrix();
                for (int i = 0; i < mesh.corners(); i++) {
                    int o = i * SceneModel.CORNER;
                    float x = mesh.data().getFloat(o), y = mesh.data().getFloat(o + 4), z = mesh.data().getFloat(o + 8);
                    double wx = t[0] * x + t[1] * y + t[2] * z + t[3], wy = t[4] * x + t[5] * y + t[6] * z + t[7], wz = t[8] * x + t[9] * y + t[10] * z + t[11];
                    most = Math.max(most, Math.sqrt(wx * wx + wy * wy + wz * wz));
                }
            }
            return most;
        });
    }

    // ---------------------------------------------------------------- what is kept, recipes

    static void start(MinecraftServer server, Path folder) {
        file = folder.resolve("items.json");
        placed.clear();
        written = "";
        try {
            if (Files.exists(file)) {
                JsonParser.parseString(Files.readString(file)).getAsJsonObject().entrySet().forEach(e -> placed.put(e.getKey(), e.getValue().getAsString()));
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The scenes placed as items are forgotten", e);
        }
    }

    private static void store() {
        if (file == null) {
            return;
        }
        JsonObject json = new JsonObject();
        placed.forEach(json::addProperty);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, json.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("The scenes placed as items are not remembered", e);
        }
    }

    /** Now and then: the recipes of the scenes, as a data pack of the world; reloaded when they change. */
    static void tick(MinecraftServer server, SceneServer scenes) {
        if (server.getTickCount() % 100 != 7) {
            return;
        }
        Map<String, String> recipes = new HashMap<>();
        scenes.extras("item", (entry, model) -> {
            if (placed.containsKey(entry.id()) || entry.generated()) {
                return; // a copy has the recipe of its scene
            }
            String recipe = recipe(model.extra("item"), result(entry));
            if (recipe != null) {
                recipes.put(entry.id(), recipe);
            }
        });
        scenes.extras("weapon", (entry, model) -> {
            Message weapon = model.extra("weapon");
            String recipe = placed.containsKey(entry.id()) || entry.generated() ? null : recipe(weapon, Weapons.result(entry, weapon));
            if (recipe != null) {
                recipes.put(entry.id(), recipe);
            }
        });
        if (!Creations.alone()) {
            recipes.put("grapple", Holding.recipe());
        }
        String now = new java.util.TreeMap<>(recipes).toString();
        if (now.equals(written)) {
            return;
        }
        written = now;
        Path pack = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).resolve(PACK);
        try {
            Path folder = pack.resolve("data").resolve("blendermine").resolve("recipe");
            Files.createDirectories(folder);
            try (var old = Files.list(folder)) {
                for (Path one : old.toList()) {
                    Files.deleteIfExists(one);
                }
            }
            Files.writeString(pack.resolve("pack.mcmeta"), "{\"pack\":{\"description\":\"Blenmine: the recipes of the scenes\",\"min_format\":121,\"max_format\":999}}",
                    StandardCharsets.UTF_8);
            for (Map.Entry<String, String> recipe : recipes.entrySet()) {
                Files.writeString(folder.resolve("scene_" + recipe.getKey() + ".json"), recipe.getValue(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            BlenderMine.LOG.warn("The recipes of the scenes cannot be written", e);
            return;
        }
        var repository = server.getPackRepository();
        repository.reload();
        Collection<String> selected = new ArrayList<>(repository.getSelectedIds());
        String id = "file/" + PACK;
        if (!selected.contains(id) && repository.getAvailableIds().contains(id)) {
            selected.add(id);
        }
        server.reloadResources(selected);
    }

    /** A shaped recipe of the game, or null without any ingredient. */
    static String recipe(Message item, String result) {
        JsonObject made = new JsonObject();
        made.addProperty("id", result);
        return recipe(item, made);
    }

    static String recipe(Message item, JsonObject result) {
        JsonArray slots = item.json.getAsJsonArray("recipe");
        if (slots == null || slots.size() != 9) {
            return null;
        }
        Map<String, String> keys = new LinkedHashMap<>();
        StringBuilder[] rows = {new StringBuilder(), new StringBuilder(), new StringBuilder()};
        String letters = "ABCDEFGHI";
        for (int i = 0; i < 9; i++) {
            String ingredient = slots.get(i).getAsString().strip();
            if (ingredient.isEmpty()) {
                rows[i / 3].append(' ');
                continue;
            }
            String letter = keys.entrySet().stream().filter(e -> e.getValue().equals(ingredient)).map(Map.Entry::getKey).findFirst().orElse(null);
            if (letter == null) {
                letter = String.valueOf(letters.charAt(keys.size()));
                keys.put(letter, ingredient.contains(":") || ingredient.startsWith("#") ? ingredient : "minecraft:" + ingredient);
            }
            rows[i / 3].append(letter);
        }
        if (keys.isEmpty()) {
            return null;
        }
        JsonObject json = new JsonObject();
        json.addProperty("type", "minecraft:crafting_shaped");
        json.addProperty("category", "misc");
        JsonArray pattern = new JsonArray();
        for (StringBuilder row : rows) {
            pattern.add(row.toString());
        }
        json.add("pattern", pattern);
        JsonObject key = new JsonObject();
        keys.forEach(key::addProperty);
        json.add("key", key);
        result.addProperty("count", Math.clamp(item.integer("count"), 1, 64));
        json.add("result", result);
        return json.toString();
    }

    /** The paper that places a scene of this world. */
    private static JsonObject result(SceneEntry entry) {
        JsonObject result = new JsonObject();
        result.addProperty("id", "minecraft:paper");
        JsonObject components = new JsonObject();
        JsonObject data = new JsonObject();
        data.addProperty(KEY, entry.id());
        components.add("minecraft:custom_data", data);
        JsonObject name = new JsonObject();
        name.addProperty("translate", "blendermine.item.name");
        JsonArray with = new JsonArray();
        with.add(entry.name());
        name.add("with", with);
        name.addProperty("fallback", "Scene: " + entry.name());
        components.add("minecraft:custom_name", name);
        result.add("components", components);
        return result;
    }
}
