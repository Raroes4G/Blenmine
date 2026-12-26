package blendermine;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * The creations that came as mods of their own (see {@code ModExport}): each is an item of the game, which places a scene.
 * Such a mod holds the scene as the world keeps it, and Blenmine itself inside: neither Blender nor its project is needed.
 */
public final class Creations {
    /** In the root of such a mod. */
    public static final String FILE = "blendermine.creation.json";

    /** A creation of a mod. Its scene is read when it is first needed. */
    public static final class Creation {
        public final Identifier id;
        public final String name;
        public final Item item;
        private final Path display;
        /** Its Python, for its scripts; or null. */
        private final Path python;
        private byte[] bytes;
        private SceneModel model;

        private Creation(Identifier id, String name, Item item, Path display, Path python) {
            this.id = id;
            this.name = name;
            this.item = item;
            this.display = display;
            this.python = python;
        }

        /** As in the {@code display.bmd} of a world. */
        public synchronized byte[] display() {
            if (bytes == null) {
                try {
                    bytes = Files.readAllBytes(display);
                } catch (IOException e) {
                    BlenderMine.LOG.warn("The creation {} cannot be read", id, e);
                    bytes = new byte[0];
                }
            }
            return bytes;
        }

        /** Null if it cannot be read. */
        public synchronized SceneModel model() {
            if (model == null && display().length > 0) {
                try {
                    model = SceneModel.read(new ByteArrayInputStream(display()));
                } catch (IOException e) {
                    BlenderMine.LOG.warn("The creation {} cannot be read", id, e);
                    bytes = new byte[0];
                }
            }
            return model;
        }
    }

    private static final Map<Item, Creation> creations = new LinkedHashMap<>();

    private Creations() {}

    static void register() {
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            Path file = mod.findPath(FILE).orElse(null);
            if (file == null) {
                continue;
            }
            try {
                JsonObject json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
                Identifier id = Identifier.fromNamespaceAndPath(mod.getMetadata().getId(), json.get("item").getAsString());
                Path display = mod.findPath(json.get("display").getAsString()).orElseThrow(() -> new IOException("no scene in it"));
                ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
                Item item = Registry.register(BuiltInRegistries.ITEM, key, new Item(new Item.Properties().setId(key)));
                Path python = json.has("python") ? mod.findPath(json.get("python").getAsString()).orElse(null) : null;
                Creation creation = new Creation(id, json.get("name").getAsString(), item, display, python);
                creations.put(item, creation);
                if (json.has("scripts") && json.get("scripts").getAsBoolean() && creation.model() != null && creation.model().scripts() != null) {
                    blendermine.core.script.ScriptTrust.installed(creation.model().scripts().texts().values());
                }
            } catch (IOException | RuntimeException e) {
                BlenderMine.LOG.warn("The creation of the mod {} is not there", mod.getMetadata().getId(), e);
            }
        }
        if (!creations.isEmpty()) {
            BlenderMine.LOG.info("Creations: {}", creations.values().stream().map(creation -> creation.id.toString()).toList());
            CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(output -> creations.keySet().forEach(item -> output.accept(new ItemStack(item))));
        }
    }

    /** The Python that came with one of them, unpacked; or null. */
    public static Path python() throws IOException {
        if (blendermine.core.client.Edition.bare() || !blendermine.core.script.PocketPython.fits()) {
            return null;
        }
        for (Creation creation : creations.values()) {
            if (creation.python != null) {
                return blendermine.core.script.PythonBox.unpack(Files.readAllBytes(creation.python));
            }
        }
        return null;
    }

    /** What an item places, or null. */
    public static Creation of(Item item) {
        return creations.get(item);
    }

    public static Creation of(String id) {
        return creations.values().stream().filter(creation -> creation.id.toString().equals(id)).findFirst().orElse(null);
    }

    public static Collection<Creation> all() {
        return creations.values();
    }

    /** What its scene says of the item (recipe, solid...), or null. */
    static Message item(Creation creation) {
        return creation.model() == null ? null : creation.model().extra("item");
    }

    /** Blenmine is only here because a creation needs it: its keys and its menus would puzzle who plays. */
    public static boolean alone() {
        return !creations.isEmpty() && FabricLoader.getInstance().getModContainer(BlenderMine.ID).flatMap(ModContainer::getContainingMod).isPresent();
    }
}
