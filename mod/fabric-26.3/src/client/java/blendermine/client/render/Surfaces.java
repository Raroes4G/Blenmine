package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * The materials of Blender in the game, live and without F9 ({@code surface.fsh}): roughness, metal, what they mirror
 * ({@link Probes}), ambient occlusion, relief, opacity, glass, coat, sheen, glow. The game, or its shader pack, draws the
 * objects first with their plain colour, light and shadows; this comes over them, in the picture. What one sees through is
 * drawn here whole.
 */
public final class Surfaces {
    public static final Surfaces INSTANCE = new Surfaces();

    private static final int LAMPS = 4, AROUND = 64 + 16 * (4 + 2 * LAMPS + 3 * Crowd.MOST), SURFACE = 16 * 13, STRIDE = 256;

    private static final BindGroupLayout OWN = BindGroupLayout.builder().withUniform("LightField", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("ReliefMap", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("GlowMap", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("ProbeMap", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("SceneColor", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("Corners", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("Mask", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("Under", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("Crowd", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("SceneDepth", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("Around", UniformType.UNIFORM_BUFFER)
            .withUniform("Surface", UniformType.UNIFORM_BUFFER).build();
    /** On an object that is drawn already, and one that is not; the shaders of a mix, seen through, one after the other. */
    private static final RenderPipeline OVER = pipeline("over", true), WHOLE = pipeline("whole", false), CORNERS = pipeline("corners", true), FIRST = pipeline("first", false),
            NEXT = pipeline("next", false);
    /** Pictures taken in a frame of what is behind glass: more than that, and glass does not show the glass behind it. */
    private static final int COPIES = 12;

    private static RenderPipeline pipeline(String name, boolean over) {
        RenderPipeline.Builder builder = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/surface_" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.FOG).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withBindGroupLayout(BindGroupLayouts.LIGHTING).withBindGroupLayout(BindGroupLayouts.SAMPLER2).withBindGroupLayout(BindGroupLayouts.SAMPLER1)
                .withBindGroupLayout(OWN).withVertexShader(BlenderMine.id("core/scene")).withFragmentShader(BlenderMine.id("core/surface"))
                .withVertexBinding(0, SceneRenderer.FORMAT).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
                .withDepthStencilState(over || name.equals("next") ? new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false, 1, 2) : DepthStencilState.DEFAULT)
                .withColorTargetState(name.equals("whole") ? new ColorTargetState(BlendFunction.TRANSLUCENT) : ColorTargetState.DEFAULT);
        return (over ? builder.withShaderDefine(name.equals("corners") ? "CORNERS" : "OVER") : name.equals("whole") ? builder : builder.withShaderDefine("MIXED")).build();
    }

    /** What one part of an object is drawn with. */
    record Part(GpuBuffer buffer, int first, int count, GpuBufferSlice transform, GpuTextureView color, GpuSampler sampler, GpuTextureView surface, GpuTextureView relief,
                GpuTextureView glow, GpuTextureView light, GpuTextureView probe, int index, float distance, GpuTextureView mask, int layer, boolean mixed, Vector3f middle, float radius) {}

    private final List<Part> over = new ArrayList<>(), whole = new ArrayList<>();
    private ByteBuffer numbers;
    private int count;
    private GpuBuffer uniforms, around;
    private TextureTarget behind, corners, under;
    /** The depth of what is drawn, when it is not the one of the world: see {@link SceneRenderer#drawHand}. */
    private RenderTarget aside;
    private ImageTexture white;
    private float shade = 1;
    private boolean failed, plain;
    /** Parts drawn in the last frame, and frames that had some: for the tests. */
    public int parts, frames, copies;

    private Surfaces() {}

    /** Whether the materials of a scene are drawn here. */
    boolean draws(SceneModel model) {
        Message how = model.extra("finish");
        if (failed || plain || how != null && how.flag("simple")) {
            return false;
        }
        shade = how == null ? 1 : how.number("shade", 1);
        return true;
    }

    void begin() {
        again();
        Probes.INSTANCE.begin();
    }

    /** Another list in the same frame: what is in the hand. */
    void again() {
        over.clear();
        whole.clear();
        count = 0;
    }

    /**
     * @param sun   how much of the sun the object gets
     * @param thick how thick it is, in blocks: how far light goes in it
     * @param layer one of the shaders of a mix, the {@code index}th; or null
     */
    void add(boolean drawn, SceneModel.Material material, GpuBuffer buffer, int first, int corners, GpuBufferSlice transform, GpuTextureView color, GpuSampler sampler,
             GpuTextureView surface, GpuTextureView relief, GpuTextureView glow, GpuTextureView light, Probes.Probe probe, double ex, double ey, double ez, float sun,
             float thick, float distance, Matrix4f pose, Vector3fc middle, float radius, SceneModel.Layer layer, int index, GpuTextureView mask) {
        if (white == null) {
            white = ImageTexture.white();
        }
        SceneModel.Finish f = material.finish();
        if (numbers == null || numbers.capacity() < (count + 1) * STRIDE) {
            ByteBuffer larger = MemoryUtil.memCalloc(Math.max(64, count * 2) * STRIDE).order(ByteOrder.nativeOrder());
            if (numbers != null) {
                numbers.position(0).limit(count * STRIDE);
                larger.put(numbers).clear();
                MemoryUtil.memFree(numbers);
            }
            numbers = larger;
        }
        numbers.clear().position(count * STRIDE);
        put(f.shine()[0], f.shine()[1], f.shine()[2], relief == null ? 0 : f.relief());
        put(f.specularTint()[0], f.specularTint()[1], f.specularTint()[2], f.specular());
        put(f.occlusion(), f.ior(), f.transmission(), f.soft());
        put(f.coatTint()[0], f.coatTint()[1], f.coatTint()[2], f.coat());
        put(f.sheenTint()[0], f.sheenTint()[1], f.sheenTint()[2], f.sheen());
        put(f.coatRoughness(), relief == null ? 0 : 1, glow == null ? 0 : 1, f.cut() ? 2 : material.blend() ? 1 : 0);
        put(probe == null ? 0 : (float) (probe.seenX - ex), probe == null ? 0 : (float) (probe.seenY - ey), probe == null ? 0 : (float) (probe.seenZ - ez), probe == null ? 0 : probe.fine() ? 2 : 1);
        put(sun, thick, material.roughness(), material.metallic());
        // around this axis of the object, whose meshes are in the axes of Blender
        Vector3f axis = f.grainAlong() == 0 ? new Vector3f() : new Vector3f(pose.get(f.grainAlong() - 1, 0), pose.get(f.grainAlong() - 1, 1), pose.get(f.grainAlong() - 1, 2));
        if (axis.lengthSquared() > 0) {
            axis.normalize();
        }
        put(axis.x, axis.y, axis.z, f.grain());
        put(middle.x(), middle.y(), middle.z(), f.grainTurn() * 2 * (float) Math.PI);
        put(f.film(), f.filmIor(), 0, 0);
        put(layer == null ? 1 : layer.weight(), layer == null ? 0 : index == 0 ? 1 : 2, mask == null ? 0 : 1, probe == null ? 0 : probe.number + 1);
        put(layer == null ? 1 : layer.plain()[0], layer == null ? 1 : layer.plain()[1], layer == null ? 1 : layer.plain()[2], 0);
        (drawn ? over : whole).add(new Part(buffer, first, corners, transform, color, sampler, surface, relief == null ? white.view() : relief,
                glow == null ? white.view() : glow, light, probe == null ? white.view() : probe.view(), count++, distance, mask == null ? white.view() : mask, index, layer != null, new Vector3f(middle), radius));
    }

    private void put(float a, float b, float c, float d) {
        numbers.putFloat(a).putFloat(b).putFloat(c).putFloat(d);
    }

    /** Once all is listed, outside of any pass. */
    void end(CameraRenderState camera) {
        Probes.INSTANCE.choose();
        end(camera, camera.projectionMatrix);
    }

    void end(CameraRenderState camera, Matrix4f projection) {
        parts = count;
        if (count == 0) {
            return;
        }
        whole.sort(Comparator.comparingDouble(part -> -part.distance));
        try {
            if (uniforms == null || uniforms.size() < (long) count * STRIDE) {
                if (uniforms != null) {
                    uniforms.close();
                }
                uniforms = RenderSystem.getDevice().createBuffer(() -> "Blender materials", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, (long) numbers.capacity());
            }
            if (around == null) {
                around = RenderSystem.getDevice().createBuffer(() -> "Around the Blender materials", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, AROUND);
            }
            numbers.clear().limit(count * STRIDE);
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(uniforms.slice(0, (long) count * STRIDE), numbers);
            write(camera, projection);
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void write(CameraRenderState camera, Matrix4f projection) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        Matrix4f toWorld = new Matrix4f(projection).mul(camera.viewRotationMatrix).invert();
        if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
            toWorld.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2)); // the depth is read between 0 and 1
        }
        EnvironmentAttributeProbe probe = mc.gameRenderer.mainCamera().attributeProbe();
        Vector3fc up = probe.getValue(EnvironmentAttributes.SKY_COLOR, 1), low = probe.getValue(EnvironmentAttributes.FOG_COLOR, 1);
        Vector4fc dusk = probe.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, 1);
        double angle = Math.toRadians(probe.getValue(EnvironmentAttributes.SUN_ANGLE, 1)), height = Math.cos(angle);
        boolean day = height > -0.05;
        float clear = level.dimensionType().hasSkyLight() ? 1 - level.getRainLevel(1) : 0;
        float strength = clear * (day ? (float) Math.clamp((height + 0.05) * 6, 0, 1) * 3 : 0.35F), evening = day ? (float) Math.clamp(1 - height * 3, 0, 1) : 0;
        float glow = dusk.w() * 0.5F;
        boolean pack = Shaders.active();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Std140Builder out = Std140Builder.onStack(stack, AROUND);
            out.putMat4f(toWorld);
            out.putVec4((float) (day ? -Math.sin(angle) : Math.sin(angle)), (float) Math.abs(height), 0, strength);
            out.putVec4(day ? 1 : 0.5F, day ? 0.9F - 0.5F * evening : 0.6F, day ? 0.75F - 0.55F * evening : 1, pack ? 1 : 0);
            out.putVec4(up.x(), up.y(), up.z(), pack ? shade * 0.6F : shade); // a pack darkens the corners a little by itself
            out.putVec4(low.x() + (dusk.x() - low.x()) * glow, low.y() + (dusk.y() - low.y()) * glow, low.z() + (dusk.z() - low.z()) * glow, Views.now() != null ? 1 : 0);
            List<float[]> lamps = ColorLights.INSTANCE.nearest(LAMPS, camera.pos);
            for (int k = 0; k < 2; k++) {
                for (int i = 0; i < LAMPS; i++) {
                    float[] lamp = i < lamps.size() ? lamps.get(i) : new float[8];
                    out.putVec4(lamp[k * 4], lamp[k * 4 + 1], lamp[k * 4 + 2], lamp[k * 4 + 3]);
                }
            }
            Crowd.INSTANCE.write(out, camera.pos);
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(around.slice(), out.get());
        }
    }

    private void fail(RuntimeException e) {
        BlenderMine.LOG.error("The materials of Blender cannot be drawn: they are simple ones again", e);
        failed = true;
        over.clear();
        whole.clear();
    }

    public boolean any() {
        return !over.isEmpty() || !whole.isEmpty();
    }

    /** Over what is drawn. Outside of any pass. */
    public void draw() {
        if (!over.isEmpty()) {
            frames++;
            draw(OVER, over);
        }
    }

    /** What one sees through, once all that is behind is there: the farthest first, and each sees those that are behind it. */
    public void drawWhole() {
        if (whole.isEmpty()) {
            return;
        }
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget(), depth = aside == null ? main : aside;
        try {
            behind = sized(behind, main, "Blenmine behind materials", true);
            behind.copyColorFrom(main);
            behind.copyDepthFrom(depth);
            copies = 1;
            List<Part> since = new ArrayList<>();
            for (int i = 0; i < whole.size(); ) {
                int end = i + 1, layers = whole.get(i).layer;
                while (end < whole.size() && whole.get(end).middle.equals(whole.get(i).middle)) { // the same object
                    layers = Math.max(layers, whole.get(end++).layer);
                }
                List<Part> one = whole.subList(i, end);
                if (copies < COPIES && since.stream().anyMatch(part -> covers(part, one.getFirst()))) {
                    behind.copyColorFrom(main);
                    copies++;
                    since.clear();
                }
                since.add(one.getFirst());
                for (int layer = 0; layer <= layers; layer++) {
                    int now = layer;
                    if (layer > 0) {
                        under = sized(under, main, "Blenmine mixed materials", false);
                        under.copyColorFrom(main);
                    }
                    try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender glass", main.getColorTextureView(), Optional.empty(),
                            depth.getDepthTextureView(), OptionalDouble.empty())) {
                        draw(pass, WHOLE, one.stream().filter(part -> part.layer == now && !part.mixed()).toList(), white.view());
                        draw(pass, layer == 0 ? FIRST : NEXT, one.stream().filter(part -> part.layer == now && part.mixed()).toList(), white.view());
                    }
                }
                i = end;
            }
        } catch (RuntimeException e) {
            fail(e);
        }
        whole.clear();
    }

    /** Whether one may be seen in front of the other: as two balls. */
    private static boolean covers(Part a, Part b) {
        float da = a.middle.length(), db = b.middle.length();
        if (da <= a.radius * 1.05F || db <= b.radius * 1.05F) {
            return true;
        }
        return a.middle.angle(b.middle) < Math.asin(a.radius / da) + Math.asin(b.radius / db);
    }

    private static TextureTarget sized(TextureTarget old, RenderTarget main, String name, boolean depth) {
        GpuFormat format = main.getColorTexture().getFormat();
        if (old != null && old.width == main.width && old.height == main.height && old.getColorTexture().getFormat() == format) {
            return old;
        }
        if (old != null) {
            old.destroyBuffers();
        }
        return new TextureTarget(name, main.width, main.height, format, depth ? GpuFormat.D32_FLOAT : null);
    }

    /** What follows is drawn with this depth, until it is null again. */
    void aside(RenderTarget depth) {
        aside = depth;
    }

    private void draw(RenderPipeline pipeline, List<Part> list) {
        if (list.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.gameRenderer.mainRenderTarget(), depth = aside == null ? main : aside;
        try {
            behind = sized(behind, main, "Blenmine behind materials", true);
            behind.copyColorFrom(main);
            behind.copyDepthFrom(depth);
            if (pipeline == OVER && shade > 0 && Views.now() == null) {
                if (corners == null || corners.width != main.width || corners.height != main.height) {
                    if (corners != null) {
                        corners.destroyBuffers();
                    }
                    corners = new TextureTarget("Blenmine corners", main.width, main.height, GpuFormat.RGBA8_UNORM, null);
                }
                try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Corners of the Blender objects", corners.getColorTextureView(),
                        Optional.of(new Vector4f(1, 0, 0, 0)), depth.getDepthTextureView(), OptionalDouble.empty())) {
                    draw(pass, CORNERS, list.stream().filter(part -> part.layer == 0).toList(), white.view());
                }
            }
            GpuTextureView dark = corners == null || pipeline != OVER ? white.view() : corners.getColorTextureView();
            int layers = list.stream().mapToInt(Part::layer).max().orElse(0);
            for (int layer = 0; layer <= layers; layer++) {
                int now = layer;
                if (layer > 0) { // the next shader of a mix is added to the ones before
                    under = sized(under, main, "Blenmine mixed materials", false);
                    under.copyColorFrom(main);
                }
                try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender materials", main.getColorTextureView(), Optional.empty(),
                        depth.getDepthTextureView(), OptionalDouble.empty())) {
                    draw(pass, pipeline, layers == 0 ? list : list.stream().filter(part -> part.layer == now).toList(), dark);
                }
            }
        } catch (RuntimeException e) {
            fail(e);
        }
        list.clear();
    }

