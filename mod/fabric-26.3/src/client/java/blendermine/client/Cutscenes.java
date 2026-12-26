package blendermine.client;

import blendermine.BlenderMine;
import blendermine.client.bridge.WorldFeed;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/**
 * A cutscene of a scene (extra "cutscene", see {@code gameplay.py}): its camera, along the timeline, takes the view of the
 * player; the picture opens and closes in black, and the text strips of the sequencer are its subtitles. The game around
 * goes on; the player stands still, and Escape skips it.
 */
public final class Cutscenes {
    /** Where the eyes are, where they look, and how wide. */
    public record Shot(Vec3 position, Quaternionf rotation, float fov) {}

    private static String scene;
    private static long started;
    private static Message playing;
    /** For the tests: how many have started. */
    public static int count;

    private Cutscenes() {}

    static void register() {
        HudElementRegistry.addLast(BlenderMine.id("cutscene"), (graphics, delta) -> draw(graphics));
        // what the player has (life, hotbar...) is not part of the film
        for (Field field : VanillaHudElements.class.getFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == Identifier.class) {
                try {
                    HudElementRegistry.replaceElement((Identifier) field.get(null), element -> (graphics, delta) -> {
                        if (!playing()) {
                            element.extractRenderState(graphics, delta);
                        }
                    });
                } catch (ReflectiveOperationException | RuntimeException e) {
                    BlenderMine.LOG.warn("A part of the screen stays during cutscenes: {}", field.getName());
                }
            }
        }
    }

    static void play(Studio studio, String id) {
        ClientScene found = studio == null ? null : studio.scene(id);
        Message cutscene = found == null || found.model() == null ? null : found.model().extra("cutscene");
        if (cutscene == null) {
            return;
        }
        scene = id;
        playing = cutscene;
        started = System.nanoTime();
        count++;
    }

    public static boolean playing() {
        return playing != null || PhotoMode.active() || Montage.showing();
    }

    /** Escape: true if it stopped one. */
    public static boolean skip() {
        if (playing == null) {
            return false;
        }
        playing = null;
        return true;
    }

    private static double seconds() {
        return (System.nanoTime() - started) / 1e9;
    }

    /** Once a tick: it ends, and the player stands still meanwhile. */
    static void tick(Minecraft mc) {
        if (playing == null) {
            return;
        }
        if (mc.level == null || seconds() > playing.number("duration", 5)) {
            playing = null;
            return;
        }
        KeyMapping.releaseAll();
    }

    /** The view of the camera of the scene now, or of the photo mode; or null. */
    public static Shot shot() {
        if (PhotoMode.active()) {
            return PhotoMode.shot();
        }
        if (Montage.showing()) {
            return Montage.now();
        }
        Message now = playing;
        Studio studio = BlenderMineClient.studio();
        ClientScene found = now == null || studio == null ? null : studio.scene(scene);
        if (found == null) {
            return null;
        }
        JsonArray cameras = now.json.getAsJsonArray("cameras"), fov = now.json.getAsJsonArray("fov");
        if (cameras == null || cameras.isEmpty()) {
            return null;
        }
        double at = Math.min(seconds() * now.number("fps", 24), cameras.size() - 1);
        int a = (int) Math.floor(at), b = Math.min(a + 1, cameras.size() - 1);
        float t = (float) (at - a);
        SceneEntry entry = found.entry();
        Matrix4d toWorld = WorldFeed.sceneToWorld(entry);
        Matrix4d ma = new Matrix4d(toWorld).mul(rows(cameras.get(a).getAsJsonArray())), mb = new Matrix4d(toWorld).mul(rows(cameras.get(b).getAsJsonArray()));
        Vector3d pa = ma.getTranslation(new Vector3d()), pb = mb.getTranslation(new Vector3d());
        Quaternionf ra = ma.getNormalizedRotation(new Quaternionf()), rb = mb.getNormalizedRotation(new Quaternionf());
        Vector3d p = pa.lerp(pb, t);
        float f = fov == null || fov.isEmpty() ? 70 : fov.get(Math.min(a, fov.size() - 1)).getAsFloat() * (1 - t) + fov.get(Math.min(b, fov.size() - 1)).getAsFloat() * t;
        return new Shot(new Vec3(p.x, p.y, p.z), ra.slerp(rb, t), f);
    }

    private static Matrix4d rows(JsonArray m) {
        double[] v = new double[16];
        for (int i = 0; i < 16; i++) {
            v[i] = m.get(i).getAsDouble();
        }
        return new Matrix4d(v[0], v[4], v[8], v[12], v[1], v[5], v[9], v[13], v[2], v[6], v[10], v[14], v[3], v[7], v[11], v[15]);
    }

    /** The black of the fades, and the subtitles. */
    private static void draw(GuiGraphicsExtractor graphics) {
        Message now = playing;
        if (now == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        int width = graphics.guiWidth(), height = graphics.guiHeight();
        double t = seconds(), duration = now.number("duration", 5);
        JsonArray fade = now.json.getAsJsonArray("fade");
        double in = fade == null ? 0 : fade.get(0).getAsDouble(), out = fade == null ? 0 : fade.get(1).getAsDouble();
        double black = Math.max(in > 0 ? 1 - t / in : 0, out > 0 ? 1 - (duration - t) / out : 0);
        // bars above and under, as in the cinema
        int bar = height / 10;
        graphics.fill(0, 0, width, bar, 0xFF000000);
        graphics.fill(0, height - bar, width, height, 0xFF000000);
        JsonArray subtitles = now.json.getAsJsonArray("subtitles");
        for (int i = 0; subtitles != null && i < subtitles.size(); i++) {
            JsonArray s = subtitles.get(i).getAsJsonArray();
            if (t >= s.get(0).getAsDouble() && t < s.get(1).getAsDouble()) {
                String[] lines = s.get(2).getAsString().split("\\n");
                for (int k = 0; k < lines.length; k++) {
                    graphics.centeredText(mc.font, Component.literal(lines[k]), width / 2, height - bar - 12 * (lines.length - k) - 4, 0xFFFFFFFF);
                }
            }
        }
        graphics.text(mc.font, Component.translatable("blendermine.cutscene.skip"), 4, height - bar + (bar - 8) / 2, 0xFF9A9A9A, false);
        if (black > 0) {
            graphics.fill(0, 0, width, height, (int) (Math.clamp(black, 0, 1) * 255) << 24);
        }
    }
}
