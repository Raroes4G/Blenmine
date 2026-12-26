package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.client.bridge.WorldFeed;
import blendermine.client.mixin.GameRendererAccessor;
import blendermine.client.screen.BlenderScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/**
 * A render of Blender with MC Renderer: the game, with its shader pack, seen by a camera of the scene. The same means as
 * the panoramas of Minecraft: the world is drawn once more, and copied. What a 3D view of Blender shows live is drawn at
 * the size of the game, with a wider lens, and cut out: to resize the target empties what shader packs remember, and the
 * next frame of the game is black. A picture larger than the game has to.
 *
 * <p>When an engine of Blender draws the objects, its hidden window is first asked for them from this place: the picture
 * waits for it, then has its colours on the objects, as in the game ({@link GameView}).
 */
public final class Picture {
    private static final int MAX = 8192;
    /** How long a shader pack that has forgotten everything needs to get used to the light, in nanoseconds. */
    private static final long SETTLE = 1_500_000_000L;
    /**
     * A shader pack moves its exposure by a little at each image. The images of a 3D view are few: several are drawn for each
     * at first, until there were enough of them.
     */
    private static final int USED = 200, AT_ONCE = 5;
    private static int used;
    private static long lastTaken;
    /** The view being drawn, or null. */
    private static Picture now;
    /** What a 3D view wants while Blender is hidden: it can wait until someone looks at it. */
    private static Message waiting;
    /** Waits for the blocks, so many ticks. */
    private static Message unfinished;
    private static int finished;
    private static final int SECTIONS = 6;
    /** Waits for the objects from Blender. */
    private static Picture pending;
    private static Message pendingMessage;
    private static long since, readySince;
    /** How long a render waits for the world to come to Blender, and for its engine to be done, in nanoseconds. */
    private static final long WORLD = 60_000_000_000L, ENGINE = 600_000_000_000L, VIEW = 1_500_000_000L;
    /** The image of Blender is a little wider than the picture: its edges are not used. */
    private static final float ROOM = 1.08F;
    /** How many, for the tests. */
    public static int taken;

    public final Vec3 position;
    public final Quaternionf rotation;
    /** Vertical, in degrees. */
    public final float fov;
    /** Of the timeline of Blender. */
    public final float frame;
    /** How many of them go by in a second. */
    public final float fps;
    private final int width, height, request;
    /** Of what is drawn around it. */
    private final int fullWidth, fullHeight;
    private final float tangent;
    private final float[] matrix = new float[16];
    private boolean content;

    private Picture(Message message, SceneEntry entry, Window window) {
        JsonArray m = message.json.getAsJsonArray("matrix");
        double[] v = new double[16];
        for (int i = 0; i < 16; i++) {
            v[i] = m.get(i).getAsDouble();
            matrix[i] = (float) v[i];
        }
        // from the scene to the eyes, row by row; the other way round, in the world
        Matrix4d toEyes = new Matrix4d(v[0], v[4], v[8], v[12], v[1], v[5], v[9], v[13], v[2], v[6], v[10], v[14], v[3], v[7], v[11], v[15]);
        Matrix4d toWorld = WorldFeed.sceneToWorld(entry).mul(toEyes.invert(), new Matrix4d());
        Vector3d at = toWorld.getTranslation(new Vector3d());
        position = new Vec3(at.x, at.y, at.z);
        rotation = toWorld.getNormalizedRotation(new Quaternionf());
        frame = message.number("frame", 0);
        fps = Math.max(0.01F, message.number("fps", 24));
        width = Math.clamp(message.integer("width"), 1, MAX);
        height = Math.clamp(message.integer("height"), 1, MAX);
        request = message.integer("request");
        boolean inside = message.flag("live") && width <= window.getWidth() && height <= window.getHeight();
        fullWidth = inside ? window.getWidth() : width;
        fullHeight = inside ? window.getHeight() : height;
        tangent = (float) message.real("tangent");
        content = !message.string("content").isEmpty();
        fov = (float) Math.toDegrees(2 * Math.atan(message.real("tangent") * fullHeight / height));
    }

    public static Picture now() {
        return now;
    }

    /** Of a film: the time that the scenes show, in ticks; or NaN. */
    private double clock = Double.NaN;

    private Picture(blendermine.client.Cutscenes.Shot shot, int width, int height, double clock) {
        position = shot.position();
        rotation = new Quaternionf(shot.rotation());
        fov = shot.fov();
        frame = 0;
        fps = 24;
        this.width = fullWidth = width;
        this.height = fullHeight = height;
        request = 0;
        tangent = (float) Math.tan(Math.toRadians(fov) / 2);
        this.clock = clock;
    }

    /** The picture is one of a film of the game. */
    public boolean film() {
        return !Double.isNaN(clock);
    }

    /** The time of the world, in ticks: in a film, that of the film. */
    public static double clock(ClientLevelTime level, float partial) {
        return now != null && now.film() ? now.clock : level.now() + (double) partial;
    }

    /** What the time of the world is, for who has no film. */
    public interface ClientLevelTime {
        long now();
    }

