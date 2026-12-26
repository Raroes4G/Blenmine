package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.mixin.GameRendererAccessor;
import blendermine.core.client.ClientScene;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * The creatures, the players and the things on the ground that the objects of Blender mirror. What is around an object is a picture
 * that is a little late ({@link Probes}), where what moves would be seen twice; so these are drawn alone, at every frame, as the
 * object sees them, each in a small picture that stands in the world where the creature is. {@code surface.fsh} looks there first.
 */
final class Crowd {
    static final Crowd INSTANCE = new Crowd();

    static final int MOST = 8;
    private static final int COLUMNS = 4, SIZE = 192;
    /** Beyond, in blocks, it is too small in what the object mirrors. */
    private static final double REACH = 20;

    /** @param at   the middle of its picture; {@code side} and {@code up}, from there to its edges */
    private record Seen(Vec3 at, Vector3f side, Vector3f up, int probe) {}

    private record Wish(Probes.Probe probe, Entity entity, double weight) {}

    private final List<Seen> seen = new ArrayList<>();
    private final SubmitNodeStorage storage = new SubmitNodeStorage();
    private TextureTarget pictures;
    private ProjectionMatrixBuffer projection;
    private boolean failed;
    /** Drawn in the last frame: for the tests. */
    int drawn;

    private Crowd() {}

