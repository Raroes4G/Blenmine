package blendermine.client;

import blendermine.BlenderMine;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.pack.PackFormat;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.resources.Resource;

/**
 * Textures of the game painted in Blender: Blender asks for one, then sends what was painted, with roughness, metal,
 * relief and light in the LabPBR format that shader packs read. They go to the resource pack « Blenmine », which is
 * switched on.
 */
public final class TexturePack {
    public static final String NAME = "Blenmine";
    /** How 0.12.3 and before called the pack: what is painted there must not be lost. */
    private static final String BEFORE = "BlenderMine";
    private static final Pattern PATH = Pattern.compile("([a-z0-9_.-]+:)?[a-z0-9_./-]+");
    private static final Pattern SUFFIX = Pattern.compile("(|_s|_n|_e)");

    private TexturePack() {}

    /** @return whether it was about textures */
    public static boolean receive(Studio studio, Message message) {
        switch (message.type()) {
            case "mc_texture_get" -> send(studio, message);
            case "mc_texture_put" -> put(message);
            case "mc_texture_done" -> done(message.integer("count"));
            default -> {
                return false;
            }
        }
        return true;
    }

    /** {@code block/oak_planks} or {@code minecraft:block/oak_planks}: the file of the texture, or null if it is not a name. */
    static Identifier texture(String path, String suffix) {
        if (path == null || !PATH.matcher(path).matches() || path.contains("..") || !SUFFIX.matcher(suffix).matches()) {
            return null;
        }
        Identifier name = Identifier.tryParse(path.contains(":") ? path : "minecraft:" + path);
        return name == null ? null : name.withPath(p -> "textures/" + p + suffix + ".png");
    }

    public static Path folder() {
        return Minecraft.getInstance().getResourcePackDirectory().resolve(NAME);
    }

    /** The pack of an older version takes the new name, with all its textures. */
    private static void adopt() throws IOException {
        Path before = folder().resolveSibling(BEFORE);
        if (!Files.exists(folder()) && Files.isRegularFile(before.resolve("pack.mcmeta"))) {
            Files.move(before, folder());
        }
    }

    private static void send(Studio studio, Message message) {
        String path = message.string("path");
        Identifier file = texture(path, "");
        JsonObject json = Message.json("mc_texture");
        json.addProperty("path", path);
        json.addProperty("request", message.integer("request"));
        byte[] pixels = new byte[0];
        Optional<Resource> resource = file == null ? Optional.empty() : Minecraft.getInstance().getResourceManager().getResource(file);
        if (resource.isPresent()) {
            try (InputStream in = resource.get().open(); NativeImage image = NativeImage.read(in)) {
                int w = image.getWidth(), h = Math.min(image.getHeight(), image.getWidth() * 64); // animated: every frame, one under the other
                pixels = new byte[w * h * 4];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int argb = image.getPixel(x, y), at = (y * w + x) * 4;
                        pixels[at] = (byte) (argb >> 16);
                        pixels[at + 1] = (byte) (argb >> 8);
                        pixels[at + 2] = (byte) argb;
                        pixels[at + 3] = (byte) (argb >>> 24);
                    }
                }
                json.addProperty("width", w);
                json.addProperty("height", h);
            } catch (IOException | RuntimeException e) {
                BlenderMine.LOG.warn("The texture {} cannot be read", path, e);
                pixels = new byte[0];
            }
        }
        json.addProperty("found", pixels.length > 0);
        studio.post(Message.of(json, pixels));
    }

    private static void put(Message message) {
        Identifier file = texture(message.string("path"), message.string("suffix"));
        int w = message.integer("width"), h = message.integer("height");
        ByteBuffer pixels = message.blob();
        if (file == null || w < 1 || h < 1 || w > 4096 || h > 4096 * 64 || pixels.capacity() < w * h * 4) {
            BlenderMineClient.tell(true, "texture_refused", message.string("path"));
            return;
        }
        Path target = folder().resolve("assets").resolve(file.getNamespace()).resolve(file.getPath()).normalize();
        if (!target.startsWith(folder())) {
            return;
        }
        try (NativeImage image = new NativeImage(w, h, false)) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int at = (y * w + x) * 4;
                    int argb = (pixels.get(at + 3) & 0xFF) << 24 | (pixels.get(at) & 0xFF) << 16 | (pixels.get(at + 1) & 0xFF) << 8 | pixels.get(at + 2) & 0xFF;
                    image.setPixel(x, y, argb);
                }
            }
            adopt();
            Files.createDirectories(target.getParent());
            image.writeToFile(target);
            describe();
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The texture {} cannot be written", target, e);
            BlenderMineClient.tell(true, "texture_refused", message.string("path"));
        }
    }

    private static void describe() throws IOException {
        Path meta = folder().resolve("pack.mcmeta");
        PackFormat format = SharedConstants.getCurrentVersion().packVersion(PackType.CLIENT_RESOURCES);
        String text = "{\n  \"pack\": {\n    \"description\": \"Textures painted in Blender (Blenmine)\",\n    \"min_format\": " + format.major()
                + ",\n    \"max_format\": " + format.major() + "\n  }\n}\n";
        if (!Files.exists(meta) || !Files.readString(meta, StandardCharsets.UTF_8).equals(text)) {
            Files.writeString(meta, text, StandardCharsets.UTF_8);
        }
    }

    /** All is written: the pack is switched on (last, so above the others) and the game reloads its resources. */
    private static void done(int count) {
        Minecraft mc = Minecraft.getInstance();
        PackRepository packs = mc.getResourcePackRepository();
        packs.reload();
        String id = "file/" + NAME;
        if (packs.getPack(id) == null) {
            BlenderMineClient.tell(true, "texture_pack_missing");
            return;
        }
        if (!packs.getSelectedIds().contains(id)) {
            List<String> selected = new ArrayList<>(packs.getSelectedIds());
            selected.add(id);
            packs.setSelected(selected);
            mc.options.updateResourcePacks(packs); // saves the options and reloads
        } else {
            mc.reloadResourcePacks();
        }
        BlenderMineClient.tell(false, "textures_written", count);
    }
}
