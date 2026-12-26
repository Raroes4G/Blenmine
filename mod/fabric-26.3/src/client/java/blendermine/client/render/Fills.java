package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.link.Message;
import blendermine.core.physics.PhysicsServer;
import blendermine.core.scene.SceneModel;
import blendermine.core.water.Vessel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;

/** The water in the objects that hold some (see {@code Tanks}), and the one of the sea, that is not seen in a boat. */
public final class Fills {
    private static final Identifier WATER = Identifier.withDefaultNamespace("textures/block/water_still.png");
    private static final double NEAR = 64;
    /** Images in that one, one above the other. */
    private static final int FRAMES = 32;

    /** Scene, "|", object -> how full, now and a tick before. */
    private static final Map<String, double[]> fills = new HashMap<>();
    private static final Map<SceneModel.Mesh, Vessel> vessels = new WeakHashMap<>();
    private static boolean failed;
    /** Surfaces in the last frame: for the tests. */
    public static int drawn;

    private Fills() {}

    public static void receive(Message message) {
        for (Map.Entry<String, JsonElement> scene : message.json.getAsJsonObject("scenes").entrySet()) {
            for (Map.Entry<String, JsonElement> one : ((JsonObject) scene.getValue()).entrySet()) {
                double now = one.getValue().getAsDouble();
                fills.merge(scene.getKey() + "|" + one.getKey(), new double[] {now, now}, (old, fresh) -> new double[] {fresh[0], old[1]});
            }
        }
    }

    public static void tick() {
        fills.values().forEach(fill -> fill[1] += (fill[0] - fill[1]) * 0.35);
    }

    public static double fill(String scene, String object) {
        double[] fill = fills.get(scene + "|" + object);
        return fill == null ? Double.NaN : fill[1];
    }

    static double[] invert(double[] m) {
        double a = m[5] * m[10] - m[6] * m[9], b = m[6] * m[8] - m[4] * m[10], c = m[4] * m[9] - m[5] * m[8], d = m[0] * a + m[1] * b + m[2] * c;
        if (Math.abs(d) < 1e-12) {
            return null;
        }
        double[] r = {a / d, (m[2] * m[9] - m[1] * m[10]) / d, (m[1] * m[6] - m[2] * m[5]) / d, b / d, (m[0] * m[10] - m[2] * m[8]) / d, (m[2] * m[4] - m[0] * m[6]) / d, c / d,
                (m[1] * m[8] - m[0] * m[9]) / d, (m[0] * m[5] - m[1] * m[4]) / d}, out = new double[12];
        for (int row = 0; row < 3; row++) {
            System.arraycopy(r, row * 3, out, row * 4, 3);
            out[row * 4 + 3] = -(r[row * 3] * m[3] + r[row * 3 + 1] * m[7] + r[row * 3 + 2] * m[11]);
        }
        return out;
    }

    /** With what the game lists for a frame. */
    public static void submit(CameraRenderState camera, SubmitNodeCollector collector) {
        drawn = 0;
        Minecraft mc = Minecraft.getInstance();
        if (failed || fills.isEmpty() || BlenderMineClient.studio() == null || mc.level == null) {
            return;
        }
        try {
            for (ClientScene scene : BlenderMineClient.studio().scenes()) {
                Message told = scene.model() == null || !scene.entry().shownIn(mc.level.dimension().identifier().toString()) ? null : scene.model().extra("tight");
                if (told == null || !told.json.has("vessels")) {
                    continue;
                }
                for (JsonElement element : told.json.getAsJsonArray("vessels")) {
                    vessel(mc, camera, collector, scene, element.getAsJsonObject().get("name").getAsString());
                }
            }
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The water in the objects cannot be drawn", e);
            failed = true;
        }
    }

