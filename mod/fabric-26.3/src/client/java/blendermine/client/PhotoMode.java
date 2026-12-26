package blendermine.client;

import blendermine.client.bridge.WorldFeed;
import blendermine.client.render.GameView;
import blendermine.client.render.WaterRenderer;
import blendermine.client.screen.BlenderScreen;
import blendermine.client.screen.PhotoScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import java.io.File;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.DoubleConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The photo mode: the game stands still, and a camera goes around the player. Its lens has an aperture and a focus, as a
 * real one ({@code Lens}). The picture is the one of the game; or Blender's Cycles renders the same view (photo.py).
 */
public final class PhotoMode {
    /** How far the camera may go from the player, in blocks. */
    private static final double RANGE = 64;
    /** Fewer for the tests. */
    public static int samples = 128;

    /** What {@code Lens} needs. */
    public record Settings(double fov, double aperture, double focus, double exposure, DoubleConsumer measure, double measureX, double measureY) {}

    private static boolean active, taking;
    private static Vec3 position = Vec3.ZERO, home = Vec3.ZERO;
    private static float yaw, pitch, roll;
    public static double fov = 70, aperture, focus = 6, exposure;
    private static double ahead, side, up;
    private static boolean fast;
    private static long last;
    private static DoubleConsumer measure;
    private static double measureX, measureY;
    /** What happens with the last photo, for the screen. */
    private static Component status = Component.empty();
    /** The photo that Cycles is to render: from where, and what has been asked of Blender for it. */
    private static JsonObject order;
    private static Vec3 orderPosition;
    private static Quaternionf orderRotation;
    private static boolean worldAsked, rendering;
    private static int calm;
    /** For the tests. */
    public static String lastFile = "";

    private PhotoMode() {}

    public static boolean active() {
        return active;
    }

    public static Component status() {
        return status;
    }

    /** Blender is to have the world as it is now. */
    public static boolean needsWorld() {
        return order != null;
    }

    /** The camera is still in the head of the player: nobody wants to see that from the inside. */
    public static boolean inside() {
        return active && position.distanceTo(home) < 0.9;
    }

    /** Cycles has something to do for a photo. */
    public static boolean busy() {
        return order != null || rendering;
    }

    /** The key: opens it, or closes it. */
    public static void toggle(Minecraft mc) {
        if (active) {
            close();
            return;
        }
        if (mc.level == null || mc.player == null || mc.gui.screen() != null) {
            return;
        }
        var camera = mc.gameRenderer.mainCamera();
        home = mc.player.getEyePosition();
        position = camera.position();
        yaw = camera.yRot();
        pitch = camera.xRot();
        roll = 0;
        fov = mc.options.fov().get();
        aperture = 0;
        exposure = 0;
        focus = 6;
        ahead = side = up = 0;
        last = System.nanoTime();
        status = Component.empty();
        active = true;
        mc.gui.setScreen(new PhotoScreen());
    }

    public static void close() {
        if (active) {
            active = false;
            Minecraft mc = Minecraft.getInstance();
            if (mc.gui.screen() instanceof PhotoScreen) {
                mc.gui.setScreen(null);
            }
        }
    }

    // ---------------------------------------------------------------- the camera

    /** Which way it goes, from -1 to 1. */
    public static void move(double ahead, double side, double up, boolean fast) {
        PhotoMode.ahead = ahead;
        PhotoMode.side = side;
        PhotoMode.up = up;
        PhotoMode.fast = fast;
    }

    /** In pixels of the mouse. */
    public static void turn(double dx, double dy) {
        float slow = (float) (fov / 70 * 0.25);
        yaw += (float) dx * slow;
        pitch = Math.clamp(pitch + (float) dy * slow, -90, 90);
    }

    public static void roll(double degrees) {
        roll = (float) degrees;
    }

    public static float roll() {
        return roll;
    }

    /** For the tests. */
    public static void look(Vec3 from, float yaw, float pitch) {
        position = from;
        PhotoMode.yaw = yaw;
        PhotoMode.pitch = pitch;
    }

    private static Quaternionf rotation() {
        return new Quaternionf().rotationYXZ((float) Math.toRadians(180 - yaw), (float) Math.toRadians(-pitch), (float) Math.toRadians(-roll));
    }

    /** The view of this frame, or null. */
    static Cutscenes.Shot shot() {
        if (!active) {
            return null;
        }
        long now = System.nanoTime();
        double dt = Math.min(0.1, (now - last) / 1e9) * (fast ? 14 : 4);
        last = now;
        Quaternionf rotation = rotation();
        if (ahead != 0 || side != 0 || up != 0) {
            Vector3f way = new Vector3f((float) side, 0, (float) -ahead).rotate(rotation);
            Vec3 to = position.add(way.x * dt, way.y * dt + up * dt, way.z * dt), from = to.subtract(home);
            position = from.length() > RANGE ? home.add(from.normalize().scale(RANGE)) : to;
        }
        return new Cutscenes.Shot(position, rotation, (float) fov);
    }

    public static Settings settings() {
        return active ? new Settings(fov, aperture, focus, exposure, measure, measureX, measureY) : null;
    }