    /** Several pictures, one after the other, of a size of their own: the target is made as large once. */
    public static final class Reel implements AutoCloseable {
        private final Minecraft mc = Minecraft.getInstance();
        private final Window window = mc.getWindow();
        private final RenderTarget target = mc.gameRenderer.mainRenderTarget();
        private final int oldWidth = window.getWidth(), oldHeight = window.getHeight(), width, height;

        private Reel(int width, int height) {
            this.width = width;
            this.height = height;
            if (width != oldWidth || height != oldHeight) {
                window.setWidth(width);
                window.setHeight(height);
                target.resize(width, height);
            }
            mc.gameRenderer.setRenderBlockOutline(false);
        }

        /** @param times how often it is drawn: a shader pack has to get used to it */
        public void take(blendermine.client.Cutscenes.Shot shot, double clock, int times, java.util.function.Consumer<NativeImage> then) {
            now = new Picture(shot, width, height, clock);
            taken++;
            try {
                for (int i = 0; i < times; i++) {
                    mc.gameRenderer.update(DeltaTracker.ONE);
                    mc.gameRenderer.extract(DeltaTracker.ONE, true);
                    ((GameRendererAccessor) mc.gameRenderer).blendermine$globals().update(width, height, mc.options.glintStrength().get(), (long) clock, 1, 0, now.position, false);
                    mc.gameRenderer.renderLevel();
                }
                Screenshot.takeScreenshot(target, then);
            } finally {
                now = null;
            }
        }

        @Override
        public void close() {
            now = null;
            mc.gameRenderer.setRenderBlockOutline(true);
            if (width != oldWidth || height != oldHeight) {
                window.setWidth(oldWidth);
                window.setHeight(oldHeight);
                target.resize(oldWidth, oldHeight);
                used = 0;
            }
        }
    }

    /** A shader pack draws the world. */
    public static boolean shaders() {
        return Shaders.active();
    }

    public static Reel reel(int width, int height) {
        return new Reel(width, height);
    }

    /** One is being made. */
    public static boolean busy() {
        return now != null || pending != null || unfinished != null;
    }

    /** Its objects are drawn by an engine of Blender. */
    boolean content() {
        return content;
    }

    int contentWidth() {
        return Math.clamp(Math.round(width * ROOM), 160, MAX) & ~1;
    }

    int contentHeight() {
        return Math.clamp(Math.round(height * ROOM), 90, MAX) & ~1;
    }

    /** Of half of the height of the image of Blender. */
    float tangent() {
        return tangent * contentHeight() / height;
    }

    /** From the scene to the eyes, row by row. */
    float[] matrix() {
        return matrix;
    }

    /** The objects from Blender, then the picture. */
    private static void await() {
        GameView view = GameView.INSTANCE;
        Studio studio = BlenderMineClient.studio();
        long time = System.nanoTime();
        boolean live = pendingMessage.flag("live");
        if (studio == null || !studio.running()) {
            pending = null;
            view.release();
            return;
        }
        view.follow(pending);
        if (!view.ready()) {
            readySince = time;
        }
        boolean late = !view.ready() ? time - since > (live ? 0 : WORLD) : time - readySince > (live ? VIEW : ENGINE);
        if (live ? view.seen() && view.ready() : view.settled() && view.ready()) {
            draw(pendingMessage, pending, !view.settled());
        } else if (late) {
            pending.content = view.seen();
            draw(pendingMessage, pending, true);
        } else {
            return;
        }
        pending = null;
        view.release();
    }

    /** Every tick: Blender may be back on the screen. */
    public static void tick() {
        if (unfinished != null) {
            ClientWrecks.INSTANCE.hold();
        }
        if (unfinished != null && --finished <= 0) {
            Message message = unfinished;
            unfinished = null;
            take(message);
        }
        if (pending != null) {
            await();
        }
        if (waiting != null && BlenderScreen.active() != null) {
            Message message = waiting;
            waiting = null;
            take(message);
        }
    }

    /** Blender asks. Not while a frame is being drawn. */
    public static void take(Message message) {
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        ClientScene scene = studio.current();
        if (mc.level == null || mc.player == null || scene == null) {
            answer(studio, message.integer("request"), new byte[0]);
            return;
        }
        if (message.flag("live") && BlenderScreen.active() == null) {
            if (waiting != null) {
                answer(studio, waiting.integer("request"), new byte[0]);
            }
            waiting = message;
            return;
        }
        Picture picture = new Picture(message, scene.entry(), mc.getWindow());
        boolean live = message.flag("live");
        if (!live && !message.json.has("since")) {
            message.json.addProperty("since", System.nanoTime());
        }
        boolean waits = !live && !WaterRenderer.settled() && System.nanoTime() - message.json.get("since").getAsLong() < WORLD;
        boolean other = !waits && ClientWrecks.INSTANCE.picture(WaterRenderer.pictured(studio, mc.level, picture, mc.level.getGameTime())) > 0;
        if (other) {
            message.json.addProperty("blocks", true);
        }
        if (waits || other && !live) {
            if (unfinished != null) {
                answer(studio, unfinished.integer("request"), new byte[0]);
            }
            unfinished = message; // what waves have broken at this frame: Minecraft has to build its sections again
            finished = waits ? 1 : SECTIONS;
            return;
        }
        if (pending != null) {
            if (message.flag("live") && !pendingMessage.flag("live")) {
                answer(studio, picture.request, new byte[0]); // a render goes first
                return;
            }
            answer(studio, pending.request, new byte[0]);
            pending = null;
        }
        if (picture.content) {
            pending = picture;
            pendingMessage = message;
            since = readySince = System.nanoTime();
            GameView.INSTANCE.aim(picture, message.flag("same"));
            await();
            return;
        }
        draw(message, picture, false);
    }