    private void draw(RenderPass pass, RenderPipeline pipeline, List<Part> list, GpuTextureView dark) {
        if (list.isEmpty()) {
            return;
        }
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR), nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("Around", around);
        pass.setUniform("Sampler2", Minecraft.getInstance().gameRenderer.lightmap(), linear);
        pass.setUniform("SceneColor", behind.getColorTextureView(), linear);
        pass.setUniform("SceneDepth", behind.getDepthTextureView(), nearest);
        pass.setUniform("Corners", dark, nearest);
        pass.setUniform("Under", under == null ? white.view() : under.getColorTextureView(), nearest);
        pass.setUniform("Crowd", Crowd.INSTANCE.view(white.view()), linear);
        for (Part part : list) {
            pass.setUniform("DynamicTransforms", part.transform);
            pass.setUniform("Surface", uniforms.slice((long) part.index * STRIDE, SURFACE));
            pass.setUniform("Sampler0", part.color, part.sampler);
            pass.setUniform("Sampler1", part.surface, part.sampler);
            pass.setUniform("ReliefMap", part.relief, part.sampler);
            pass.setUniform("GlowMap", part.glow, part.sampler);
            pass.setUniform("LightField", part.light, nearest);
            pass.setUniform("Mask", part.mask, part.sampler);
            pass.setUniform("ProbeMap", part.probe, linear);
            pass.setVertexBuffer(0, part.buffer.slice());
            pass.draw(part.count, 1, part.first, 0);
        }
    }

    /** Whether nothing solid stands between a place and the sun (or the moon). */
    static boolean sunlit(ClientLevel level, double x, double y, double z, float radius) {
        if (!level.dimensionType().hasSkyLight()) {
            return false;
        }
        double angle = Math.toRadians(Minecraft.getInstance().gameRenderer.mainCamera().attributeProbe().getValue(EnvironmentAttributes.SUN_ANGLE, 1)), height = Math.cos(angle);
        double dx = -Math.sin(angle), dy = height;
        if (height <= -0.05) {
            dx = -dx;
            dy = -dy;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (double t = Math.min(radius, 4) + 0.3; t < 48; t += 0.8) {
            if (level.getBlockState(pos.set(x + dx * t, y + dy * t, z)).isSolidRender()) {
                return false;
            }
        }
        return true;
    }

    void clear() {
        over.clear();
        whole.clear();
        Probes.INSTANCE.clear();
        Crowd.INSTANCE.clear();
        failed = false;
    }

    /** Without them, or without new reflections: for the tests, to know what they cost. */
    public void measure(boolean without, boolean still) {
        plain = without;
        Probes.off = still;
    }

    /** Creatures drawn for the reflections in this frame: for the tests. */
    public int crowd() {
        return Crowd.INSTANCE.drawn;
    }

    /** Frames where the materials of something in the hand were drawn: for the tests. */
    public int hand;

    /** Pictures of what is around the objects, and how many of those are ready: for the tests. */
    public int[] reflections() {
        return new int[] {Probes.INSTANCE.made, Probes.INSTANCE.ready()};
    }
}
