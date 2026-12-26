package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * What a Blender scene does to the look of the world around it (see {@code ambiance.py}): its World as the sky, and its
 * compositor on the picture of the game. The nearest scene that has one, within its reach, gives it.
 */
public final class Ambiance {
    public static final Ambiance INSTANCE = new Ambiance();

    private static final BindGroupLayout LUT = BindGroupLayout.builder().withUniform("Lut", UniformType.COMBINED_IMAGE_SAMPLER).build();
    private static final RenderPipeline SKY = screen("sky", BindGroupLayouts.SAMPLER0, new ColorTargetState(BlendFunction.TRANSLUCENT));
    /** With a shader pack: see {@code veil.fsh}. */
    private static final RenderPipeline VEIL = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/veil"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/veil")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).build();
    private static final RenderPipeline BRIGHT = screen("post_bright", BindGroupLayouts.SAMPLER0);
    private static final RenderPipeline BLUR = screen("post_blur", BindGroupLayouts.SAMPLER0);
    private static final RenderPipeline FINAL = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/post_final"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1).withBindGroupLayout(LUT)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/post_final")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT).build();

    private static final BindGroupLayout NUMBERS = BindGroupLayout.builder().withUniform("Numbers", UniformType.UNIFORM_BUFFER).build();
    /** One node of a compositor: see {@code post_op.fsh}. */
    private static final RenderPipeline OP = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/post_op"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1).withBindGroupLayout(NUMBERS)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/post_op")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT).build();
    private static final java.util.List<String> OPS = java.util.List.of("", "filter", "edges", "kuwahara", "bilateral", "directional", "bokeh", "beams", "place", "defocus", "streaks",
            "ghosts", "depth", "grain", "despeckle", "crop");
    private static final int NUMBERS_SIZE = 12 * 16, MOST = 24;
    private com.mojang.renderpearl.api.buffers.GpuBuffer numbers;
    /** Nodes done in the last frame: for the tests. */
    public int ops;
    /** The only node to do, or -1: for the tests. */
    public int only = -1;

    /** The nodes of a compositor that look around each pixel, one after the other. */
    private void nodes(com.google.gson.JsonArray list, RenderTarget main) {
        ops = 0;
        int count = Math.min(list.size(), MOST);
        if (numbers == null) {
            numbers = RenderSystem.getDevice().createBuffer(() -> "Blender compositor", com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_UNIFORM
                    | com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_DST, 256L * MOST);
        }
        java.nio.ByteBuffer data = org.lwjgl.system.MemoryUtil.memCalloc(256 * MOST);
        try {
            for (int i = 0; i < count; i++) {
                com.google.gson.JsonObject one = list.get(i).getAsJsonObject();
                com.google.gson.JsonArray v = one.getAsJsonArray("v"), table = one.getAsJsonArray("table");
                for (int k = 0; k < Math.min(v.size(), table == null ? 48 : 4); k++) {
                    data.putFloat(i * 256 + k * 4, v.get(k).getAsFloat());
                }
                for (int k = 0; table != null && k < Math.min(32, table.size()); k++) {
                    data.putFloat(i * 256 + (4 + k) * 4, table.get(k).getAsFloat());
                }
            }
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(numbers.slice(), data);
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(data);
        }
        float time = System.nanoTime() / 1_000_000 % 3_600_000 / 1000F;
        for (int i = 0; i < count; i++) {
            int kind = OPS.indexOf(list.get(i).getAsJsonObject().get("op").getAsString());
            if (kind < 1 || only >= 0 && only != i) {
                continue;
            }
            copy.copyColorFrom(main);
            GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(toWorld, new Vector4f(kind, (float) main.width / main.height, time, 0), new Vector3f(), new Matrix4f());
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender compositor, a node", main.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(OP));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", uniforms);
                pass.setUniform("Numbers", numbers.slice(i * 256L, NUMBERS_SIZE));
                pass.setUniform("Sampler0", copy.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                pass.setUniform("Sampler1", main.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                pass.draw(3, 1, 0, 0);
            }
            ops++;
        }
    }

    private static RenderPipeline screen(String name, BindGroupLayout samplers) {
        return screen(name, samplers, ColorTargetState.DEFAULT);
    }

    private static RenderPipeline screen(String name, BindGroupLayout samplers, ColorTargetState target) {
        return RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(samplers)
                .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/" + name)).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withColorTargetState(target).build();
    }

    private static final Message NOTHING = Message.of(Message.json("extra"));

    private Message sky, post;
    /** What the zones do to the colours, or null; how much of the sky is that of a scene. */
    private Zones.Grade grade;
    private float much;
    private SceneEntry skyEntry;
    private Message skyShown, lutShown;
    private ImageTexture skyImage, lutImage;
    private TextureTarget copy, small, smaller;
    private Matrix4f toWorld = new Matrix4f();
    private net.minecraft.world.phys.Vec3 eyes = net.minecraft.world.phys.Vec3.ZERO;
    private boolean failed;
    /** Pictures of the last frames that it changed: for the tests. */
    public int skies, posts;

    private Ambiance() {}

    private static float reach(Message message) {
        return message.number("radius", 0);
    }

    /** Which scene gives the sky and the compositor, from where the eyes are. Outside of any pass. */
    public void prepare(CameraRenderState camera) {
        sky = post = null;
        skyEntry = null;
        grade = null;
        much = 1;
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        if (failed || studio == null || mc.level == null) {
            return;
        }
        String dimension = mc.level.dimension().identifier().toString();
        eyes = camera.pos;
        Zones.look(camera.pos);
        double bestSky = Double.MAX_VALUE, bestPost = Double.MAX_VALUE;
        for (ClientScene scene : studio.scenes()) {
            if (scene.model() == null || !scene.entry().shownIn(dimension)) {
                continue;
            }
            double distance = scene.entry().distanceTo(camera.pos.x, camera.pos.y, camera.pos.z);
            Message s = scene.model().extra("sky"), p = scene.model().extra("post");
            float zone = s == null ? 0 : Zones.world(scene.entry());
            if (s != null && s.blob().capacity() > 0 && zone > 0) { // one is in it
                if (bestSky >= 0 || zone > much) {
                    much = zone;
                    bestSky = -1;
                    sky = s;
                    skyEntry = scene.entry();
                }
            } else if (s != null && !s.flag("zone") && (reach(s) <= 0 || distance < reach(s)) && distance < bestSky && s.blob().capacity() > 0) {
                bestSky = distance;
                sky = s;
                skyEntry = scene.entry();
            }
            if (p != null && (reach(p) <= 0 || distance < reach(p)) && distance < bestPost) {
                bestPost = distance;
                post = p;
            }
        }
        if (Picture.now() != null || Views.now() != null) {
            post = null; // Blender's own compositor works on its renders
        }
        grade = Views.now() != null ? null : Zones.grade(); // what a mirror shows is in the picture already
        toWorld = new Matrix4f(camera.projectionMatrix).mul(camera.viewRotationMatrix).invert();
        if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
            toWorld.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2));
        }
        try {
            if (sky != null && sky != skyShown) {
                if (skyImage == null) {
                    skyImage = new ImageTexture();
                }
                skyImage.update(sky.integer("width"), sky.integer("height"), sky.blob());
                skyShown = sky;
            }
            if (post != null && post.flag("lut") && post != lutShown) {
                if (lutImage == null) {
                    lutImage = new ImageTexture();
                }
                lutImage.update(1024, 32, post.blob());
                lutShown = post;
            }
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The sky or the compositor of a Blender scene cannot be shown", e);
            failed = true;
        }
    }

    /** Instead of Minecraft's sky, when a scene has one; false otherwise. With a shader pack, the pack keeps its own. */
    public boolean drawSky(RenderTarget target) {
        return much > 0.999F && sky(target);
    }

    /** Over the sky of the game, on the edge of a zone. */
    public void drawSomeSky(RenderTarget target) {
        if (much <= 0.999F) {
            sky(target);
        }
    }

    private boolean sky(RenderTarget target) {
        if (sky == null || skyImage == null || Shaders.active() || GameView.INSTANCE.hidesSky()) {
            return false;
        }
        try {
            float turn = (float) Math.toRadians(skyEntry.yaw());
            GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(toWorld, new Vector4f((float) Math.cos(turn), (float) Math.sin(turn), much, 1),
                    new Vector3f(), new Matrix4f());
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender sky", target.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(SKY));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", uniforms);
                pass.setUniform("Sampler0", skyImage.view(), RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, false));
                pass.draw(3, 1, 0, 0);
            }
            skies++;
            return true;
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The sky of a Blender scene cannot be drawn", e);
            failed = true;
            return false;
        }
    }

    private static TextureTarget fit(TextureTarget target, String name, int w, int h, GpuFormat format) {
        if (target == null || target.width != w || target.height != h) {
            if (target != null) {
                target.destroyBuffers();
            }
            target = new TextureTarget(name, w, h, format, null);
        }
        return target;
    }

    private static void screen(TextureTarget into, RenderPipeline pipeline, GpuBufferSlice uniforms, GpuTextureView from) {
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender compositor", into.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", uniforms);
            pass.setUniform("Sampler0", from, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.draw(3, 1, 0, 0);
        }
    }

    /** The sky and the fog of the zones over those of a shader pack. */
    private void drawVeil() {
        Zones.Veil veil = Zones.veil();
        boolean world = sky != null && skyImage != null && skyEntry != null && Zones.world(skyEntry) > 0;
        if (failed || !Shaders.active() || veil == null && !world || GameView.INSTANCE.active()) {
            return;
        }
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try {
            Vector4f none = new Vector4f(0), fog = veil == null ? none : veil.fog(), color = veil == null ? none : veil.sky();
            float turn = skyEntry == null ? 0 : (float) Math.toRadians(skyEntry.yaw());
            Matrix4f more = new Matrix4f().zero();
            more.m00(color.x).m01(color.y).m02(color.z).m03(color.w).m10((float) Math.cos(turn)).m11((float) Math.sin(turn));
            GpuTextureView image = (world ? skyImage : white()).view(); // no upload inside a pass
            GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(toWorld, fog,
                    new Vector3f(veil == null ? 0 : veil.start(), veil == null ? 1 : veil.end(), world ? much : 0), more);
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Zone of ambience", main.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(VEIL));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", uniforms);
                pass.setUniform("Sampler0", image, RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, false));
                pass.setUniform("Sampler1", main.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                pass.draw(3, 1, 0, 0);
            }
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The zones of ambience cannot be drawn over a shader pack", e);
            failed = true;
        }
    }

    /** The compositor of the scene, once the world is drawn. Outside of any pass. */
    public void drawPost() {
        drawVeil();
        if (!failed) {
            Volumes.INSTANCE.draw(Minecraft.getInstance().gameRenderer.mainRenderTarget(), toWorld, eyes);
        }
        if (post == null && grade == null || failed) {
            return;
        }
        Message post = this.post == null ? NOTHING : this.post;
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try {
            float glow = post.number("glow", 0), threshold = post.number("threshold", 1), smooth = post.number("smoothness", 0.1F), size = post.number("size", 0.5F);
            float blur = post.number("blur", 0), vignette = post.number("vignette", 0);
            boolean lut = post.flag("lut") && lutImage != null;
            copy = fit(copy, "Blenmine compositor", main.width, main.height, main.getColorTexture().getFormat());
            if (post.json.has("ops")) {
                nodes(post.json.getAsJsonArray("ops"), main);
            }
            copy.copyColorFrom(main);
            int w = Math.max(1, main.width / 4), h = Math.max(1, main.height / 4);
            small = fit(small, "Blenmine glow", w, h, GpuFormat.RGBA8_UNORM);
            smaller = fit(smaller, "Blenmine glow 2", w, h, GpuFormat.RGBA8_UNORM);
            boolean spread = glow > 0 || blur > 0;
            if (spread) {
                // the size of Glare goes from 0 (small) to 1 (the whole picture); that of Blur is in pixels of the render
                float radius = blur > 0 ? Math.max(1, post.number("blur_pixels", 8)) / 4F / 4F : (0.5F + size * 6) ;
                screen(small, BRIGHT, RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(), new Vector4f(threshold, smooth, blur > 0 ? 1 : 0, 0),
                        new Vector3f(), new Matrix4f()), copy.getColorTextureView());
                for (int i = 0; i < 2; i++) {
                    screen(smaller, BLUR, RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(), new Vector4f(radius / w, 0, 0, 0), new Vector3f(), new Matrix4f()),
                            small.getColorTextureView());
                    screen(small, BLUR, RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(), new Vector4f(0, radius / h, 0, 0), new Vector3f(), new Matrix4f()),
                            smaller.getColorTextureView());
                }
            }
            Matrix4f settings = new Matrix4f().zero();
            settings.m00(post.number("vignette_x", 0.6F)).m01(post.number("vignette_y", 0.6F)).m02(post.number("vignette_soft", 0.3F)).m03((float) main.width / main.height);
            float[] tint = {1, 1, 1};
            if (post.json.has("tint")) {
                for (int k = 0; k < 3; k++) {
                    tint[k] = post.json.getAsJsonArray("tint").get(k).getAsFloat();
                }
            }
            settings.m10(tint[0]).m11(tint[1]).m12(tint[2]);
            Zones.Grade g = grade == null ? new Zones.Grade(1, 1, 1, 1, 1) : grade;
            settings.m20(g.r()).m21(g.g()).m22(g.b()).m30(g.saturation()).m31(g.contrast());
            GpuTextureView table = (lut ? lutImage : white()).view(); // no upload inside a pass
            GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(settings, new Vector4f(spread ? glow : 0, spread ? blur : 0, vignette, lut ? 1 : 0),
                    new Vector3f(post.number("distortion", 0), post.number("dispersion", 0), post.number("pixel", 0)), new Matrix4f());
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender compositor", main.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(FINAL));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", uniforms);
                pass.setUniform("Sampler0", copy.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                pass.setUniform("Sampler1", small.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                pass.setUniform("Lut", table, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                pass.draw(3, 1, 0, 0);
            }
            posts++;
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The compositor of a Blender scene cannot be applied", e);
            failed = true;
        }
    }

    private ImageTexture white;

    private ImageTexture white() {
        if (white == null) {
            white = ImageTexture.white();
        }
        return white;
    }

    /** The scene whose compositor is on the picture, or null: for the tests. */
    public Message post() {
        return post;
    }

    public Message sky() {
        return sky;
    }

    public void clear() {
        sky = post = skyShown = lutShown = null;
        failed = false;
    }
}