    /** Before the frame of the game, outside of any pass. */
    void draw(Minecraft mc, DeltaTracker delta) {
        seen.clear();
        drawn = 0;
        List<Probes.Probe> probes = Probes.INSTANCE.shown();
        if (failed || probes.isEmpty()) {
            return;
        }
        List<Wish> wishes = new ArrayList<>();
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity.isInvisible() || entity.isSpectator() || entity.isRemoved() || blendermine.client.Replay.hides(entity)) {
                continue;
            }
            AABB box = entity.getBoundingBox();
            for (Probes.Probe probe : probes) {
                double away = Math.sqrt(box.getCenter().distanceToSqr(probe.x, probe.y, probe.z));
                if (away < REACH && !box.inflate(0.05).contains(probe.x, probe.y, probe.z)) {
                    wishes.add(new Wish(probe, entity, probe.weight() * box.getSize() / (away + 0.5)));
                }
            }
        }
        if (wishes.isEmpty()) {
            return;
        }
        wishes.sort(Comparator.comparingDouble(wish -> -wish.weight));
        List<Wish> kept = new ArrayList<>(wishes.subList(0, Math.min(MOST, wishes.size())));
        // the farthest first: the nearer ones hide them
        kept.sort(Comparator.comparingDouble(wish -> -wish.entity.distanceToSqr(wish.probe.x, wish.probe.y, wish.probe.z)));
        Matrix4fStack view = RenderSystem.getModelViewStack();
        RenderSystem.backupProjectionMatrix();
        view.pushMatrix();
        try {
            if (pictures == null) {
                pictures = new TextureTarget("Blenmine creatures in the reflections", COLUMNS * SIZE, MOST / COLUMNS * SIZE, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
                projection = new ProjectionMatrixBuffer("Blenmine reflections");
            }
            RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(pictures.getColorTexture(), new Vector4f(0, 0, 0, 0), pictures.getDepthTexture(), 0.0);
            RenderSystem.setShaderFog(((GameRendererAccessor) mc.gameRenderer).blendermine$fog().getBuffer(FogRenderer.FogMode.NONE));
            mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
            for (Wish wish : kept) {
                picture(mc, delta, wish, seen.size(), view);
            }
            drawn = seen.size();
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The creatures cannot be drawn in the reflections", e);
            failed = true;
            seen.clear();
        } finally {
            view.popMatrix();
            RenderSystem.restoreProjectionMatrix();
        }
    }

    private void picture(Minecraft mc, DeltaTracker delta, Wish wish, int tile, Matrix4fStack view) {
        Entity entity = wish.entity;
        float partial = delta.getGameTimeDeltaPartialTick(!mc.level.tickRateManager().isEntityFrozen(entity));
        Vec3 eyes = new Vec3(wish.probe.x, wish.probe.y, wish.probe.z), at = entity.getPosition(partial);
        AABB box = entity.getBoundingBox().move(at.subtract(entity.position()));
        ClientScene worn = Worn.of(entity);
        Vec3 middle = box.getCenter().add(0, box.getYsize() * 0.06, 0), to = middle.subtract(eyes);
        double radius = Math.sqrt(box.getXsize() * box.getXsize() + box.getYsize() * box.getYsize() + box.getZsize() * box.getZsize()) / 2 * 1.25 + 0.15, away = to.length();
        float half = (float) (away > radius * 1.2 ? radius / Math.sqrt(away * away - radius * radius) : 1.5), near = 0.05F;
        Vector3f ahead = to.toVector3f().normalize(), right = new Vector3f(ahead).cross(Math.abs(ahead.y) > 0.98F ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0)).normalize(),
                up = new Vector3f(right).cross(ahead);
        Quaternionf rotation = new Quaternionf().setFromNormalized(new Matrix3f(right, up, new Vector3f(ahead).negate()));
        Views.Eye eye = Views.eye(eyes, rotation, -near * half, near * half, -near * half, near * half, near, near);
        int column = tile % COLUMNS, row = tile / COLUMNS, rows = MOST / COLUMNS;
        // its own part of the image
        Matrix4f placed = new Matrix4f().translation((2 * column + 1F) / COLUMNS - 1, (2 * row + 1F) / rows - 1, 0).scale(1F / COLUMNS, 1F / rows, 1).mul(eye.projection());
        RenderSystem.setProjectionMatrix(projection.getBuffer(placed), ProjectionType.PERSPECTIVE);
        view.identity().rotate(rotation.conjugate(new Quaternionf()));

        PoseStack pose = new PoseStack();
        if (worn != null) {
            var place = Worn.place(worn.entry(), entity, partial);
            pose.translate(place.x() - eyes.x, place.y() - eyes.y, place.z() - eyes.z);
            Matrix4f mapping = new Matrix4f().rotateY((float) Math.toRadians(-place.yaw())).mul(new Matrix4f(1, 0, 0, 0, 0, 0, -1, 0, 0, 1, 0, 0, 0, 0, 0, 1));
            SceneItems.write(worn, pose, storage, LightCoordsUtil.getLightCoords(mc.level, entity.blockPosition().above()), OverlayTexture.NO_OVERLAY, mapping,
                    Worn.frame(worn, entity, partial), place.scale());
        } else {
            EntityRenderState state = mc.getEntityRenderDispatcher().extractEntity(entity, partial);
            state.shadowPieces.clear();
            state.nameTag = null;
            CameraRenderState camera = new CameraRenderState();
            camera.orientation = rotation;
            mc.getEntityRenderDispatcher().submit(state, camera, at.x - eyes.x, at.y - eyes.y, at.z - eyes.z, pose, storage);
        }
        try (FeatureRenderDispatcher.PreparedFrame frame = mc.gameRenderer.featureRenderDispatcher().prepareFrame(storage);
             RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "A creature in the reflections", pictures.getColorTextureView(),
                     Optional.empty(), pictures.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.enableScissor(column * SIZE, row * SIZE, SIZE, SIZE);
            FeatureRenderDispatcher.renderAllFeatures(pass, frame);
        }
        float wide = (float) (away * half);
        seen.add(new Seen(middle, right.mul(wide), up.mul(wide), wish.probe.number + 1));
    }

    GpuTextureView view(GpuTextureView otherwise) {
        return pictures == null ? otherwise : pictures.getColorTextureView();
    }

    /** For {@code Around} of {@code surface.fsh}. */
    void write(Std140Builder out, Vec3 eyes) {
        boolean none = Views.now() != null;
        for (int k = 0; k < 3; k++) {
            for (int i = 0; i < MOST; i++) {
                if (none || i >= seen.size()) {
                    out.putVec4(0, 0, 0, 0);
                    continue;
                }
                Seen one = seen.get(i);
                if (k == 0) {
                    out.putVec4((float) (one.at.x - eyes.x), (float) (one.at.y - eyes.y), (float) (one.at.z - eyes.z), one.probe);
                } else {
                    Vector3f v = k == 1 ? one.side : one.up;
                    out.putVec4(v.x, v.y, v.z, 0);
                }
            }
        }
    }

    void clear() {
        seen.clear();
        failed = false;
    }
}
