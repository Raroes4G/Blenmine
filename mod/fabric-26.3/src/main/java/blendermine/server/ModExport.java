package blendermine.server;

import blendermine.BlenderMine;
import blendermine.Creations;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/**
 * Writes a scene as a mod of its own: one file, for players and servers who have neither Blenmine nor Blender. In it are the
 * scene as the world shows it (never the project), the item that places it, its recipe if it has one, and Blenmine inside,
 * which Fabric loads once however many creations bring it. Not in the jar for CurseForge (see {@code Edition}).
 */
public final class ModExport {
    private ModExport() {}

    /** Letters, digits and _ only, as names of mods and items are. */
    public static String slug(String name) {
        String plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return plain.isEmpty() ? "creation" : plain.substring(0, Math.min(plain.length(), 48)).replaceAll("_+$", "");
    }

    /** The file, in the folder {@code blendermine/mods} of the game. Takes a moment: not on the thread of the server. */
    static Path write(SceneEntry entry, SceneModel model) throws IOException {
        String slug = slug(entry.name()), id = "bm_" + slug, version = "1.0." + Math.max(0, entry.revision() - 1);
        Path folder = FabricLoader.getInstance().getGameDir().resolve("blendermine").resolve("mods");
        Files.createDirectories(folder);
        Path target = folder.resolve(slug.replace('_', '-') + "-" + version + ".jar"), part = folder.resolve(slug + ".part");
        ModContainer self = FabricLoader.getInstance().getModContainer(BlenderMine.ID).orElseThrow();
        String inside = "META-INF/jars/blendermine-" + self.getMetadata().getVersion().getFriendlyString().replaceAll("[^A-Za-z0-9.+-]", "_") + ".jar";
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(part))) {
            JsonObject mod = new JsonObject();
            mod.addProperty("schemaVersion", 1);
            mod.addProperty("id", id);
            mod.addProperty("version", version);
            mod.addProperty("name", entry.name());
            mod.addProperty("description", "Made with Blender in Minecraft (Blenmine). Place it with its item; no Blender needed.");
            mod.addProperty("environment", "*");
            JsonObject depends = new JsonObject();
            for (var dependency : self.getMetadata().getDependencies()) { // the same as Blenmine
                if (dependency.getKind() == net.fabricmc.loader.api.metadata.ModDependency.Kind.DEPENDS) {
                    JsonArray versions = new JsonArray();
                    dependency.getVersionRequirements().forEach(one -> versions.add(one.toString()));
                    depends.add(dependency.getModId(), versions);
                }
            }
            depends.addProperty(BlenderMine.ID, ">=" + self.getMetadata().getVersion().getFriendlyString());
            mod.add("depends", depends);
            JsonArray jars = new JsonArray();
            JsonObject jar = new JsonObject();
            jar.addProperty("file", inside);
            jars.add(jar);
            mod.add("jars", jars);
            put(zip, "fabric.mod.json", json(mod));
            JsonObject creation = new JsonObject();
            creation.addProperty("format", 1);
            creation.addProperty("name", entry.name());
            creation.addProperty("item", slug);
            creation.addProperty("display", "creation/display.bmd");
            if (model.scripts() != null && !model.scripts().empty()) { // they run in a Python of their own
                creation.addProperty("scripts", true);
                Path python = blendermine.core.client.Installation.python(FabricLoader.getInstance().getGameDir().toAbsolutePath());
                if (python != null && blendermine.core.script.PocketPython.fits()) {
                    creation.addProperty("python", "creation/python-windows-x64.zip");
                    put(zip, "creation/python-windows-x64.zip", blendermine.core.script.PythonBox.pack(python));
                }
            }
            put(zip, Creations.FILE, json(creation));
            put(zip, "creation/display.bmd", SceneModel.toBytes(model.snapshot()));
            // the look of the item is the scene itself (SceneItems); this only says how it is held
            put(zip, "assets/" + id + "/items/" + slug + ".json", "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"" + id + ":item/" + slug + "\"}}");
            put(zip, "assets/" + id + "/models/item/" + slug + ".json", "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"minecraft:block/white_concrete\"}}");
            JsonObject names = new JsonObject();
            names.addProperty("item." + id + "." + slug, entry.name());
            put(zip, "assets/" + id + "/lang/en_us.json", json(names));
            Message item = model.extra("item");
            String recipe = item == null ? null : SurvivalItems.recipe(item, id + ":" + slug);
            if (recipe != null) {
                put(zip, "data/" + id + "/recipe/" + slug + ".json", recipe);
            }
            byte[] own = self(self);
            ZipEntry nested = new ZipEntry(inside);
            nested.setMethod(ZipEntry.STORED); // Fabric reads it in place
            nested.setSize(own.length);
            nested.setCompressedSize(own.length);
            CRC32 crc = new CRC32();
            crc.update(own);
            nested.setCrc(crc.getValue());
            zip.putNextEntry(nested);
            zip.write(own);
            zip.closeEntry();
            put(zip, "README.txt", "Blenmine (GPL-3.0-or-later) is in META-INF/jars, with its licence.\nPython (PSF License) is in creation/python-windows-x64.zip when the scene has scripts, with its licence.\nThe scene itself belongs to whoever made it: they choose its licence.\n");
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(part);
            throw e;
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    private static String json(JsonObject json) {
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(json);
    }

    private static void put(ZipOutputStream zip, String name, String text) throws IOException {
        put(zip, name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    /** Blenmine as a file, wherever it runs from; without the Blender that a complete one carries. */
    private static byte[] self(ModContainer self) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(2 << 20);
        Set<String> known = new HashSet<>();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Path root : self.getRootPaths()) {
                try (var files = Files.walk(root)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        String name = root.relativize(file).toString().replace('\\', '/');
                        if (name.startsWith("blendermine/runtime/") || name.startsWith("blendermine/client/test/") && System.getProperty("blendermine.test") == null || name.startsWith("META-INF/MANIFEST") || !known.add(name)) {
                            continue;
                        }
                        zip.putNextEntry(new ZipEntry(name));
                        try (OutputStream keep = new java.io.FilterOutputStream(zip) {
                            @Override
                            public void write(byte[] b, int off, int len) throws IOException {
                                out.write(b, off, len);
                            }

                            @Override
                            public void close() {}
                        }) {
                            Files.copy(file, keep);
                        }
                        zip.closeEntry();
                    }
                }
            }
        }
        return out.toByteArray();
    }
}
