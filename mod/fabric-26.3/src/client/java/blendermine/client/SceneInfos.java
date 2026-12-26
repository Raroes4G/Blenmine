package blendermine.client;

import blendermine.BlenderMine;
import blendermine.client.render.SceneRenderer;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.scene.Portrait;
import blendermine.core.scene.SceneModel;
import blendermine.core.scene.Weight;
import com.mojang.blaze3d.platform.NativeImage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/** What the menu of the scenes tells of each: its portrait, how heavy it is, and how long the game takes to draw it. */
public final class SceneInfos {
    public static final int WIDTH = 192, HEIGHT = 120;

    /** @param cost milliseconds that it adds to a frame; NaN before it is measured */
    public static final class Info {
        public Identifier portrait;
        /** How much of its portrait is not empty, from 0 to 1. */
        public double painted;
        public Weight weight;
        public double cost = Double.NaN;
        /** Frames per second without it, and with it. */
        public double without, with;
        private int revision = -1, changes = -1;
        private boolean asked;
    }

    private static final Map<String, Info> infos = new HashMap<>();
    private static final ExecutorService painter = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Blenmine portraits");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private static int count;

    private SceneInfos() {}

    public static Info of(String id) {
        return infos.computeIfAbsent(id, key -> new Info());
    }

    /** While the menu is open, each tick: one scene after the other, what is not known yet. */
    public static void look(Studio studio) {
        for (ClientScene scene : studio.scenes()) {
            Info info = of(scene.entry().id());
            int changes = scene.model() == null ? -1 : scene.model().changes();
            if (info.revision == scene.entry().revision() && (scene.model() == null || info.changes == changes || scene.live())) {
                continue;
            }
            if (scene.model() != null) {
                info.asked = false;
                info.revision = scene.entry().revision();
                info.changes = changes;
                read(scene.entry().id(), scene.model());
                return;
            }
            if (!info.asked && scene.entry().revision() > 0) {
                info.asked = true;
                int revision = scene.entry().revision();
                studio.peek(scene.entry().id(), model -> {
                    info.asked = false;
                    info.revision = revision;
                    if (model != null) {
                        read(scene.entry().id(), model);
                    }
                });
                return;
            }
        }
    }

    private static void read(String id, SceneModel model) {
        Info info = of(id);
        info.weight = Weight.of(model);
        Portrait portrait = Portrait.of(model);
        painter.execute(() -> {
            int[] pixels;
            try {
                pixels = portrait.draw(WIDTH, HEIGHT);
            } catch (RuntimeException e) {
                BlenderMine.LOG.warn("The portrait of a scene cannot be drawn", e);
                return;
            }
            Minecraft.getInstance().execute(() -> {
                NativeImage image = new NativeImage(WIDTH, HEIGHT, false);
                for (int i = 0; i < pixels.length; i++) {
                    image.setPixel(i % WIDTH, i / WIDTH, pixels[i]);
                }
                info.painted = java.util.Arrays.stream(pixels).filter(p -> p != 0).count() / (double) pixels.length;
                Identifier old = info.portrait, now = BlenderMine.id("portrait/" + id + "_" + ++count);
                Minecraft.getInstance().getTextureManager().register(now, new DynamicTexture(() -> "Portrait of a Blender scene", image));
                info.portrait = now;
                if (old != null) {
                    Minecraft.getInstance().getTextureManager().release(old);
                }
            });
        });
    }

    static void clear() {
        stop();
        infos.values().forEach(info -> {
            if (info.portrait != null) {
                Minecraft.getInstance().getTextureManager().release(info.portrait);
            }
        });
        infos.clear();
    }

    // ---------------------------------------------------------------- how long it takes to draw

    /** Frames that are not counted after a change, and those that are; with and without the scene, so many times. */
    private static final int REST = 4, COUNTED = 14, TURNS = 6;

    private static final Deque<String> waiting = new ArrayDeque<>();
    private static String now;
    private static int turn, frame;
    private static long before;
    private static final List<Double> times = new ArrayList<>();
    private static final List<Double> with = new ArrayList<>(), without = new ArrayList<>();
    private static int limit;
    private static boolean sync, freed;

    /** From where the player is and looks: these scenes, one after the other. */
    public static void measure(List<String> ids) {
        if (!measuring()) {
            waiting.addAll(ids);
            next();
        }
    }

    public static boolean measuring() {
        return now != null;
    }

    public static String measured() {
        return now;
    }

    /** From 0 to 1, of the one that is measured. */
    public static float progress() {
        return (turn + (float) frame / (REST + COUNTED)) / (2 * TURNS);
    }

    private static void next() {
        Minecraft mc = Minecraft.getInstance();
        now = waiting.poll();
        turn = frame = 0;
        with.clear();
        without.clear();
        times.clear();
        if (now != null && !freed) { // the screen must not be what one waits for
            freed = true;
            limit = mc.options.framerateLimit().get();
            sync = mc.options.enableVsync().get();
            mc.options.enableVsync().set(false);
            mc.options.framerateLimit().set(260);
        } else if (now == null) {
            stop();
        }
        SceneRenderer.without = null;
    }

    public static void stop() {
        waiting.clear();
        now = null;
        SceneRenderer.without = null;
        if (freed) {
            freed = false;
            Minecraft mc = Minecraft.getInstance();
            mc.options.enableVsync().set(sync);
            mc.options.framerateLimit().set(limit);
        }
    }

    private static double middle(List<Double> values) {
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(null);
        return sorted.isEmpty() ? 0 : sorted.get(sorted.size() / 2);
    }

    /** After each frame. */
    public static void frame() {
        if (now == null) {
            return;
        }
        long time = System.nanoTime();
        if (frame > REST) {
            times.add((time - before) / 1e6);
        }
        before = time;
        if (++frame <= REST + COUNTED) {
            return;
        }
        (turn % 2 == 0 ? with : without).add(middle(times));
        times.clear();
        frame = 0;
        turn++;
        SceneRenderer.without = turn % 2 == 1 ? now : null;
        if (turn == 2 * TURNS) {
            Info info = of(now);
            double a = middle(with), b = middle(without);
            info.cost = Math.max(0, a - b);
            info.with = 1000 / Math.max(a, 0.1);
            info.without = 1000 / Math.max(Math.min(a, b), 0.1);
            next();
        }
    }
}