    /** The focus goes to what is at this place of the picture (from 0 to 1, from the top left). */
    public static void focusAt(double x, double y) {
        measureX = x;
        measureY = y;
        measure = distance -> focus = Math.clamp(distance, 0.2, 1000);
    }

    public static void measured() {
        measure = null;
    }

    // ---------------------------------------------------------------- the photo of the game

    public static void take() {
        taking = true;
    }

    /** Once the world is drawn, before the interface. */
    public static void drawn(RenderTarget target) {
        if (!taking) {
            return;
        }
        taking = false;
        Minecraft mc = Minecraft.getInstance();
        Screenshot.grab(mc.gameDirectory, null, target, 1, message -> mc.execute(() -> {
            status = message;
            lastFile = "game";
        }));
        mc.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.6F));
    }

    // ---------------------------------------------------------------- the photo of Cycles

    public static void render() {
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        if (busy() || studio == null) {
            return;
        }
        if (studio.phase() == Studio.Phase.OFF) {
            ClientScene near = BlenderMineClient.nearest(mc);
            if (near != null) {
                studio.openQuietly(near.entry().id());
            } else {
                studio.startEmpty("");
            }
        }
        orderPosition = position;
        orderRotation = rotation();
        order = Message.json("mc_photo");
        order.addProperty("fov", fov);
        order.addProperty("aperture", aperture);
        order.addProperty("focus", focus);
        order.addProperty("width", mc.getWindow().getWidth() & ~1);
        order.addProperty("height", mc.getWindow().getHeight() & ~1);
        order.addProperty("samples", samples);
        String name = "blender_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss")) + ".png";
        order.addProperty("path", mc.gameDirectory.toPath().toAbsolutePath().normalize().resolve("screenshots").resolve(name).toString());
        worldAsked = false;
        calm = 0;
        status = Component.translatable("blendermine.photo.starting");
    }

    /** Every tick, also while the game stands still. */
    static void tick(Minecraft mc, Studio studio) {
        if (active && !(mc.gui.screen() instanceof PhotoScreen)) {
            active = false;
        }
        if (order == null) {
            return;
        }
        if (studio == null || studio.phase() == Studio.Phase.OFF && !studio.failure().isEmpty()) {
            order = null;
            status = Component.translatable("blendermine." + (studio == null ? "no_server" : studio.failure())).withStyle(ChatFormatting.GOLD);
            return;
        }
        if (!studio.running()) {
            return;
        }
        if (!worldAsked) {
            worldAsked = true;
            want(studio, true);
        }
        calm = WorldFeed.INSTANCE.complete() ? calm + 1 : 0;
        if (calm < 15) { // its light and its creatures come right after
            status = Component.translatable("blendermine.photo.world", Math.round(WorldFeed.INSTANCE.progress() * 100));
            return;
        }
        double[] water = WaterRenderer.INSTANCE.time(0);
        if (water != null) {
            JsonObject json = Message.json("mc_water");
            JsonArray grown = new JsonArray();
            for (double v : water) {
                grown.add(v);
            }
            json.add("grown", grown);
            studio.post(Message.of(json));
        }
        Matrix4f toEyes = new Matrix4f().rotation(new Quaternionf(orderRotation).conjugate());
        order.add("matrix", WorldFeed.rows(GameView.view(toEyes, orderPosition)));
        order.addProperty("focus", order.get("focus").getAsDouble() / WorldFeed.INSTANCE.sceneToWorld().getScale(new org.joml.Vector3d()).x);
        ClientScene scene = studio.current();
        if (scene != null && scene.model() != null && studio.animates(scene) && scene.model().animation() != null) {
            SceneModel.Animation animation = scene.model().animation();
            order.addProperty("frame", (float) (mc.level.getGameTime() / 20.0 * animation.fps % animation.frames));
        }
        studio.post(Message.of(order));
        order = null;
        rendering = true;
        status = Component.translatable("blendermine.photo.rendering", 0);
    }

    private static void want(Studio studio, boolean on) {
        JsonObject json = Message.json("mc_photo_world");
        json.addProperty("on", on);
        studio.post(Message.of(json));
    }

    /** What Blender says of it. */
    static void receive(Studio studio, Message message) {
        switch (message.string("step")) {
            case "rendering" -> status = Component.translatable("blendermine.photo.rendering", Math.round(message.number("part", 0) * 100));
            case "done" -> {
                rendering = false;
                want(studio, false);
                File file = Path.of(message.string("path")).toFile();
                lastFile = file.toString();
                MutableComponent name = Component.literal(file.getName()).withStyle(style -> style.withUnderlined(true).withClickEvent(new ClickEvent.OpenFile(file)));
                status = Component.translatable("blendermine.photo.done", name);
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.sendSystemMessage(status);
                }
            }
            default -> {
                rendering = false;
                want(studio, false);
                status = Component.translatable("blendermine.photo.failed", message.string("text")).withStyle(ChatFormatting.GOLD);
            }
        }
    }

    /** Blender will not come: nothing is waited for. */
    static void refused() {
        if (order != null) {
            order = null;
            status = Component.empty();
        }
    }

    static void clear() {
        active = taking = rendering = false;
        order = null;
        measure = null;
    }

    /** Blender is on the screen: not both. */
    static boolean possible() {
        return BlenderScreen.active() == null;
    }
}
