package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import com.mojang.blaze3d.pipeline.RenderTarget;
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
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Draws the Blender scenes of the world: the meshes stay on the GPU, each object adds its matrix. What moves is
 * played from the baked animation, or follows Blender while it is open.
 */
public final class SceneRenderer {
    public static final SceneRenderer INSTANCE = new SceneRenderer();

    /** The corners as the bridge packs them. */
    static final VertexFormat FORMAT = VertexFormat.builder(0).addAttribute("Position", GpuFormat.RGB32_FLOAT).addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Normal", GpuFormat.RGBA8_SNORM).addAttribute("Color", GpuFormat.RGBA8_UNORM).build();
    /** The light around the object: see {@link LightField}. */
    private static final BindGroupLayout LIGHT_FIELD = BindGroupLayout.builder().withUniform("LightField", UniformType.COMBINED_IMAGE_SAMPLER).build();
    private static final RenderPipeline OPAQUE = pipeline("opaque", false, false), CULLED = pipeline("culled", false, true), BLENDED = pipeline("blended", true, false);
    private static final BindGroupLayout IMAGE_VIEW = BindGroupLayout.builder().withUniform("BlenderView", UniformType.UNIFORM_BUFFER).build();
    /** Over the same object, drawn by Minecraft a moment before: its look in the image of Blender. */
    private static final RenderPipeline IMAGE = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/scene_image"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(IMAGE_VIEW).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withVertexShader(BlenderMine.id("core/image")).withFragmentShader(BlenderMine.id("core/image")).withVertexBinding(0, FORMAT)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false, 1, 2))
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).build();
    private static final SceneModel.Material PLAIN =
            new SceneModel.Material("", new float[] {0.8F, 0.8F, 0.8F, 1}, 0, 0.5F, new float[3], "", false, false, false, "",
                    new SceneModel.Finish("", 0, "", new float[3], 1, 0.04F, new float[] {1, 1, 1}, 1.5F, 0, 0, 0, 0, new float[] {1, 1, 1}, 0, new float[] {1, 1, 1}, false, 0, 1.33F, 1, 0, 3), List.of(), null);

    /** With a shader pack of Iris: drawn by its programs for entities, shadows included (see {@link ShadedBuffer}). */
    private static RenderPipeline shadedOpaque, shadedCulled, shadedBlended, shadedGlass;
    /** Beyond the view, an object may still cast a shadow into it. */
    private static final double SHADOW_RANGE = 96;

    /** @param deep what is behind it, drawn later, is hidden */
    private static RenderPipeline shaded(String name, boolean blend, boolean cull, boolean deep) {
        RenderPipeline.Builder builder = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/scene_shaded_" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.FOG).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withBindGroupLayout(BindGroupLayouts.LIGHTING).withBindGroupLayout(BindGroupLayouts.SAMPLER2).withBindGroupLayout(BindGroupLayouts.SAMPLER1)
                .withVertexShader("core/entity").withFragmentShader("core/entity").withVertexBinding(0, IrisLink.entityFormat())
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(cull)
                .withDepthStencilState(deep ? DepthStencilState.DEFAULT : new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
                .withShaderDefine("ALPHA_CUTOUT", 0.1F)
                .withColorTargetState(blend ? new ColorTargetState(BlendFunction.TRANSLUCENT) : ColorTargetState.DEFAULT);
        return (blend ? builder.withShaderDefine("PER_FACE_LIGHTING") : builder).build();
    }

    /** At start: the pipelines that a shader pack of Iris draws as entities, and its shadows. */
    public static void linkShaders() {
        if (!IrisLink.available()) {
            return;
        }
        shadedOpaque = shaded("opaque", false, false, true);
        shadedCulled = shaded("culled", false, true, true);
        shadedBlended = shaded("blended", true, false, true);
        shadedGlass = shaded("glass", true, false, false);
        IrisLink.assign(shadedGlass, "ENTITIES_TRANSLUCENT", "SHADOW_ENTITIES");
        IrisLink.assign(shadedOpaque, "ENTITIES", "SHADOW_ENTITIES");
        IrisLink.assign(shadedCulled, "ENTITIES", "SHADOW_ENTITIES");
        IrisLink.assign(shadedBlended, "ENTITIES_TRANSLUCENT", "SHADOW_ENTITIES");
        IrisLink.onShadows(INSTANCE::drawShadows);
        SurfaceImage.link();
    }

    private static boolean shading() {
        return shadedOpaque != null && IrisLink.available() && Shaders.active();
    }

    private static RenderPipeline pipeline(String name, boolean blend, boolean cull) {
        RenderPipeline.Builder builder = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/scene_" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.FOG).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withBindGroupLayout(BindGroupLayouts.LIGHTING).withBindGroupLayout(BindGroupLayouts.SAMPLER2).withBindGroupLayout(BindGroupLayouts.SAMPLER1)
                .withBindGroupLayout(LIGHT_FIELD).withVertexShader(BlenderMine.id("core/scene")).withFragmentShader(BlenderMine.id("core/scene")).withVertexBinding(0, FORMAT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(cull).withDepthStencilState(DepthStencilState.DEFAULT)
                .withColorTargetState(blend ? new ColorTargetState(BlendFunction.TRANSLUCENT) : ColorTargetState.DEFAULT);
        return (blend ? builder.withShaderDefine("BLEND") : builder).build();
    }

    /** What the GPU holds of a scene. */
    private static final class Gpu {
        final Map<String, MeshBuffer> meshes = new HashMap<>();
        final Map<String, ImageTexture> images = new HashMap<>();
        final Map<String, int[]> lights = new HashMap<>();
        final Map<String, ShadedBuffer> shaded = new HashMap<>();
        final Map<String, LightField> fields = new HashMap<>();
        /** With a shader pack: the image of each material, that carries its metal and its roughness. */
        final Map<String, SurfaceImage> surfaces = new HashMap<>();
        SceneModel model;
        long used;
        /** The largest side of an image here, and how many images there were when it was worked out. */
        int most = Integer.MAX_VALUE, counted = -1;

        /** The images that stay the same stay on the graphics card. */
        void renew(SceneModel now) {
            Map<String, ImageTexture> kept = new HashMap<>(images);
            kept.keySet().removeIf(id -> now.texture(id) == null);
            images.keySet().removeAll(kept.keySet());
            close();
            images.putAll(kept);
            model = now;
            counted = -1;
        }

        void close() {
            meshes.values().forEach(MeshBuffer::close);
            shaded.values().forEach(ShadedBuffer::close);
            shaded.clear();
            fields.values().forEach(LightField::close);
            fields.clear();
            images.values().forEach(ImageTexture::close);
            surfaces.values().forEach(SurfaceImage::close);
            surfaces.clear();
            meshes.clear();
            images.clear();
            lights.clear();
        }
    }

    private record Draw(RenderPipeline pipeline, GpuBuffer buffer, int first, int count, GpuBufferSlice transform, GpuTextureView texture, GpuSampler sampler,
                        float distance, GpuTextureView surface, GpuTextureView light) {}

    /** For the shadows of a shader pack: where it is in the world, since the sun sees it from elsewhere. */
    private record Shadow(GpuBuffer buffer, int first, int count, Matrix4f pose, double x, double y, double z, GpuTextureView texture, GpuSampler sampler) {}

    private final Map<String, Gpu> scenes = new HashMap<>();
    private final List<Draw> opaque = new ArrayList<>(), blended = new ArrayList<>();
    /** What the image of Blender shows already (see {@link GameView}): only its depth matters. */
    private final List<Draw> replaced = new ArrayList<>();
    /** With MC Renderer: the objects whose look is Blender's. */
    private final List<Draw> imaged = new ArrayList<>();
    /** Drawn by the shader pack of Iris. */
    private final List<Draw> shadedDraws = new ArrayList<>(), shadedBlendedDraws = new ArrayList<>();
    private final List<Shadow> shadows = new ArrayList<>();
    private boolean replacing, imaging, shade;
    private ShadedBuffer shadedNow;
    private LightField fieldNow;
    private boolean visibleNow;
    /** Their materials are drawn by {@link Surfaces}; what this object mirrors, and how much of the sun it gets. */
    private boolean rich;
    private Probes.Probe probeNow;
    private float sunNow;
    /** The object casts a shadow on the blocks (see {@link ObjectShadows}): where, and how big. */
    private boolean castNow, casting;
    private final Vector3f middleNow = new Vector3f();
    private float radiusNow;
    private Vec3 cameraNow = Vec3.ZERO;
    private GpuBufferSlice imageView;
    private ImageTexture white;
    private static final int MAX_WORN = 64;
    private final Set<String> worn = new HashSet<>();
    private boolean failed;
    /** The id of a scene that is left out, to know what it costs (see {@code SceneInfos}); or null. */
    public static String without;
    /** Draw calls of the last frame. */
    public int draws;

    private SceneRenderer() {}

    /** Uploads what changed and lists what is to draw. Outside of any render pass. */
    public void prepare(CameraRenderState camera) {
        opaque.clear();
        blended.clear();
        replaced.clear();
        imaged.clear();
        shadedDraws.clear();
        shadedBlendedDraws.clear();
        shadows.clear();
        ObjectShadows.INSTANCE.clear();
        LampShadows.INSTANCE.begin();
        Views.INSTANCE.begin();
        Surfaces.INSTANCE.begin();
        if (Views.now() == null && !Probes.busy()) {
            Volumes.INSTANCE.begin();
        }
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        if (failed || studio == null || mc.level == null) {
            return;
        }
        frame++;
        SceneItems.around.clear();
        if (Views.now() == null) {
            SceneItems.inHand.clear();
        }
        for (Iterator<Map.Entry<String, Gpu>> it = scenes.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Gpu> entry = it.next();
            String key = entry.getKey();
            if (key.startsWith(HELD)) {
                if (frame - entry.getValue().used > 200) {
                    entry.getValue().close();
                    it.remove();
                }
                continue;
            }
            int wearer = key.indexOf('/');
            ClientScene scene = studio.scene(wearer < 0 ? key : key.substring(0, wearer));
            if (scene == null || scene.model() == null || wearer >= 0 && !worn.contains(key)) {
                entry.getValue().close();
                it.remove();
            }
        }
        try {
            String dimension = mc.level.dimension().identifier().toString();
            for (ClientScene scene : studio.scenes()) {
                if (scene.model() != null && scene.entry().shownIn(dimension) && !scene.entry().id().equals(without)) {
                    replacing = scene == GameView.INSTANCE.replaced();
                    imaging = scene == GameView.INSTANCE.overlaid();
                    prepare(mc.level, camera, scene, scene.entry().id(), scene.entry(), -1, studio.animates(scene), mc.getDeltaTracker().getGameTimeDeltaPartialTick(false));
                }
            }
            worn.clear();
            replacing = imaging = false;
            only = null;
            for (Entity entity : Probes.busy() ? List.<Entity>of() : mc.level.entitiesForRendering()) {
                ClientScene scene = worn.size() < MAX_WORN && entity.position().distanceToSqr(camera.pos) < 128 * 128 ? Worn.of(entity) : null;
                if (scene != null && Worn.visible(entity)) {
                    float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(!mc.level.tickRateManager().isEntityFrozen(entity));
                    String key = scene.entry().id() + "/" + entity.getId();
                    worn.add(key); // each has its own buffers: they are not at the same step
                    except = SceneItems.shot(scene.model());
                    prepare(mc.level, camera, scene, key, Worn.place(scene.entry(), entity, partial), Worn.frame(scene, entity, partial), scene.entry().playing(), partial);
                }
            }
            except = java.util.Set.of();
            ClientShots.each(mc.getDeltaTracker().getGameTimeDeltaPartialTick(false), (shot, ticks, n) -> {
                ClientScene scene = studio.scene(shot.scene());
                SceneModel.Instance instance = scene == null || scene.model() == null ? null
                        : scene.model().instances().stream().filter(i -> i.key().equals(shot.object())).findFirst().orElse(null);
                if (instance != null) {
                    String key = scene.entry().id() + "/shots";
                    worn.add(key);
                    only = shot.object();
                    nth = n;
                    prepare(mc.level, camera, scene, key, scene.entry(), 0, false, 0, shot.pose(ticks, camera.pos, instance, scene.entry().scale()));
                }
            });
        } catch (RuntimeException e) {
            fail(e);
        } finally {
            only = null;
            except = java.util.Set.of();
            nth = 0;
        }
    }

    /** The only object of the scene to draw, or null; and one that is not in the hand: what a weapon shoots. */
    private String only;
    private java.util.Set<String> except = java.util.Set.of();

    private void fail(RuntimeException e) {
        BlenderMine.LOG.error("The Blender scenes cannot be drawn", e);
        failed = true;
        Surfaces.INSTANCE.begin();
        opaque.clear();
        blended.clear();
        imaged.clear();
        shadedDraws.clear();
        shadedBlendedDraws.clear();
        shadows.clear();
    }

    /** Once the game has listed its creatures, with the scenes that they hold or wear. Outside of any render pass. */
    public void finish(CameraRenderState camera) {
        Minecraft mc = Minecraft.getInstance();
        if (failed || mc.level == null) {
            return;
        }
        try {
            replacing = imaging = false;
            items(mc.level, camera, SceneItems.around, false);
            blended.sort(Comparator.comparingDouble(draw -> -draw.distance));
            shadedBlendedDraws.sort(Comparator.comparingDouble(draw -> -draw.distance));
            if (!imaged.isEmpty()) {
                imageView = GameView.INSTANCE.imageView(); // no upload inside a pass
            }
            ObjectShadows.INSTANCE.prepare(camera);
            Surfaces.INSTANCE.end(camera);
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private static final String HELD = "held|";
    private long frame;
    /** Something in a hand, not in the world: its key begins with this, and it is the nth of its scene. */
    private boolean held, inHand;
    private int nth;
    private RenderTarget handDepth;

    private void items(ClientLevel level, CameraRenderState camera, List<SceneItems.Held> items, boolean hand) {
        Map<ClientScene, Integer> times = new HashMap<>();
        held = true;
        inHand = hand;
        try {
            for (SceneItems.Held item : items) {
                SceneModel model = item.scene().model();
                if (model == null) {
                    continue;
                }
                nth = times.merge(item.scene(), 1, Integer::sum);
                // from the axes of the game back to those of Blender: the objects are turned to the former
                Matrix4f base = new Matrix4f(item.pose()).mul(new Matrix4f(1, 0, 0, 0, 0, 0, 1, 0, 0, -1, 0, 0, 0, 0, 0, 1));
                String key = HELD + (hand ? "hand|" : "") + item.scene().entry().id();
                except = SceneItems.shot(model);
                prepare(level, camera, item.scene(), key, item.scene().entry(), item.frame(), item.frame() >= 0 || item.scene().entry().playing(),
                        Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false), base);
                scenes.get(key).used = frame;
            }
        } finally {
            held = inHand = false;
            except = java.util.Set.of();
            nth = 0;
        }
    }

    /**
     * What is in the hand of who plays: over the picture, with a depth of its own.
     *
     * @param pack a shader pack has drawn it already, in its own light
     */
    public void drawHand(CameraRenderState camera, boolean pack) {
        Minecraft mc = Minecraft.getInstance();
        if (SceneItems.inHand.isEmpty() || pack != Shaders.active() || failed || mc.level == null || Views.now() != null) {
            return;
        }
        List<SceneItems.Held> items = new ArrayList<>(SceneItems.inHand);
        SceneItems.inHand.clear();
        if (pack) { // Iris places the hand in front of the eyes, and shakes it with the projection
            com.mojang.blaze3d.vertex.PoseStack bob = new com.mojang.blaze3d.vertex.PoseStack();
            var game = (blendermine.client.mixin.GameRendererAccessor) mc.gameRenderer;
            game.blendermine$bobHurt(camera, bob);
            if (mc.options.bobView().get()) {
                game.blendermine$bobView(camera, bob);
            }
            Matrix4f there = new Matrix4f(camera.viewRotationMatrix).invert().mul(bob.last().pose());
            items.replaceAll(item -> new SceneItems.Held(item.scene(), new Matrix4f(there).mul(item.pose()), item.frame()));
        }
        RenderTarget main = mc.gameRenderer.mainRenderTarget();
        org.joml.Matrix4fStack stack = RenderSystem.getModelViewStack();
        stack.pushMatrix();
        RenderSystem.backupProjectionMatrix();
        try {
            stack.set(camera.viewRotationMatrix);
            if (handDepth == null || handDepth.width != main.width || handDepth.height != main.height) {
                if (handDepth != null) {
                    handDepth.destroyBuffers();
                }
                handDepth = new com.mojang.blaze3d.pipeline.TextureTarget("Blenmine hand", main.width, main.height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
                handProjection = handProjection == null ? new net.minecraft.client.renderer.ProjectionMatrixBuffer("Blenmine hand") : handProjection;
            }
            var hud = ((blendermine.client.mixin.GameRendererAccessor) mc.gameRenderer).blendermine$hud();
            hud.setupPerspective(0.05F, camera.depthFar, camera.hudFov, main.width, main.height);
            Matrix4f projection = hud.getMatrix(new Matrix4f());
            RenderSystem.setProjectionMatrix(handProjection.getBuffer(projection), com.mojang.blaze3d.ProjectionType.PERSPECTIVE);
            opaque.clear();
            blended.clear();
            Surfaces.INSTANCE.again();
            items(mc.level, camera, items, true);
            Surfaces.INSTANCE.end(camera, projection);
            // with a pack, only its depth: the colours are there
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender objects in the hand",
                    (pack ? handDepth : main).getColorTextureView(), Optional.empty(), handDepth.getDepthTextureView(), OptionalDouble.of(0))) {
                RenderSystem.bindDefaultUniforms(pass);
                draw(pass, opaque);
                if (!pack) {
                    draw(pass, blended);
                }
            }
            Surfaces.INSTANCE.hand += Surfaces.INSTANCE.any() ? 1 : 0;
            Surfaces.INSTANCE.aside(handDepth);
            Surfaces.INSTANCE.draw();
            Surfaces.INSTANCE.drawWhole();
        } catch (RuntimeException e) {
            fail(e);
        } finally {
            Surfaces.INSTANCE.aside(null);
            opaque.clear();
            blended.clear();
            RenderSystem.restoreProjectionMatrix();
            stack.popMatrix();
        }
    }

    private net.minecraft.client.renderer.ProjectionMatrixBuffer handProjection;

    /** @param stride the frame of the animation to show (see {@link Worn#frame}); or -1 for the time of the world */
    private void prepare(ClientLevel level, CameraRenderState camera, ClientScene scene, String key, SceneEntry entry, float stride, boolean animate, float partial) {
        Vec3 pos = camera.pos;
        prepare(level, camera, scene, key, entry, stride, animate, partial, new Matrix4f().translation((float) (entry.x() - pos.x), (float) (entry.y() - pos.y),
                (float) (entry.z() - pos.z)).rotateY((float) Math.toRadians(-entry.yaw())).scale(entry.scale()));
    }

    /** @param base from the scene, in the axes of the game, to the world around the eyes */
    private void prepare(ClientLevel level, CameraRenderState camera, ClientScene scene, String key, SceneEntry entry, float stride, boolean animate, float partial, Matrix4f base) {
        SceneModel model = scene.model();
        Gpu gpu = scenes.computeIfAbsent(key, id -> new Gpu());
        if (gpu.model != model) {
            gpu.renew(model); // revisions count from the start of each model
        }
        gpu.most = most(gpu, model);
        long moment = System.nanoTime();
        gpu.meshes.entrySet().removeIf(e -> {
            boolean gone = e.getValue().used == 0 ? model.mesh(e.getKey()) == null : moment - e.getValue().used > 2_000_000_000L;
            if (gone) {
                e.getValue().close();
            }
            return gone;
        });
        SceneModel.Animation animation = animate || Picture.now() != null && scene == BlenderMineClient.studio().current() ? model.animation() : null;
        float frame = animation == null ? 0 : (float) (Picture.clock(level::getGameTime, partial) / 20 * animation.fps % animation.frames);
        if (animation != null && stride >= 0) {
            frame = Math.min(stride, animation.total - 1);
        } else if (animation != null && Picture.now() != null && !Picture.now().film() && scene == BlenderMineClient.studio().current()) {
            frame = Math.clamp((Picture.now().frame - animation.start) / animation.step, 0, animation.frames - 1);
        }
        Vec3 pos = camera.pos;
        cameraNow = pos;
        shade = shading() && !replacing && !imaging && !inHand;
        rich = !replacing && !imaging && Surfaces.INSTANCE.draws(model);
        blendermine.core.link.Message shadowing = model.extra("shadows");
        casting = !replacing && !inHand && (shadowing == null || !shadowing.flag("off"));
        if (casting) {
            ObjectShadows.INSTANCE.soften(shadowing == null ? 0 : shadowing.number("soft", 0));
        }
        Matrix4f view = RenderSystem.getModelViewMatrixCopy();
        float[] sampled = new float[16];
        Motion motion = !held && entry.placed() && BlenderMineClient.studio().moves(scene) ? scene.motion() : null;
        Vector3f middle = new Vector3f();
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            boolean fog = mesh != null && mesh.id().endsWith(Volumes.KEY);
            if (mesh == null || mesh.corners() == 0 && !fog || only != null && !only.equals(instance.key()) || except.contains(instance.key())) {
                continue;
            }
            float[] matrix;
            float at = animation == null ? -1 : frame; // what this one shows
            if (motion != null && motion.drives(instance.key())) {
                motion.matrix(instance, model.animation(), partial, at, sampled);
                at = model.animation() == null ? -1 : motion.frame(instance.key(), partial, at);
                matrix = sampled;
            } else {
                matrix = animation != null && animation.matrix(instance.key(), frame, sampled) ? sampled : instance.matrix();
            }
            if (matrix[15] == 0) {
                continue; // not in this frame
            }
            String own = nth == 0 ? instance.key() : instance.key() + "#" + nth, place = key + "|" + own;
            if (Probes.INSTANCE.hides(place)) {
                continue;
            }
            blendermine.core.scene.Book book = at < 0 ? null : model.animation().books.get(mesh.id());
            SceneModel.Mesh page = book == null ? null : book.at(at);
            if (page != null) {
                if (page.corners() == 0) {
                    continue;
                }
                mesh = page;
            }
            Matrix4f pose = new Matrix4f(base).mul(rows(SceneModel.toMinecraft(matrix)));
            if (fog) {
                if (!replacing && !imaging && !inHand && Views.now() == null && !Probes.busy()) {
                    Volumes.INSTANCE.add(scene.entry().id(), model, mesh.id(), pose, pos);
                }
                continue;
            }
            float[] lives = inHand || only != null ? null : Cloths.INSTANCE.live(model, mesh, place, level, pose, pos, partial);
            MeshBuffer buffer = gpu.meshes.computeIfAbsent(lives == null ? mesh.id() : mesh.id() + "#" + own, id -> new MeshBuffer());
            buffer.used = page == null && lives == null ? 0 : moment;
            buffer.update(mesh);
            SceneModel.ShapeTrack track = at < 0 ? null : model.animation().meshes.get(mesh.id());
            if (lives != null) {
                buffer.show(lives);
            } else if (track != null) {
                buffer.deform(model.animation(), track, at);
            } else if (buffer.deformed()) {
                buffer.restore();
            }
            pose.transformPosition(buffer.center[0], buffer.center[1], buffer.center[2], middle);
            float radius = buffer.radius * maxScale(pose);
            double wx = pos.x + middle.x, wy = pos.y + middle.y, wz = pos.z + middle.z;
            visibleNow = inHand || camera.cullFrustum.isVisible(new AABB(wx - radius, wy - radius, wz - radius, wx + radius, wy + radius, wz + radius));
            if (!visibleNow && !((shade || casting) && middle.length() - radius < SHADOW_RANGE)) {
                continue;
            }
            int light = light(level, gpu, own, wx, wy, wz, radius);
            castNow = casting && LightCoordsUtil.sky(light) >= 8; // no sun in a cave
            if (rich && visibleNow) {
                float mirrors = 0;
                boolean fine = false;
                for (SceneModel.Range range : mesh.ranges()) {
                    SceneModel.Material material = model.material(range.material()), shiny = Views.INSTANCE.polished(model, material);
                    fine |= shiny != null;
                    material = shiny != null ? shiny : material;
                    mirrors = Math.max(mirrors, material == null ? 0 : material.mirrors());
                }
                Probes.INSTANCE.want(inHand ? "hand" : place, wx, wy, wz, radius, mirrors, middle.length(), pos, fine);
                probeNow = Probes.INSTANCE.of(inHand ? "hand" : place, wx, wy, wz, radius);
            }
            sunNow = gpu.lights.get(own)[3];
            middleNow.set(middle);
            radiusNow = radius;
            fieldNow = gpu.fields.computeIfAbsent(own, k -> new LightField());
            fieldNow.update(level, buffer.center, buffer.half, pose, pos.x, pos.y, pos.z, own.hashCode());
            shadedNow = null;
            if (shade) {
                shadedNow = gpu.shaded.computeIfAbsent(own, k -> new ShadedBuffer());
                shadedNow.update(buffer, model, light, PLAIN, fieldNow, pose, pos.x, pos.y, pos.z);
            }
            boolean mirrored = pose.determinant3x3() < 0;
            Portals.Link link = held || only != null ? null : Portals.INSTANCE.seen(entry, instance, mesh, matrix);
            for (SceneModel.Range range : mesh.ranges()) {
                if (range.count() > 0 && !(!held && visibleNow && !replacing && !imaging && Views.INSTANCE.add(key, entry, model, motion, instance.key(), mesh, range,
                        model.material(range.material()), pose, view, pos, middle.length() - radius, mirrored, link))) {
                    add(gpu, model, buffer, range, pose, view, light, mirrored, middle.length());
                }
            }
        }
    }

    private void add(Gpu gpu, SceneModel model, MeshBuffer buffer, SceneModel.Range range, Matrix4f pose, Matrix4f view, int light, boolean mirrored, float distance) {
        SceneModel.Material material = model.material(range.material());
        if (material == null) {
            material = PLAIN;
        }
        SceneModel.Material shiny = Views.INSTANCE.polished(model, material);
        material = shiny != null ? shiny : material;
        SceneModel.Finish finish = material.finish();
        boolean glassy = rich && material.glassy(), through = glassy || material.blend();
        SceneModel.Texture image = material.texture().isEmpty() ? null : model.texture(material.texture());
        if (white == null) {
            white = ImageTexture.white();
        }
        GpuTextureView texture = uploaded(gpu, model, material.texture(), white.view()), surface = uploaded(gpu, model, material.surface(), white.view());
        GpuTextureView plain = texture;
        if (shadedNow != null && IrisLink.surfaced()) { // what is drawn after the pack is not for the pack too
            GpuTextureView made = gpu.surfaces.computeIfAbsent(material.id(), id -> new SurfaceImage()).update(rich ? chalk(material) : material, image,
                    rich || material.surface().isEmpty() ? null : model.texture(material.surface()), gpu.most);
            texture = made == null ? texture : made;
        }
        GpuSampler chosen = RenderSystem.getSamplerCache().getRepeat(material.nearest() ? FilterMode.NEAREST : FilterMode.LINEAR, true);
        if (shadedNow != null && !glassy) {
            int first = shadedNow.first(range), count = shadedNow.count(range);
            boolean culled = material.cull() && !mirrored;
            if (!material.blend() && !held) { // the game shows the pack what is held
                shadows.add(new Shadow(shadedNow.buffer(), first, count, new Matrix4f(pose), cameraNow.x, cameraNow.y, cameraNow.z, texture, chosen));
            }
            if (visibleNow) {
                GpuBufferSlice placed = RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(view).mul(pose));
                RenderPipeline shadedPipeline = material.blend() ? WaterRenderer.INSTANCE.any() ? shadedGlass : shadedBlended : culled ? shadedCulled : shadedOpaque;
                (material.blend() ? shadedBlendedDraws : shadedDraws).add(new Draw(shadedPipeline, shadedNow.buffer(), first, count, placed, texture,
                        chosen, distance, null, null));
            }
            if (!rich) {
                return;
            }
        }
        if (shadedNow == null && castNow) {
            ObjectShadows.INSTANCE.add(buffer.buffer(), range.first(), range.count(), pose, middleNow, radiusNow, plain, chosen, material.color(),
                    glassy ? finish.transmission() * (1 - material.metallic()) : 0, finish.cut(), through);
        }
        if (casting && !through && LampShadows.INSTANCE.wants(middleNow, radiusNow)) {
            LampShadows.INSTANCE.add(buffer.buffer(), range.first(), range.count(), pose, middleNow, radiusNow, plain, chosen, finish.cut(),
                    finish.shine()[0] + finish.shine()[1] + finish.shine()[2] > 0.05F, buffer.deformed() ? frame : 0);
        }
        if (!visibleNow) {
            return;
        }
        float[] color = material.color(), emission = material.emission();
        // the last row of an affine matrix says nothing: it carries the emission
        Matrix4f packed = new Matrix4f(pose).m03(rich ? 0 : emission[0]).m13(rich ? 0 : emission[1]).m23(rich ? 0 : emission[2]);
        // below 0: Surfaces does the rest
        Vector3f lights = new Vector3f(LightCoordsUtil.block(light) * 16, LightCoordsUtil.sky(light) * 16,
                rich ? -1 : Math.round(material.roughness() * 255) + Math.min(material.metallic(), 1) * 0.99F);
        GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(view, new Vector4f(color[0], color[1], color[2], finish.cut() ? 2 : color[3]), lights, packed);
        if (rich) {
            boolean drawn = shadedNow != null || inHand && Shaders.active() && !through ? !glassy : !through;
            List<SceneModel.Layer> layers = material.layers();
            for (int i = 0; i < Math.max(1, layers.size()); i++) { // the shaders of a mix come one over the other
                SceneModel.Layer layer = layers.isEmpty() ? null : layers.get(i);
                SceneModel.Material one = layer == null ? material : layer.material();
                float[] own = one.color();
                Surfaces.INSTANCE.add(drawn, one, buffer.buffer(), range.first(), range.count(), layer == null ? transform : RenderSystem.getDynamicUniforms().writeTransform(view,
                                new Vector4f(own[0], own[1], own[2], finish.cut() ? 2 : own[3]), lights, packed), layer == null ? plain : uploaded(gpu, model, one.texture(), white.view()),
                        chosen, layer == null ? surface : uploaded(gpu, model, one.surface(), white.view()), uploaded(gpu, model, one.finish().normal(), null),
                        uploaded(gpu, model, one.finish().glow(), null), fieldNow.image().view(), probeNow, cameraNow.x, cameraNow.y, cameraNow.z, sunNow,
                        Math.clamp(radiusNow * 0.8F, 0.05F, 2), distance, pose, middleNow, radiusNow, layer, i, layer == null ? null : uploaded(gpu, model, layer.mask(), null));
            }
            if (!drawn || shadedNow != null) {
                return;
            }
        }
        RenderPipeline pipeline = material.blend() ? BLENDED : material.cull() && !mirrored ? CULLED : OPAQUE;
        Draw draw = new Draw(pipeline, buffer.buffer(), range.first(), range.count(), transform, texture, chosen, distance, surface, fieldNow.image().view());
        (replacing ? replaced : material.blend() ? blended : opaque).add(draw);
        if (imaging) {
            imaged.add(draw);
        }
    }

    /** On a computer with little memory, all the images of a scene together do not take more than their share of it. */
    private static int most(Gpu gpu, SceneModel model) {
        if (!blendermine.core.client.Machine.light()) {
            return Integer.MAX_VALUE;
        }
        if (gpu.counted != model.textures().size()) {
            gpu.counted = model.textures().size();
            int side = blendermine.core.client.Machine.LIGHT_SIDE * 2;
            long all;
            do {
                side /= 2;
                all = 0;
                for (SceneModel.Texture image : model.textures()) {
                    double less = Math.min(1, (double) side / Math.max(image.width(), image.height()));
                    all += (long) (image.width() * less * image.height() * less * 16 / 3);
                }
            } while (side > 128 && all > blendermine.core.client.Machine.LIGHT_BYTES);
            gpu.most = side;
        }
        return gpu.most;
    }

    /** An image of the scene on the GPU. */
    private static GpuTextureView uploaded(Gpu gpu, SceneModel model, String id, GpuTextureView otherwise) {
        SceneModel.Texture image = id.isEmpty() ? null : model.texture(id);
        if (image == null) {
            return otherwise;
        }
        ImageTexture uploaded = gpu.images.computeIfAbsent(id, name -> new ImageTexture());
        uploaded.update(image, gpu.most);
        return uploaded.view() == null ? otherwise : uploaded.view();
    }

    /** The same without anything that shines: the shader pack gives its light and its shadows to that. */
    private static SceneModel.Material chalk(SceneModel.Material m) {
        return new SceneModel.Material(m.id(), m.color(), 0, 1, m.emission(), m.texture(), m.nearest(), m.cull(), m.blend(), "", m.finish(), List.of(), m.source());
    }

    private static final double[][] AROUND = {{0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};

    private static Matrix4f rows(float[] m) {
        return new Matrix4f(m[0], m[4], m[8], m[12], m[1], m[5], m[9], m[13], m[2], m[6], m[10], m[14], m[3], m[7], m[11], m[15]);
    }

    private static float maxScale(Matrix4f m) {
        Vector3f scale = m.getScale(new Vector3f());
        return Math.max(scale.x, Math.max(scale.y, scale.z));
    }

    /**
     * The brightest light around the object: its middle may be inside a block. Going out from it, what is behind a block (the
     * day over the roof of a cave) does not count. Looked up twice a second.
     */
    private static int light(ClientLevel level, Gpu gpu, String key, double x, double y, double z, float radius) {
        int now = (int) (level.getGameTime() / 10), place = BlockPos.containing(x, y, z).hashCode();
        int[] known = gpu.lights.computeIfAbsent(key, k -> new int[] {-1, 0, 0, 0});
        if (known[0] != now || known[1] != place) {
            double r = Math.min(radius, 8) + 0.5;
            int light = 0;
            int steps = (int) Math.ceil(r);
            for (double[] o : AROUND) {
                boolean open = false;
                for (int i = 0; i <= steps; i++) {
                    double d = r * i / steps;
                    BlockPos pos = BlockPos.containing(x + o[0] * d, y + o[1] * d, z + o[2] * d);
                    boolean solid = level.getBlockState(pos).isSolidRender();
                    if (solid && open) {
                        break;
                    }
                    if (!solid) {
                        open = true;
                        light = LightCoordsUtil.max(light, LightCoordsUtil.getLightCoords(level, pos));
                    }
                }
            }
            known[0] = now;
            known[1] = place;
            known[2] = light;
            known[3] = LightCoordsUtil.sky(light) >= 8 && Surfaces.sunlit(level, x, y, z, radius) ? 1 : 0;
        }
        return known[2];
    }

    /** In the solid pass. */
    public void draw(RenderPass pass) {
        draws = opaque.size() + blended.size() + replaced.size() + shadedDraws.size() + shadedBlendedDraws.size();
        if (!Shaders.active()) { // a pack has its own targets, and would paint over this
            drawScenes(pass);
            drawImage(pass);
        } else if (shadedOpaque != null) {
            draw(pass, shadedDraws);
            draw(pass, shadedBlendedDraws);
            shadedDraws.clear();
            shadedBlendedDraws.clear();
        }
    }

    /** Called by Iris while it draws what the sun sees, outside of any pass. */
    private void drawShadows(Matrix4f modelView, Matrix4f projection, double x, double y, double z) {
        if (shadows.isEmpty() || !Shaders.active()) {
            return;
        }
        RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget(); // Iris puts its shadow map there meanwhile
        List<GpuBufferSlice> placed = new ArrayList<>(shadows.size());
        for (Shadow shadow : shadows) {
            Matrix4f pose = new Matrix4f().translation((float) (shadow.x - x), (float) (shadow.y - y), (float) (shadow.z - z)).mul(shadow.pose);
            placed.add(RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(modelView).mul(pose)));
        }
        GpuTextureView lightmap = Minecraft.getInstance().gameRenderer.lightmap();
        GpuSampler clamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender objects in the shadows", target.getColorTextureView(),
                Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(shadedOpaque));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Sampler2", lightmap, clamp);
            pass.setUniform("Sampler1", Minecraft.getInstance().gameRenderer.overlayTexture().getTextureView(), clamp);
            for (int i = 0; i < shadows.size(); i++) {
                Shadow shadow = shadows.get(i);
                pass.setUniform("DynamicTransforms", placed.get(i));
                pass.setUniform("Sampler0", shadow.texture, shadow.sampler);
                pass.setVertexBuffer(0, shadow.buffer.slice());
                pass.draw(shadow.count, 1, shadow.first, 0);
            }
        }
    }

    private void drawScenes(RenderPass pass) {
        opaque.sort(Comparator.comparingInt(draw -> System.identityHashCode(draw.pipeline)));
        draw(pass, opaque);
        Views.INSTANCE.draw(pass);
        opaque.clear();
        replaced.clear();
        if (Shaders.active() || !WaterRenderer.INSTANCE.any()) { // otherwise after the water: one sees it through glass
            draw(pass, blended);
            blended.clear();
        }
    }

    /** What one sees through, once the water behind it is there. Outside of any pass. */
    public void drawAfterWater() {
        if (Shaders.active() || blended.isEmpty()) {
            return;
        }
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender glass", main.getColorTextureView(), Optional.empty(),
                main.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            draw(pass, blended);
            blended.clear();
        }
    }

    /** A shader pack changes everything until the end: the scenes and the image of Blender come after it. Outside of any pass. */
    public void drawAfterShaders() {
        if (!Shaders.active() || opaque.isEmpty() && blended.isEmpty() && imaged.isEmpty() && !Views.INSTANCE.any()) {
            return;
        }
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender objects", main.getColorTextureView(), Optional.empty(),
                main.getDepthTextureView(), OptionalDouble.empty())) {
            drawScenes(pass);
            drawImage(pass);
        }
    }

    private void drawImage(RenderPass pass) {
        if (imaged.isEmpty()) {
            return;
        }
        pass.pushDebugGroup(() -> "Blender image");
        pass.setPipeline(RenderSystem.getCompiledPipeline(IMAGE));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("BlenderView", imageView);
        pass.setUniform("Sampler0", GameView.INSTANCE.image(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        for (Draw draw : imaged) {
            pass.setUniform("DynamicTransforms", draw.transform);
            pass.setVertexBuffer(0, draw.buffer.slice());
            pass.draw(draw.count, 1, draw.first, 0);
        }
        pass.popDebugGroup();
        imaged.clear();
    }

    /** For the depth of what Blender draws itself. */
    void drawReplaced(RenderPass pass) {
        draw(pass, replaced);
    }

    private void draw(RenderPass pass, List<Draw> list) {
        if (list.isEmpty()) {
            return;
        }
        pass.pushDebugGroup(() -> "Blender scenes");
        GpuTextureView lightmap = Minecraft.getInstance().gameRenderer.lightmap();
        GpuSampler clamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        RenderPipeline bound = null;
        for (Draw draw : list) {
            if (draw.pipeline != bound) {
                bound = draw.pipeline;
                pass.setPipeline(RenderSystem.getCompiledPipeline(bound));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("Sampler2", lightmap, clamp);
                if (bound == shadedOpaque || bound == shadedCulled || bound == shadedBlended) {
                    pass.setUniform("Sampler1", Minecraft.getInstance().gameRenderer.overlayTexture().getTextureView(), clamp);
                }
            }
            pass.setUniform("DynamicTransforms", draw.transform);
            pass.setUniform("Sampler0", draw.texture, draw.sampler);
            if (draw.surface != null) {
                pass.setUniform("Sampler1", draw.surface, draw.sampler);
                pass.setUniform("LightField", draw.light, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            }
            pass.setVertexBuffer(0, draw.buffer.slice());
            pass.draw(draw.count, 1, draw.first, 0);
        }
        pass.popDebugGroup();
    }

    /** The world is left. */
    public void clear() {
        scenes.values().forEach(Gpu::close);
        scenes.clear();
        opaque.clear();
        blended.clear();
        shadedDraws.clear();
        shadedBlendedDraws.clear();
        shadows.clear();
        Views.INSTANCE.clear();
        Surfaces.INSTANCE.clear();
        failed = false;
    }
}
