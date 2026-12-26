package blendermine.client.render;

import blendermine.BlenderMine;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.attribute.EnvironmentAttributes;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * The shadows of the Blender objects on the blocks, without a shader pack: the objects are drawn as the sun sees them, then
 * every pixel of the world that the sun does not see is darkened. It is in the game, so also in what F9 (MC Renderer) and F12
 * show. A shader pack has its own (see {@link SceneRenderer}), and when Blender draws the whole world, EEVEE has them.
 */
public final class ObjectShadows {
    public static final ObjectShadows INSTANCE = new ObjectShadows();

    private static final int SIZE = 2048;
    /** Farther than this from the eyes, in blocks, no shadow is drawn. */
    private static final float REACH = 96;
    /** Under the objects, how far the shadow may fall, in blocks. */
    private static final float FALL = 48;

    private static final RenderPipeline CAST = cast("cast", false).withDepthStencilState(DepthStencilState.DEFAULT).withColorTargetState(ColorTargetState.DEFAULT).build();
    /** What glass, or anything one sees through, leaves of the light: one after the other. */
    private static final RenderPipeline STAIN = cast("stain", true)
            .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.DST_COLOR, BlendFactor.ZERO, BlendFactor.ZERO, BlendFactor.ONE))).build();
    private static final BindGroupLayout GLASS = BindGroupLayout.builder().withUniform("GlassColor", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("GlassDepth", UniformType.COMBINED_IMAGE_SAMPLER).build();

    private static RenderPipeline.Builder cast(String name, boolean glass) {
        RenderPipeline.Builder builder = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/shadow_" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0).withVertexShader(BlenderMine.id("core/shadow_cast")).withFragmentShader(BlenderMine.id("core/shadow_cast"))
                .withVertexBinding(0, SceneRenderer.FORMAT).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false);
        return glass ? builder.withShaderDefine("GLASS") : builder;
    }

    /** result = what is there * darkness */
    private static final RenderPipeline APPLY = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/shadow_apply"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1).withBindGroupLayout(GLASS)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/shadow_apply")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.DST_COLOR, BlendFactor.ZERO, BlendFactor.ZERO, BlendFactor.ONE))).build();

    /** An object that casts a shadow: around the eyes. */
    private record Caster(GpuBuffer buffer, int first, int count, Matrix4f pose, Vector3f middle, float radius, GpuTextureView image, GpuSampler sampler, Vector4f color,
                          float glass, boolean cut, boolean through) {}

    private final List<Caster> casters = new ArrayList<>();
    private final List<GpuBufferSlice> placed = new ArrayList<>();
    private TextureTarget map, panes;
    /** How wide the edges of the shadows get, in blocks, for each block that they fall: the widest of the scenes. */
    private float soft;
    private GpuBufferSlice apply;
    private boolean ready, failed;
    /** Pixels of the last frame that a shadow darkened at all: none if 0. For the tests. */
    public int frames;

    private ObjectShadows() {}

    void clear() {
        casters.clear();
        soft = 0;
        ready = false;
    }

    /** @param degrees how wide the sun is in the sky of this scene, as the Angle of a Sun lamp of Blender */
    void soften(float degrees) {
        soft = Math.max(soft, 2 * (float) Math.tan(Math.toRadians(Math.clamp(degrees, 0, 45)) / 2));
    }

    /**
     * @param color   of the material, and its opacity
     * @param glass   how much of the light goes through it, with its colour
     * @param cut     its image cuts holes in it
     * @param through one sees through it
     */
    void add(GpuBuffer buffer, int first, int count, Matrix4f pose, Vector3f middle, float radius, GpuTextureView image, GpuSampler sampler, float[] color, float glass,
             boolean cut, boolean through) {
        if (casters.size() < 4096) {
            casters.add(new Caster(buffer, first, count, new Matrix4f(pose), new Vector3f(middle), radius, image, sampler, new Vector4f(color[0], color[1], color[2], color[3]),
                    glass, cut, through));
        }
    }

    /** After the objects are listed, outside of any pass: where the sun is, and what it sees. */
    void prepare(CameraRenderState camera) {
        ready = false;
        placed.clear();
        Minecraft mc = Minecraft.getInstance();
        if (failed || casters.isEmpty() || mc.level == null || Shaders.active() || GameView.INSTANCE.active()
                || !mc.level.dimensionType().hasSkyLight()) {
            return;
        }
        double angle = Math.toRadians(mc.gameRenderer.mainCamera().attributeProbe().getValue(EnvironmentAttributes.SUN_ANGLE, 1));
        double height = Math.cos(angle);
        boolean day = height > -0.04;
        Vector3f sun = new Vector3f((float) -Math.sin(angle), (float) height, 0);
        if (!day) {
            sun.negate(); // the moon
        }
        if (sun.y < 0.08F) {
            return; // too low: the shadows would be endless
        }
        double rain = 1 - 0.8 * mc.level.getRainLevel(1);
        float strength = (float) ((day ? 0.42 * Math.clamp((height + 0.04) / 0.25, 0, 1) : 0.14 * Math.clamp((-height - 0.04) / 0.26, 0, 1)) * rain);
        if (strength < 0.01F) {
            return;
        }
        // the sun looks along -sun; what is around the eyes fits in its square
        Matrix4f look = new Matrix4f().lookAlong(new Vector3f(sun).negate(), Math.abs(sun.y) > 0.99F ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0));
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        Vector3f p = new Vector3f();
        int kept = 0;
        for (Caster caster : casters) {
            if (caster.middle.length() - caster.radius > REACH) {
                continue;
            }
            kept++;
            look.transformPosition(caster.middle, p);
            float r = caster.radius;
            minX = Math.min(minX, p.x - r);
            maxX = Math.max(maxX, p.x + r);
            minY = Math.min(minY, p.y - r);
            maxY = Math.max(maxY, p.y + r);
            minZ = Math.min(minZ, p.z - r);
            maxZ = Math.max(maxZ, p.z + r);
        }
        if (kept == 0) {
            return;
        }
        // the shadow falls away from the sun: along -z of the look, so all of it is under what casts it, but for its soft edge
        float fall = FALL / Math.max(0.2F, sun.y);
        float side = Math.min(3, soft * 24) + 0.5F + 0.04F * Math.max(maxX - minX, maxY - minY);
        minX -= side;
        maxX += side;
        minY -= side;
        maxY += side;
        float near = -maxZ - 1, far = -minZ + fall;
        float extent = Math.max(maxX - minX, maxY - minY);
        if (extent > 2 * REACH + 2 * side + 64) {
            float cx = 0, cy = 0; // around the eyes only
            Vector3f eyes = look.transformPosition(new Vector3f(), new Vector3f());
            cx = eyes.x;
            cy = eyes.y;
            float half = REACH + side;
            minX = Math.max(minX, cx - half);
            maxX = Math.min(maxX, cx + half);
            minY = Math.max(minY, cy - half);
            maxY = Math.min(maxY, cy + half);
        }
        // nearer the sun is higher, as for the eyes; the depth is from 0 to 1
        Matrix4f toMap = new Matrix4f().setOrtho(minX, maxX, minY, maxY, far, near, true).mul(look);
        try {
            if (map == null) {
                map = new TextureTarget("Blenmine object shadows", SIZE, SIZE, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
            }
            if (panes == null) {
                panes = new TextureTarget("Blenmine glass shadows", SIZE, SIZE, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
            }
            for (Caster caster : casters) {
                placed.add(RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(toMap).mul(caster.pose), caster.color,
                        new Vector3f(caster.glass, caster.cut ? 1 : 0, 0), new Matrix4f()));
            }
            Matrix4f toWorld = new Matrix4f(camera.projectionMatrix).mul(camera.viewRotationMatrix).invert();
            if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
                toWorld.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2)); // the depth is read between 0 and 1
            }
            float depth = Math.max(1, far - near);
            apply = RenderSystem.getDynamicUniforms().writeTransform(toWorld, new Vector4f(strength, 0.06F / depth, soft, REACH), sun, toMap);
            ready = true;
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The shadows of the Blender objects cannot be drawn", e);
            failed = true;
        }
    }

    private void cast(RenderPass pass, RenderPipeline pipeline, boolean through) {
        pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
        RenderSystem.bindDefaultUniforms(pass);
        for (int i = 0; i < casters.size() && i < placed.size(); i++) {
            Caster caster = casters.get(i);
            if (caster.through == through) {
                pass.setUniform("DynamicTransforms", placed.get(i));
                pass.setUniform("Sampler0", caster.image, caster.sampler);
                pass.setVertexBuffer(0, caster.buffer.slice());
                pass.draw(caster.count, 1, caster.first, 0);
            }
        }
    }

    /** Something to darken. */
    public boolean any() {
        return ready;
    }

    /** Between two passes, once the solid world is drawn. */
    public void draw() {
        if (!ready) {
            return;
        }
        ready = false;
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try {
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender objects seen from the sun", map.getColorTextureView(),
                    Optional.empty(), map.getDepthTextureView(), OptionalDouble.of(0))) {
                cast(pass, CAST, false);
            }
            // the glass nearest to the sun, then what all of it leaves of the light
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender glass seen from the sun", panes.getColorTextureView(),
                    Optional.empty(), panes.getDepthTextureView(), OptionalDouble.of(0))) {
                cast(pass, CAST, true);
            }
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "The light behind Blender glass", panes.getColorTextureView(),
                    Optional.of(new Vector4f(1, 1, 1, 1)))) {
                cast(pass, STAIN, true);
            }
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Shadows of the Blender objects", main.getColorTextureView(),
                    Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(APPLY));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", apply);
                pass.setUniform("Sampler0", main.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("Sampler1", map.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("GlassDepth", panes.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("GlassColor", panes.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                pass.draw(3, 1, 0, 0);
            }
            frames++;
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The shadows of the Blender objects cannot be drawn", e);
            failed = true;
        }
    }
}