    private static void vessel(Minecraft mc, CameraRenderState camera, SubmitNodeCollector collector, ClientScene scene, String name) {
        SceneModel model = scene.model();
        for (SceneModel.Instance instance : model.instances()) {
            if (!instance.key().equals(name)) {
                continue;
            }
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            Vessel vessel = mesh == null ? null : vessels.computeIfAbsent(mesh, Vessel::of);
            if (vessel == null) {
                return;
            }
            float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            SceneModel.Animation animation = scene.entry().playing() ? model.animation() : null;
            float frame = animation == null ? -1 : (float) (((double) mc.level.getGameTime() + partial) / 20 * animation.fps % animation.frames);
            float[] matrix = new float[16];
            if (BlenderMineClient.studio().moves(scene)) {
                scene.motion().matrix(instance, model.animation(), partial, frame, matrix);
            } else if (animation == null || !animation.matrix(name, frame, matrix)) {
                System.arraycopy(instance.matrix(), 0, matrix, 0, 16);
            }
            double[] m = PhysicsServer.toWorld(scene.entry(), matrix), back = matrix[15] == 0 ? null : invert(m);
            if (back == null || camera.pos.distanceToSqr(m[3], m[7], m[11]) > NEAR * NEAR) {
                return;
            }
            Vessel.Tilt tilt = vessel.tilt(m);
            double level = tilt.level(fill(scene.entry().id(), name) * tilt.cells);
            if (!Double.isNaN(level)) {
                double y = m[7] + Math.min(level, tilt.rim);
                draw(mc, camera, collector, vessel.surface(tilt, m, back, y, false), y, false);
            }
            if (tilt.cells > 0) { // over all of it: the sea around is not in it
                double y = m[7] + tilt.rim - 0.01;
                draw(mc, camera, collector, vessel.surface(tilt, m, back, y, true), y, true);
            }
            return;
        }
    }

    private static void draw(Minecraft mc, CameraRenderState camera, SubmitNodeCollector collector, List<double[]> strips, double y, boolean mask) {
        if (strips.isEmpty()) {
            return;
        }
        drawn += mask ? 0 : 1;
        Vec3 eyes = camera.pos;
        double[] one = strips.get(strips.size() / 2);
        BlockPos at = BlockPos.containing((one[0] + one[1]) / 2, y + 0.3, one[2]);
        int light = LightCoordsUtil.getLightCoords(mc.level, at), color = BiomeColors.getAverageWaterColor(mc.level, at);
        // the texture of the game is grey and lets one see through: what is under it is dark
        int r = (int) ((color >> 16 & 255) * 0.95), g = (int) ((color >> 8 & 255) * 0.95), b = (int) ((color & 255) * 0.95);
        float step = 1F / FRAMES, first = (mc.level.getGameTime() / 2 % FRAMES) * step;
        PoseStack pose = new PoseStack();
        pose.translate(-eyes.x, y - eyes.y, -eyes.z);
        double ox = Math.floor(one[0]), oz = Math.floor(one[2]);
        collector.submitCustomGeometry(pose, mask ? RenderTypes.waterMask() : RenderTypes.entitySolid(WATER), (last, out) -> {
            for (double[] s : strips) {
                double[][] corners = {{s[0], s[2]}, {s[3], s[5]}, {s[4], s[5]}, {s[1], s[2]}};
                for (int side = 0; side < (mask ? 1 : 2); side++) {
                    for (int i = 0; i < 4; i++) {
                        double[] c = corners[side == 0 ? i : 3 - i];
                        if (mask) {
                            out.addVertex(last, (float) c[0], 0, (float) c[1]);
                        } else {
                            float u = (float) Math.clamp((c[0] - ox) * 0.5 % 1, 0.01, 0.99), v = first + step * (float) Math.clamp((c[1] - oz) * 0.5 % 1, 0.02, 0.98);
                            out.addVertex(last, (float) c[0], 0, (float) c[1]).setColor(r, g, b, 255).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(last, 0, 1, 0);
                        }
                    }
                }
            }
        });
    }

    public static void clear() {
        fills.clear();
        failed = false;
    }
}
