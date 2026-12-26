package blendermine.client;

import blendermine.BlenderMine;
import blendermine.core.client.Bundle;
import blendermine.core.client.Installation;
import blendermine.core.client.Parcel;
import blendermine.core.link.Message;
import blendermine.net.ScenePayload;
import blendermine.server.SceneCommands;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/** Scenes that go in one file, and those that come from one: see {@link Parcel}. */
public final class SharedScenes {
    private static boolean busy;

    private SharedScenes() {}

    private static Path home() {
        return Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().normalize().resolve("blendermine");
    }

    /** Where they are written, and where the command looks for them. */
    public static Path folder() {
        return home().resolve("shared");
    }

    private static void later(Runnable task) {
        Minecraft.getInstance().execute(task);
    }

    private static void work(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }

    /** The server gives the files of a saved scene. */
    static void pack(Message message) {
        if (busy) {
            BlenderMineClient.tell(true, "share_busy");
            return;
        }
        busy = true;
        String name = message.string("name");
        BlenderMineClient.tell(false, "share_started", name);
        byte[] bytes = message.bytes();
        int size = Math.clamp(message.integer("display"), 0, bytes.length);
        boolean own = Minecraft.getInstance().hasSingleplayerServer() && message.json.has("file");
        work("Blenmine share", () -> {
            Path home = home(), given = home.resolve("shared-from");
            try {
                Installation installation = Installation.find(home.getParent());
                if (installation == null) {
                    later(() -> BlenderMineClient.tell(true, Bundle.available() || blendermine.core.client.Edition.asks() ? "install_first" : "no_runtime"));
                    return;
                }
                Path blend = own ? Path.of(message.string("file")) : given.resolve("scene.blend");
                if (!own) {
                    Files.createDirectories(given);
                    Files.write(blend, Arrays.copyOfRange(bytes, size, bytes.length));
                }
                Parcel.Packed packed = Parcel.pack(installation, home.resolve("shared-work"), folder(), name, blend, Arrays.copyOf(bytes, size),
                        home.getParent().resolve("logs").resolve("blendermine-share.log"));
                later(() -> told(name, packed));
            } catch (IOException | RuntimeException e) {
                BlenderMine.LOG.warn("The scene cannot be shared", e);
                later(() -> BlenderMineClient.tell(true, "share_failed", String.valueOf(e.getMessage())));
            } finally {
                later(() -> busy = false);
                try {
                    Parcel.delete(given);
                } catch (IOException ignored) {
                    // next time
                }
            }
        });
    }

    private static void told(String name, Parcel.Packed packed) {
        BlenderMineClient.tell(false, "shared", name, packed.file().getFileName().toString());
        if (!packed.missing().isEmpty()) {
            BlenderMineClient.tell(true, "share_missing", String.join(", ", packed.missing().subList(0, Math.min(5, packed.missing().size()))));
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(Component.translatable("blendermine.share_folder").withStyle(style -> style.withColor(ChatFormatting.AQUA)
                    .withUnderlined(true).withClickEvent(new ClickEvent.OpenFile(folder()))));
        }
    }

    /** True if one of these files is a scene: it is then in front of the player. */
    public static boolean drop(List<String> paths) {
        Minecraft mc = Minecraft.getInstance();
        List<String> scenes = paths.stream().filter(path -> path.toLowerCase(Locale.ROOT).endsWith(Parcel.EXTENSION)).toList();
        if (scenes.isEmpty() || mc.level == null || mc.player == null) {
            return false;
        }
        scenes.forEach(path -> receive(Path.of(path)));
        return true;
    }

    public static void receive(Path file) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
            BlenderMineClient.tell(true, "no_server");
            return;
        }
        if (!Files.isRegularFile(file)) {
            BlenderMineClient.tell(true, "share_unknown", file.getFileName().toString());
            return;
        }
        Vec3 at = SceneCommands.placement(mc.player);
        String dimension = mc.level.dimension().identifier().toString();
        boolean own = mc.hasSingleplayerServer();
        work("Blenmine receive", () -> {
            Path folder = home().resolve("shared-in-" + System.nanoTime());
            try {
                Parcel.Unpacked unpacked = Parcel.unpack(file, folder);
                JsonObject json = Message.json("scene_receive");
                json.addProperty("name", unpacked.name());
                json.addProperty("dimension", dimension);
                json.addProperty("x", at.x);
                json.addProperty("y", at.y);
                json.addProperty("z", at.z);
                byte[] both = new byte[0];
                if (own) {
                    json.addProperty("folder", folder.toString()); // the server of this computer takes it from there
                } else {
                    byte[] display = Files.readAllBytes(folder.resolve("display.bmd")), blend = Files.readAllBytes(folder.resolve("scene.blend"));
                    json.addProperty("display", display.length);
                    both = Arrays.copyOf(display, display.length + blend.length);
                    System.arraycopy(blend, 0, both, display.length, blend.length);
                    Parcel.delete(folder);
                }
                Message message = Message.of(json, both);
                later(() -> {
                    if (mc.getConnection() != null && ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
                        ClientPlayNetworking.send(new ScenePayload(message));
                    }
                });
            } catch (Parcel.Newer e) {
                later(() -> BlenderMineClient.tell(true, "share_newer", file.getFileName().toString()));
            } catch (IOException | RuntimeException e) {
                BlenderMine.LOG.warn("{} cannot be read", file, e);
                later(() -> BlenderMineClient.tell(true, "share_damaged", file.getFileName().toString()));
            }
        });
    }
}