    private static void draw(Message message, Picture picture, boolean again) {
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        Window window = mc.getWindow();
        if (!message.string("recording").isEmpty()) {
            blendermine.client.Replay.show(message.string("recording"), picture.frame, message.number("fps", 24), message.number("recording_start", 1), picture.position);
        }
        RenderTarget target = mc.gameRenderer.mainRenderTarget();
        int oldWidth = window.getWidth(), oldHeight = window.getHeight();
        boolean resize = picture.fullWidth != oldWidth || picture.fullHeight != oldHeight;
        now = picture;
        taken++;
        try {
            if (resize) {
                window.setWidth(picture.fullWidth);
                window.setHeight(picture.fullHeight);
                target.resize(picture.fullWidth, picture.fullHeight);
            }
            mc.gameRenderer.setRenderBlockOutline(false);
            boolean shaders = Shaders.active();
            long begin = System.nanoTime(), until = shaders && !message.flag("live") ? begin + SETTLE : 0;
            if (begin - lastTaken > 3_000_000_000L) {
                used = 0; // the game, or nothing, was drawn meanwhile
            }
            int first = message.flag("fast") ? 1 : 0, last = shaders && used < USED ? first + AT_ONCE : 2;
            for (int i = first; i < last || System.nanoTime() < until; i++) { // what this view needs is only known after the first
                used++;
                mc.gameRenderer.update(DeltaTracker.ONE);
                mc.gameRenderer.extract(DeltaTracker.ONE, true);
                // the blocks are placed around the eyes that are written here, once per frame of the game
                ((GameRendererAccessor) mc.gameRenderer).blendermine$globals().update(picture.fullWidth, picture.fullHeight, mc.options.glintStrength().get(),
                        mc.level.getGameTime(), 1, 0, picture.position, false);
                mc.gameRenderer.renderLevel();
            }
            for (int i = 0, calm = 0; message.flag("blocks") && i < 400 && calm < 20; i++) { // Minecraft builds its sections again while it draws
                calm = mc.levelRenderer.hasRenderedAllSections() ? calm + 1 : 0;
                Thread.sleep(10);
                mc.gameRenderer.update(DeltaTracker.ONE);
                mc.gameRenderer.extract(DeltaTracker.ONE, true);
                ((GameRendererAccessor) mc.gameRenderer).blendermine$globals().update(picture.fullWidth, picture.fullHeight, mc.options.glintStrength().get(),
                        mc.level.getGameTime(), 1, 0, picture.position, false);
                mc.gameRenderer.renderLevel();
            }
            lastTaken = System.nanoTime();
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    answer(studio, picture.request, picture.pixels(image), again, again || Shaders.active());
                }
            });
        } catch (RuntimeException | InterruptedException e) {
            BlenderMine.LOG.error("The picture for Blender cannot be taken", e);
            answer(studio, picture.request, new byte[0]);
        } finally {
            now = null;
            mc.gameRenderer.setRenderBlockOutline(true);
            if (resize) {
                window.setWidth(oldWidth);
                window.setHeight(oldHeight);
                target.resize(oldWidth, oldHeight);
                used = 0; // the shader pack starts again from nothing
            }
        }
    }

    /** RGBA8, bottom row first: the middle of the image. */
    private byte[] pixels(NativeImage image) {
        int left = (image.getWidth() - width) / 2, bottom = (image.getHeight() + height) / 2 - 1;
        byte[] out = new byte[width * height * 4];
        for (int y = 0, i = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getPixel(left + x, bottom - y);
                out[i++] = (byte) (argb >> 16);
                out[i++] = (byte) (argb >> 8);
                out[i++] = (byte) argb;
                out[i++] = (byte) 255;
            }
        }
        return out;
    }

    private static void answer(Studio studio, int request, byte[] pixels) {
        answer(studio, request, pixels, false, Shaders.active());
    }

    private static void answer(Studio studio, int request, byte[] pixels, boolean refining, boolean again) {
        JsonObject json = Message.json("mc_picture");
        json.addProperty("request", request);
        json.addProperty("refining", refining); // the engine of the objects
        json.addProperty("again", again); // it gets better: shader packs and engines build on the images before
        studio.post(Message.of(json, pixels));
    }
}
