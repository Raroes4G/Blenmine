package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

/** Fog, smoke and clouds of Blender, in the picture of the game (extra "volumes", see {@code volumes.py}). */
public final class Volumes {
    static final Volumes INSTANCE = new Volumes();
    static final String KEY = "#volume";
    private static final int BLOCK = 512, MOST = 24, IMAGE = 512 * 512 * 4;
    private static final BindGroupLayout NUMBERS = BindGroupLayout.builder().withUniform("Volume", UniformType.UNIFORM_BUFFER).withUniform("Lights", UniformType.COMBINED_IMAGE_SAMPLER).build();
    private static final RenderPipeline MARCH = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/volume"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1).withBindGroupLayout(NUMBERS)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/volume")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(Optional.of(new BlendFunction(BlendFactor.ONE, BlendFactor.SRC_ALPHA, BlendFactor.ZERO, BlendFactor.SRC_ALPHA)),
                    GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL)).build();
    private static final RenderPipeline OVER = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/volume_over"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/volume_over")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.ONE, BlendFactor.SRC_ALPHA, BlendFactor.ZERO, BlendFactor.ONE))).build();

    /** One in this frame: from its box (0 to 1) to the world around the eyes. */
    private record Seen(Images images, JsonObject said, Matrix4f pose, float scale, float distance, Vec3 middle) {}

    private static final class Images {
        Message source;
        ImageTexture color, light;

        void close() {
            color.close();
            if (light != null) {
                light.close();
            }
        }
    }

    private final Map<String, Images> images = new HashMap<>();
    private final List<Seen> list = new ArrayList<>();
    private GpuBuffer numbers;
    private TextureTarget small;
    private ImageTexture white;
    private boolean failed;
    /** Volumes in the last picture that had some: for the tests. */
    public static int drawn;

    private Volumes() {}

    void begin() {
        list.clear();
    }

    /** An object of a scene that is a volume, where it is now. */
    void add(String scene, SceneModel model, String mesh, Matrix4f pose, Vec3 eyes) {
        Message extra = model.extra("volumes");
        if (extra == null || failed || list.size() >= MOST) {
            return;
        }
        for (JsonElement e : extra.json.getAsJsonArray("items")) {
            JsonObject item = e.getAsJsonObject();
            if (!item.get("mesh").getAsString().equals(mesh)) {
                continue;
            }
            String key = scene + "|" + mesh;
            Images one = images.get(key);
            if (one == null || one.source != extra) {
                int offset = item.get("offset").getAsInt(), many = item.has("light") ? 2 : 1;
                if (offset < 0 || (long) offset + (long) IMAGE * many > extra.blob().capacity()) {
                    return;
                }
                if (one != null) {
                    one.close();
                }
                one = new Images();
                one.source = extra;
                one.color = new ImageTexture();
                one.color.update(512, 512, extra.blob().slice(offset, IMAGE));
                if (many > 1) {
                    one.light = new ImageTexture();
                    one.light.update(512, 512, extra.blob().slice(offset + IMAGE, IMAGE));
                }
                images.put(key, one);
            }
            Vector3f low = vector(item, "low"), size = vector(item, "high").sub(low);
            Matrix4f box = new Matrix4f(pose).translate(low).scale(size);
            Vector3f middle = box.transformPosition(new Vector3f(0.5F));
            float scale = pose.getScale(new Vector3f()).length() / (float) Math.sqrt(3);
            list.add(new Seen(one, item, box, scale, middle.length(), eyes.add(middle.x, middle.y, middle.z)));
        }
    }

    private static Vector3f vector(JsonObject json, String name) {
        JsonArray a = json.getAsJsonArray(name);
        return new Vector3f(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
    }

    /** The fog of the World of the nearest scene that has one. */
    private static Message world(Vec3 eyes) {
        Studio studio = BlenderMineClient.studio();
        Minecraft mc = Minecraft.getInstance();
        Message best = null;
        double nearest = Double.MAX_VALUE;
        for (ClientScene scene : studio == null ? List.<ClientScene>of() : studio.scenes()) {
            Message extra = scene.model() == null || !scene.entry().shownIn(mc.level.dimension().identifier().toString()) ? null : scene.model().extra("volumes");
            if (extra != null && extra.json.has("world")) {
                double distance = scene.entry().distanceTo(eyes.x, eyes.y, eyes.z);
                float reach = extra.number("radius", 0);
                if ((reach <= 0 || distance < reach) && distance < nearest) {
                    nearest = distance;
                    best = extra;
                }
            }
        }
        return best;
    }

    /** The light of the game, for all of them. */
    private record Daylight(Vector3f sun, Vector3f light, Vector3f around, boolean sky) {
        static Daylight of(Minecraft mc) {
            var probe = mc.gameRenderer.mainCamera().attributeProbe();
            double angle = Math.toRadians(probe.getValue(EnvironmentAttributes.SUN_ANGLE, 1));
            Vector3f sun = new Vector3f((float) -Math.sin(angle), (float) Math.cos(angle), 0);
            float day = Mth.clamp((sun.y + 0.12F) / 0.35F, 0, 1), wet = 1 - 0.6F * mc.level.getRainLevel(1);
            Vector3f light = new Vector3f(1.05F, 0.72F + 0.28F * day, 0.45F + 0.5F * day).mul(0.62F * day * wet);
            Vector3f around = new Vector3f(0.35F, 0.4F, 0.48F).mul(day * wet).add(0.03F, 0.035F, 0.05F);
            if (sun.y < 0) {
                sun.negate();
                light.add(0.05F * (1 - day), 0.06F * (1 - day), 0.09F * (1 - day));
            }
            if (Shaders.active()) { // the picture of a pack is brighter than that of the game
                light.mul(1.15F);
                around.mul(1.3F);
            }
            return new Daylight(sun, light, around, mc.level.dimensionType().hasSkyLight());
        }
    }

    // Small methods, on purpose: the compiler of Java 25.0.1 (C2) crashed on all of this in one.

    private static int put(ByteBuffer data, int at, float x, float y, float z, float w) {
        data.putFloat(at, x);
        data.putFloat(at + 4, y);
        data.putFloat(at + 8, z);
        data.putFloat(at + 12, w);
        return at + 16;
    }

    /** What the shader is told of one: see volume.fsh. */
    private static void write(ByteBuffer data, int at, JsonObject said, Matrix4f toWorld, Matrix4f toBox, boolean everywhere, float dense, Daylight day, int lights) {
        toWorld.get(at, data);
        toBox.get(at + 64, data);
        float open = day.sky ? LightCoordsUtil.sky(lights) / 15F : 0, near = LightCoordsUtil.block(lights) / 15F, dim = day.sky ? 0 : 1;
        Vector3f color = vector(said, "color"), glow = vector(said, "glow");
        int next = put(data, at + 128, day.sun.x, day.sun.y, day.sun.z, dense);
        next = put(data, next, day.light.x * open, day.light.y * open, day.light.z * open, said.get("turned").getAsFloat());
        next = put(data, next, day.around.x * open + dim * 0.3F + near * 0.5F, day.around.y * open + dim * 0.27F + near * 0.4F,
                day.around.z * open + dim * 0.25F + near * 0.27F, everywhere ? 1 : 0);
        next = put(data, next, color.x, color.y, color.z, 0);
        put(data, next, glow.x, glow.y, glow.z, said.has("light") ? said.get("light").getAsFloat() : 0);
    }

    private void write(Minecraft mc, Message world, Matrix4f toWorld, Vec3 eyes, int count) {
        Daylight day = Daylight.of(mc);
        ByteBuffer data = MemoryUtil.memCalloc(BLOCK * count);
        try {
            for (int i = 0; i < list.size(); i++) {
                Seen seen = list.get(i);
                float dense = seen.said.get("density").getAsFloat() / Math.max(1e-4F, seen.scale / seen.said.get("scale").getAsFloat());
                write(data, i * BLOCK, seen.said, toWorld, new Matrix4f(seen.pose).invert(), false, dense, day, LightCoordsUtil.getLightCoords(mc.level, BlockPos.containing(seen.middle)));
            }
            if (world != null) {
                JsonObject said = world.json.getAsJsonObject("world");
                write(data, list.size() * BLOCK, said, toWorld, new Matrix4f(), true, said.get("density").getAsFloat(), day,
                        LightCoordsUtil.getLightCoords(mc.level, BlockPos.containing(eyes)));
            }
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(numbers.slice(0, (long) BLOCK * count), data);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void target(RenderTarget main) {
        int w = Math.max(1, main.width / 2), h = Math.max(1, main.height / 2);
        if (small == null || small.width != w || small.height != h) {
            if (small != null) {
                small.destroyBuffers();
            }
            small = new TextureTarget("Blenmine volumes", w, h, GpuFormat.RGBA16_FLOAT, null);
        }
    }

    private void one(RenderPass pass, int i) {
        Images one = i < list.size() ? list.get(i).images : null;
        var linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        pass.setUniform("Volume", numbers.slice((long) i * BLOCK, 208));
        pass.setUniform("Sampler0", (one == null ? white : one.color).view(), linear);
        pass.setUniform("Lights", (one == null || one.light == null ? white : one.light).view(), linear);
        pass.draw(3, 1, 0, 0);
    }

    private void march(RenderTarget main, int count) {
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender volumes", small.getColorTextureView(), Optional.of(new Vector4f(0, 0, 0, 1)))) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(MARCH));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Sampler1", main.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            for (int i = 0; i < count; i++) {
                one(pass, i);
            }
        }
    }

    private void over(RenderTarget main) {
        var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender volumes over the picture", main.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(OVER));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Sampler0", small.getColorTextureView(), nearest);
            pass.setUniform("Sampler1", main.getDepthTextureView(), nearest);
            pass.draw(3, 1, 0, 0);
        }
    }

    /** Over the picture of the world. Outside of any pass. */
    void draw(RenderTarget main, Matrix4f toWorld, Vec3 eyes) {
        Message world = failed ? null : world(eyes);
        if (failed || list.isEmpty() && world == null || GameView.INSTANCE.active() || Views.now() != null) {
            return;
        }
        try {
            list.sort(Comparator.comparingDouble(seen -> -seen.distance));
            int count = list.size() + (world == null ? 0 : 1);
            if (numbers == null) {
                numbers = RenderSystem.getDevice().createBuffer(() -> "Blender volumes", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, (long) BLOCK * (MOST + 1));
            }
            if (white == null) {
                white = ImageTexture.white();
            }
            write(Minecraft.getInstance(), world, toWorld, eyes, count);
            target(main);
            march(main, count);
            over(main);
            drawn = count;
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The volumes of the Blender scenes cannot be drawn", e);
            failed = true;
        }
    }

    public static void clear() {
        INSTANCE.images.values().forEach(Images::close);
        INSTANCE.images.clear();
        INSTANCE.list.clear();
        INSTANCE.failed = false;
        drawn = 0;
    }
}
