package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.client.bridge.WorldFeed;
import blendermine.client.screen.BlenderScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.session.BlenderSession;
import blendermine.core.session.DesktopState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;

/**
 * The world as the render engine of Blender sees it, in place of Minecraft's own rendering.
 *
 * <p>Blender always draws what the player saw a moment ago. Minecraft still works out how far each pixel is, which
 * tells where that place was in Blender's image: what is shown is the image of Blender on the world of now, so the view
 * answers at once. Minecraft draws the rest on top, at the right depth: mobs, players, particles, clouds, the hand.
 */
public final class GameView {
    public static final GameView INSTANCE = new GameView();

    /** Blender's image is a little wider than the window, for when the player turns; wider still when they turn fast. */
    private static final float[] MARGINS = {1.12F, 1.3F, 1.6F};
    /** About how old the image is, in seconds, when it is shown. */
    private static final float LATENCY = 0.08F;
    private static final int MEMORY = 128;

    /** result = image * how much of it + what is there * the rest (alpha) */
    private static final RenderPipeline COMPOSE = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/game"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/game")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.ONE, BlendFactor.SRC_ALPHA, BlendFactor.ZERO, BlendFactor.ONE))).build();

    /** What the player saw. */
    private record Seen(int number, long time, Vec3 position, Matrix4f toScreen) {}

    private boolean wanted, asked, announced, failed;
    private int width, height, scale = 100;
    private boolean minecraftSky = true;
    private String engine = "";
    /** MC Renderer: Minecraft, or its shader pack, draws the world; Blender, only its own objects. */
    private boolean objects;
    /** What draws them, and its name; "MINECRAFT" when Blender has nothing to draw at all. */
    private String content = "", contentName = "";
    /** A picture that Blender asked for needs the objects from its place, rather than from the eyes of the player. */
    private Picture aimed;
    private int aimedNumber;
    private int doneNumber;
    private long lastImage, idleSince;
    private final SurfaceTexture texture = new SurfaceTexture();
    private final Seen[] seen = new Seen[MEMORY];
    private int number;
    private float[] lastMatrix = new float[16];
    private float lastLens, lastFrame;
    private final Quaternionf lastTurn = new Quaternionf();
    private long lastLook, calmSince;
    private int margin;

    /** For the frame being drawn. */
    private boolean active, overlay;
    private Seen shown;
    private Matrix4f toWorld = new Matrix4f();
    private Vec3 position = Vec3.ZERO;
    private ChunkSectionsToRender terrain;
    private RenderTarget depth;
    private ProjectionMatrixBuffer imageView;
    /** Images of Blender shown so far, for the tests. */
    public int images;
    /** Sum of their ages when they arrived, in seconds. */
    public double ages;

    private GameView() {}

    // ---------------------------------------------------------------- on and off

    public boolean wanted() {
        return wanted;
    }

    /** Blender draws the world of this frame. */
    public boolean active() {
        return active;
    }

    public String engine() {
        return engine;
    }

    /** The name of the last engine, for a Blender that starts without a project. */
    private static Path memory() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("blendermine").resolve("engine.txt");
    }

    public void toggle() {
        lastWater = null;
        Studio studio = BlenderMineClient.studio();
        Minecraft mc = Minecraft.getInstance();
        if (wanted) {
            off();
            BlenderMineClient.overlay("render.minecraft");
            return;
        }
        if (studio == null || mc.level == null) {
            BlenderMineClient.tell(true, "no_server");
            return;
        }
        wanted = true;
        failed = false;
        if (!engine.isEmpty() && !objects) {
            Shaders.pause();
        }
        if (studio.phase() == Studio.Phase.OFF) {
            ClientScene near = BlenderMineClient.nearest(mc);
            if (near != null) {
                studio.openQuietly(near.entry().id());
            } else {
                String last = "";
                try {
                    last = Files.exists(memory()) ? Files.readString(memory()).strip() : "";
                } catch (IOException ignored) {
                    // the engine of a new project, then
                }
                studio.startEmpty(last);
            }
        }
        BlenderMineClient.overlay("render.starting");
    }

    public void off() {
        if (wanted) {
            Shaders.resume();
        }
        Studio studio = BlenderMineClient.studio();
        if (asked && studio != null) {
            JsonObject json = Message.json("mc_game");
            json.addProperty("on", false);
            studio.post(Message.of(json));
            studio.post(Message.of(Message.json("mc_water"))); // the waves are again those of the timeline
        }
        wanted = asked = announced = active = overlay = false;
        shown = null;
        aimed = null;
        texture.close();
    }

    // ---------------------------------------------------------------- for a picture

    private static final long CALM = 700_000_000L, MUTE = 10_000_000_000L, IDLE = 20_000_000_000L;

    /**
     * From now on, Blender draws its objects as this picture sees them.
     *
     * @param same nothing changed since the last picture: the image that Blender already made is right, and goes on getting
     *             better under the same number
     */
    void aim(Picture picture, boolean same) {
        aimed = picture;
        if (!same || shown == null || shown.number != aimedNumber || number != aimedNumber) {
            aimedNumber = 0;
        }
    }

    void release() {
        aimed = null;
        idleSince = System.nanoTime();
        lastMatrix = new float[16]; // the eyes of the player again
    }

    /** Blender has the world, and can draw what is asked. */
    boolean ready() {
        return asked && WorldFeed.INSTANCE.complete();
    }

    /** An image of what this picture sees has come. */
    boolean seen() {
        return aimedNumber != 0 && shown != null && shown.number == aimedNumber && texture.view() != null;
    }

    /**
     * ... and it no longer gets better. EEVEE and Workbench draw without a pause until they are done; others, as Cycles,
     * take their time between two images and say when it is over.
     */
    boolean settled() {
        if (!seen()) {
            return false;
        }
        long calm = System.nanoTime() - lastImage;
        boolean steady = content.equals("BLENDER_EEVEE") || content.equals("BLENDER_WORKBENCH");
        return calm > (steady ? CALM : doneNumber == aimedNumber ? CALM / 4 : MUTE);
    }

    /** Every tick while a picture waits, whatever is on the screen: the world may not be drawn. */
    void follow(Picture picture) {
        Studio studio = BlenderMineClient.studio();
        BlenderSession session = studio == null ? null : studio.session();
        if (session == null || aimed != picture) {
            return;
        }
        int w = picture.contentWidth(), h = picture.contentHeight();
        if (!asked) {
            ask(studio, w, h);
        } else if (w != width || h != height) {
            width = w;
            height = h;
            session.gameSize(w, h);
            aimedNumber = 0;
        }
        if (aimedNumber == 0) {
            float tangent = picture.tangent() * w / h;
            float[] matrix = picture.matrix();
            double size = WorldFeed.INSTANCE.sceneToWorld().getScale(new org.joml.Vector3d()).x;
            Matrix4f toScreen = new Matrix4f(1 / tangent, 0, 0, 0, 0, 1 / picture.tangent(), 0, 0, 0, 0, -1, -1, 0, 0, 0, 0)
                    .mul(new Matrix4f().rotation(new Quaternionf(picture.rotation).conjugate()));
            aimedNumber = ++number;
            seen[number % MEMORY] = new Seen(number, System.nanoTime(), picture.position, toScreen);
            session.view(number, matrix, 36 / (tangent * Math.max(1, (float) h / w)), (float) (0.05 / size), (float) (1500 / size), -1);
        }
        poll(session);
    }

    private void poll(BlenderSession session) {
        DesktopState.Window window = session.state().game();
        var surface = window == null ? null : session.surface(window);
        if (surface != null && texture.update(surface)) {
            Seen one = seen[Math.floorMod(surface.view(), MEMORY)];
            if (one != null && one.number == surface.view()) {
                shown = one;
                images++;
                lastImage = System.nanoTime();
                ages += (lastImage - one.time) / 1e9;
            }
        }
    }

    private void ask(Studio studio, int w, int h) {
        asked = true;
        width = w;
        height = h;
        JsonObject json = Message.json("mc_game");
        json.addProperty("on", true);
        json.addProperty("width", w);
        json.addProperty("height", h);
        studio.post(Message.of(json));
    }

    /** What Blender says about it. */
    public void receive(Message message) {
        switch (message.type()) {
            case "toggle_game" -> toggle();
            case "mc_done" -> doneNumber = message.integer("view");
            case "mc_engine" -> {
                engine = message.string("name");
                objects = message.string("id").equals("BLENDERMINE_MC");
                content = message.string("content");
                contentName = message.string("content_name");
                announced = false;
                if (wanted && objects) {
                    Shaders.resume();
                } else if (wanted) {
                    Shaders.pause();
                }
                try {
                    Files.createDirectories(memory().getParent());
                    Files.writeString(memory(), message.string("id"));
                } catch (IOException e) {
                    BlenderMine.LOG.warn("The engine is not remembered", e);
                }
            }
            case "mc_game_failed" -> {
                BlenderMine.LOG.warn("Blender cannot draw the game: {}", message.string("text"));
                off();
                BlenderMineClient.tell(true, "render.failed");
            }
            default -> {
            }
        }
    }

    /** The settings of the scene: size of the image, in percents of the window, and whose sky it has. */
    public void settings(int scale, boolean minecraftSky) {
        this.scale = scale;
        this.minecraftSky = minecraftSky;
    }

    public void tick(Minecraft mc) {
        Studio studio = BlenderMineClient.studio();
        if (aimed != null) {
            return;
        }
        if (!wanted) {
            if (asked && (studio == null || !studio.running() || System.nanoTime() - idleSince > IDLE)) {
                off(); // no picture needs Blender's objects any more
            }
            return;
        }
        if (studio == null || studio.phase() == Studio.Phase.OFF && (asked || !studio.failure().isEmpty())) {
            boolean never = !asked;
            off();
            if (never && studio != null) {
                BlenderMineClient.tell(true, studio.failure());
            }
            return;
        }
        if (studio.phase() == Studio.Phase.OFF && !studio.installing() && mc.level.getGameTime() % 200 == 0) {
            off(); // the server refused the scene
            return;
        }
        if (!studio.running()) {
            return;
        }
        int w = Math.max(160, mc.getWindow().getWidth() * scale / 100) & ~1, h = Math.max(90, mc.getWindow().getHeight() * scale / 100) & ~1;
        if (!asked) {
            ask(studio, w, h);
        } else if (w != width || h != height) {
            width = w;
            height = h;
            studio.session().gameSize(w, h);
        }
        boolean alone = objects && content.equals("MINECRAFT");
        if (alone && !announced) {
            announced = true;
            BlenderMineClient.overlay("render.objects_minecraft");
        }
        if (!alone && !active && !overlay && BlenderScreen.active() == null && !WorldFeed.INSTANCE.complete() && WorldFeed.INSTANCE.reach() > 0 && mc.level.getGameTime() % 5 == 0) {
            BlenderMineClient.overlay("render.loading", Math.round(WorldFeed.INSTANCE.progress() * 100));
        }
        if ((active || overlay) && !announced && !engine.isEmpty()) {
            announced = true;
            BlenderMineClient.overlay(objects ? "render.objects" : "render.blender", objects ? contentName : engine);
        }
    }

    // ---------------------------------------------------------------- every frame

    /** From the scene of Blender to the eyes, row by row as Blender wants it; its view has no scale. */
    public static Matrix4d view(Matrix4f rotation, Vec3 eyes) {
        Matrix4d scene = WorldFeed.INSTANCE.sceneToWorld();
        double scale = scene.getScale(new org.joml.Vector3d()).x;
        return new Matrix4d().scaling(1 / scale).mul(new Matrix4d(rotation)).translate(-eyes.x, -eyes.y, -eyes.z).mul(scene);
    }

    /** The view of this frame is known: tell Blender, and see whether it has something to show. Outside of any pass. */
    public void begin(CameraRenderState camera, Matrix4f projection, float partial) {
        active = overlay = false;
        if (Picture.now() != null) {
            overlay = Picture.now().content() && seen();
            position = camera.pos;
            return;
        }
        Studio studio = BlenderMineClient.studio();
        Minecraft mc = Minecraft.getInstance();
        if (aimed != null || !wanted || !asked || failed || studio == null || !studio.running() || camera.isPanoramicMode || mc.level == null) {
            return;
        }
        BlenderSession session = studio.session();
        position = camera.pos;
        look(studio, session, camera, partial);
        if (session.state().game() == null || objects && content.equals("MINECRAFT")) {
            return;
        }
        poll(session);
        if (shown == null || texture.view() == null || !WorldFeed.INSTANCE.complete() || camera.fogType != FogType.NONE || BlenderScreen.viewShift() != 0) {
            return;
        }
        if (objects) {
            overlay = true;
            return;
        }
        toWorld = new Matrix4f(projection).mul(camera.viewRotationMatrix).invert();
        if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
            toWorld.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2)); // the depth is read between 0 and 1
        }
        active = true;
    }

    private void look(Studio studio, BlenderSession session, CameraRenderState camera, float partial) {
        // without the bobbing of the steps, which only moves the image
        float tangent = 1 / camera.projectionMatrix.m00(), aspect = (float) width / height;
        tangent *= margin(camera.viewRotationMatrix.getNormalizedRotation(new Quaternionf()), tangent);
        float lens = 36 / (tangent * Math.max(1, 1 / aspect));
        Matrix4d view = view(camera.viewRotationMatrix, camera.pos);
        float[] matrix = new float[16];
        boolean moved = Math.abs(lens - lastLens) > 1e-3;
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                int i = row * 4 + column;
                matrix[i] = (float) view.get(column, row);
                moved |= Math.abs(matrix[i] - lastMatrix[i]) > (column == 3 ? 5e-4 : 1e-5);
            }
        }
        ClientScene scene = studio.current();
        float frame = -1;
        if (scene != null && studio.animates(scene)) {
            SceneModel.Animation animation = scene.model().animation();
            frame = (float) ((Minecraft.getInstance().level.getGameTime() + (double) partial) / 20 * animation.fps % animation.frames);
        }
        double[] water = WaterRenderer.INSTANCE.time(partial);
        long now = System.nanoTime();
        boolean flows = water != null && !java.util.Arrays.equals(water, lastWater) && (shown != null && shown.number == number || now - lastFlow > FLOW);
        if (flows) { // the waves go on: their moment, then the view
            lastFlow = now;
            lastWater = water;
            JsonObject json = Message.json("mc_water");
            json.add("grown", numbers(water));
            studio.post(Message.of(json));
        }
        if (!moved && !flows && frame == lastFrame) {
            return; // the image gets better as long as nothing moves
        }
        lastMatrix = matrix;
        lastLens = lens;
        lastFrame = frame;
        double size = WorldFeed.INSTANCE.sceneToWorld().getScale(new org.joml.Vector3d()).x;
        float vertical = tangent / aspect;
        Matrix4f toScreen = new Matrix4f(1 / tangent, 0, 0, 0, 0, 1 / vertical, 0, 0, 0, 0, -1, -1, 0, 0, 0, 0).mul(camera.viewRotationMatrix);
        number++;
        seen[number % MEMORY] = new Seen(number, System.nanoTime(), camera.pos, toScreen);
        session.view(number, matrix, lens, (float) (0.05 / size), (float) (1500 / size), frame);
    }

    private static final long FLOW = 250_000_000L;
    private long lastFlow;
    private double[] lastWater;

    private static JsonArray numbers(double[] values) {
        JsonArray array = new JsonArray();
        for (double value : values) {
            array.add(value);
        }
        return array;
    }

    private float margin(Quaternionf turn, float tangent) {
        long now = System.nanoTime();
        float seconds = Math.max(1e-3F, (now - lastLook) / 1e9F), angle = turn.difference(lastTurn, new Quaternionf()).angle();
        lastLook = now;
        lastTurn.set(turn);
        float speed = Math.min(angle, 2 * (float) Math.PI - angle) / seconds;
        float needed = (float) Math.tan(Math.min(1.4, Math.atan(tangent) + speed * LATENCY)) / tangent;
        int step = needed > MARGINS[1] ? 2 : needed > MARGINS[0] ? 1 : 0;
        if (step >= margin) {
            margin = step;
            calmSince = now;
        } else if (now - calmSince > 400_000_000L) {
            margin = step;
        }
        return MARGINS[margin];
    }

    public void terrain(ChunkSectionsToRender terrain) {
        this.terrain = terrain;
    }

    /** Draws the world of Blender. Before the main pass, whose terrain is then left out. */
    public void compose(GpuSampler chunkSampler, GpuTextureView atlas) {
        if (!active || terrain == null) {
            return;
        }
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try {
            if (depth == null || depth.width != main.width || depth.height != main.height) {
                if (depth != null) {
                    depth.destroyBuffers();
                }
                depth = new TextureTarget("Blenmine depth", main.width, main.height, null, GpuFormat.D32_FLOAT);
            }
            // how far everything that Blender draws is, and what is too far for Blender
            pass(main, "Blender world: solid", pass -> {
                terrain.renderGroup(ChunkSectionLayerGroup.OPAQUE, pass, chunkSampler, atlas, false);
                SceneRenderer.INSTANCE.drawReplaced(pass);
            });
            depth.copyDepthFrom(main);
            pass(main, "Blender world: water", pass -> {
                terrain.renderGroup(ChunkSectionLayerGroup.TRANSLUCENT, pass, chunkSampler, atlas, false);
                WaterRenderer.INSTANCE.drawPlace(pass);
            });
            Matrix4f toScreen = toScreen();
            float reach = WorldFeed.INSTANCE.reach();
            GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(toWorld, new Vector4f(reach - 10, reach - 2, 0, 0), WorldFeed.INSTANCE.skyColor(), toScreen);
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender world", main.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(COMPOSE));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", uniforms);
                pass.setUniform("Sampler0", texture.view(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                pass.setUniform("Sampler1", main.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                pass.draw(3, 1, 0, 0);
            }
            // what swims is drawn later, and must not be hidden by the surface
            main.copyDepthFrom(depth);
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The world of Blender cannot be shown", e);
            failed = true;
        }
    }

    /** From a place around the eyes of now to the image of Blender. */
    private Matrix4f toScreen() {
        Vec3 moved = position.subtract(shown.position);
        return new Matrix4f(shown.toScreen).translate((float) moved.x, (float) moved.y, (float) moved.z);
    }

    /** With MC Renderer, the scene whose objects take their colours from the image of Blender; or null. */
    public ClientScene overlaid() {
        return overlay ? BlenderMineClient.studio().current() : null;
    }

    GpuTextureView image() {
        return texture.view();
    }

    GpuBufferSlice imageView() {
        if (imageView == null) {
            imageView = new ProjectionMatrixBuffer("Blenmine image");
        }
        return imageView.getBuffer(toScreen());
    }

    private static void pass(RenderTarget target, String name, java.util.function.Consumer<RenderPass> draw) {
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> name, target.getColorTextureView(), Optional.empty(),
                target.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            draw.accept(pass);
        }
    }

    /** Minecraft does not draw its sky: Blender has it. The sun, the moon and the stars are added to it. */
    public boolean hidesSky() {
        return active;
    }

    public boolean hidesSun() {
        return active && !minecraftSky;
    }

    /** The scene whose objects are in the image of Blender, or null. */
    public ClientScene replaced() {
        return active ? BlenderMineClient.studio().current() : null;
    }
}
