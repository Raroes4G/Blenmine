package blendermine.client;

import blendermine.BlenderMine;
import blendermine.client.render.Picture;

import blendermine.core.client.Film;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * A take (F4) cut in the game: which camera sees it at each moment, how fast it goes, and a video at the end, that Blender
 * writes behind. The take itself is not changed; the cuts are kept next to it.
 */
public final class Montage {
    /** From a moment of the take on, in seconds. camera: film, follow, front, orbit, cam:2, or glide:2 (from it to the next one). */
    public static final class Cut {
        public double from, speed = 1;
        public String camera = "film";
        public boolean aim;

        Cut(double from) {
            this.from = from;
        }
    }

    /** A camera put in the world. */
    record Placed(String dimension, double x, double y, double z, float yaw, float pitch, float fov) {}

    public static final int[][] SIZES = {{1280, 720}, {1920, 1080}, {2560, 1440}, {3840, 2160}, {1080, 1920}};
    public static final int[] RATES = {24, 30, 60};
    public static final double[] SPEEDS = {0.1, 0.25, 0.5, 0.75, 1, 1.5, 2, 4};

    public final String take;
    private final JsonObject data;
    public final List<Cut> cuts = new ArrayList<>();
    public int size = 1, rate = 1;
    private int filmed = -2;

    /** What is shown in the world now, or null; and at what moment. */
    private static Montage shown;
    private static double moment;

    private Montage(String take, JsonObject data) {
        this.take = take;
        this.data = data;
        cuts.add(new Cut(0));
    }

    // ---------------------------------------------------------------- what is kept

    static List<String> takes() {
        try (Stream<Path> files = Files.list(Recorder.folder())) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json.gz")).map(n -> n.substring(0, n.length() - 8)).sorted(Comparator.reverseOrder()).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** The take that comes after this one, the last one first; null without any. */
    public static Montage open(String after, int step) {
        List<String> all = takes();
        if (all.isEmpty()) {
            return null;
        }
        String name = after == null ? all.getFirst() : all.get(Math.floorMod(all.indexOf(after) + step, all.size()));
        try {
            Montage made = new Montage(name, Recorder.read(name));
            Path file = Recorder.folder().resolve(name + ".montage.json");
            if (Files.exists(file)) {
                JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                made.size = Math.clamp(json.get("size").getAsInt(), 0, SIZES.length - 1);
                made.rate = Math.clamp(json.get("rate").getAsInt(), 0, RATES.length - 1);
                made.cuts.clear();
                for (JsonElement e : json.getAsJsonArray("cuts")) {
                    JsonObject one = e.getAsJsonObject();
                    Cut cut = new Cut(one.get("from").getAsDouble());
                    cut.speed = Math.clamp(one.get("speed").getAsDouble(), 0.02, 50);
                    cut.camera = one.get("camera").getAsString();
                    cut.aim = one.get("aim").getAsBoolean();
                    made.cuts.add(cut);
                }
                if (made.cuts.isEmpty() || made.cuts.getFirst().from > 0) {
                    made.cuts.addFirst(new Cut(0));
                }
            }
            return made;
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The take {} cannot be cut", name, e);
            return null;
        }
    }

    public void keep() {
        JsonObject json = new JsonObject();
        json.addProperty("size", size);
        json.addProperty("rate", rate);
        JsonArray list = new JsonArray();
        for (Cut cut : cuts) {
            JsonObject one = new JsonObject();
            one.addProperty("from", cut.from);
            one.addProperty("speed", cut.speed);
            one.addProperty("camera", cut.camera);
            one.addProperty("aim", cut.aim);
            list.add(one);
        }
        json.add("cuts", list);
        try {
            Files.writeString(Recorder.folder().resolve(take + ".montage.json"), json.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("The cuts of {} are not kept", take, e);
        }
    }

    private static List<Placed> cameras;

    /** Those put in this dimension. */
    static List<Placed> cameras() {
        if (cameras == null) {
            cameras = new ArrayList<>();
            Path file = Recorder.folder().resolve("cameras.json");
            try {
                if (Files.exists(file)) {
                    for (JsonElement e : JsonParser.parseString(Files.readString(file)).getAsJsonArray()) {
                        JsonArray a = e.getAsJsonArray();
                        cameras.add(new Placed(a.get(0).getAsString(), a.get(1).getAsDouble(), a.get(2).getAsDouble(), a.get(3).getAsDouble(), a.get(4).getAsFloat(), a.get(5).getAsFloat(), a.get(6).getAsFloat()));
                    }
                }
            } catch (IOException | RuntimeException e) {
                BlenderMine.LOG.warn("The cameras of the takes are forgotten", e);
            }
        }
        Minecraft mc = Minecraft.getInstance();
        String here = mc.level == null ? "" : mc.level.dimension().identifier().toString();
        return cameras.stream().filter(c -> c.dimension.equals(here)).toList();
    }

    /** A camera where the player looks from; sneaking, the nearest one goes away. */
    public static void place(Minecraft mc, boolean remove) {
        var eye = mc.gameRenderer.mainCamera();
        List<Placed> here = cameras();
        if (remove) {
            here.stream().min(Comparator.comparingDouble(c -> eye.position().distanceToSqr(c.x, c.y, c.z))).ifPresent(near -> {
                BlenderMineClient.tell(false, "montage.camera_gone", here.indexOf(near) + 1);
                cameras.remove(near);
            });
        } else {
            Vec3 at = eye.position();
            cameras.add(new Placed(mc.level.dimension().identifier().toString(), at.x, at.y, at.z, eye.yRot(), eye.xRot(), mc.options.fov().get()));
            BlenderMineClient.tell(false, "montage.camera_put", cameras().size());
        }
        JsonArray list = new JsonArray();
        for (Placed c : cameras) {
            JsonArray one = new JsonArray();
            one.add(c.dimension);
            for (double v : new double[] {c.x, c.y, c.z, c.yaw, c.pitch, c.fov}) {
                one.add(v);
            }
            list.add(one);
        }
        try {
            Files.createDirectories(Recorder.folder());
            Files.writeString(Recorder.folder().resolve("cameras.json"), list.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("The cameras of the takes are not kept", e);
        }
    }

    // ---------------------------------------------------------------- the cuts

    /** In seconds. */
    public double length() {
        return Math.max(0.05, (data.get("ticks").getAsInt() - 1) / 20.0);
    }

    public boolean here() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && data.get("dimension").getAsString().equals(mc.level.dimension().identifier().toString());
    }

    public int at(double seconds) {
        int found = 0;
        for (int i = 0; i < cuts.size(); i++) {
            found = cuts.get(i).from <= seconds + 1e-6 ? i : found;
        }
        return found;
    }

    public double end(int cut) {
        return cut + 1 < cuts.size() ? cuts.get(cut + 1).from : length();
    }

    /** Another camera from here on. */
    public void cut(double seconds) {
        int now = at(seconds);
        if (seconds - cuts.get(now).from < 0.05 || end(now) - seconds < 0.05) {
            return;
        }
        Cut made = new Cut(seconds);
        made.speed = cuts.get(now).speed;
        made.camera = cuts.get(now).camera;
        made.aim = cuts.get(now).aim;
        cuts.add(now + 1, made);
    }

    /** The cut goes with the one before. */
    public void join(int cut) {
        if (cut > 0) {
            cuts.remove(cut);
        }
    }

    public List<String> kinds() {
        List<String> out = new ArrayList<>(List.of("film"));
        if (track() >= 0) {
            out.addAll(List.of("follow", "front", "orbit"));
        }
        int many = cameras().size();
        for (int i = 0; i < many; i++) {
            out.add("cam:" + (i + 1));
        }
        for (int i = 0; i + 1 < many; i++) {
            out.add("glide:" + (i + 1));
        }
        return out;
    }

    /** How long the video is, in seconds. */
    public double lasts() {
        double sum = 0;
        for (int i = 0; i < cuts.size(); i++) {
            sum += (end(i) - cuts.get(i).from) / cuts.get(i).speed;
        }
        return sum;
    }

    /** The moments of the take, one for each picture of the video. */
    List<Double> pictures() {
        List<Double> out = new ArrayList<>();
        double step = 1.0 / RATES[rate], at = 0;
        for (int i = 0; i < cuts.size(); i++) {
            Cut cut = cuts.get(i);
            double lasts = (end(i) - cut.from) / cut.speed;
            for (; at < lasts - 1e-9; at += step) {
                out.add(cut.from + at * cut.speed);
            }
            at -= lasts;
        }
        return out;
    }

    // ---------------------------------------------------------------- what the cameras see

    /** Who is filmed: the player whose view it was, or the first player, or whoever is there the longest. */
    private int track() {
        if (filmed == -2) {
            filmed = -1;
            JsonArray all = data.getAsJsonArray("entities");
            String eyes = data.has("camera_entity") ? data.get("camera_entity").getAsString() : "";
            for (int i = 0; i < all.size(); i++) {
                JsonObject one = all.get(i).getAsJsonObject();
                if (one.get("uuid").getAsString().equals(eyes)) {
                    filmed = i;
                    break;
                }
                if (filmed < 0 && (one.get("player").getAsBoolean() || i == 0)) {
                    filmed = i;
                }
            }
        }
        return filmed;
    }

    private static double lerp(JsonArray a, JsonArray b, int i, double t) {
        return a.get(i).getAsDouble() + (b.get(i).getAsDouble() - a.get(i).getAsDouble()) * t;
    }

    private static double turn(JsonArray a, JsonArray b, int i, double t) {
        double from = a.get(i).getAsDouble();
        return from + net.minecraft.util.Mth.wrapDegrees(b.get(i).getAsDouble() - from) * t;
    }

    /** x, y, z, and where the body looks; or null. */
    private double[] who(double seconds) {
        if (track() < 0) {
            return null;
        }
        JsonObject one = data.getAsJsonArray("entities").get(track()).getAsJsonObject();
        JsonArray steps = one.getAsJsonArray("steps");
        double at = Math.clamp(seconds * 20 - one.get("first").getAsInt(), 0, steps.size() - 1);
        int a = (int) at, b = Math.min(a + 1, steps.size() - 1);
        if (!steps.get(a).isJsonArray()) {
            return null;
        }
        JsonArray from = steps.get(a).getAsJsonArray(), to = steps.get(b).isJsonArray() ? steps.get(b).getAsJsonArray() : from;
        double t = at - a;
        return new double[] {lerp(from, to, 0, t), lerp(from, to, 1, t), lerp(from, to, 2, t), turn(from, to, 6, t)};
    }

    /** The body turns fast, a camera behind it does not. */
    private double heading(double seconds) {
        double x = 0, z = 0;
        for (int i = -5; i <= 5; i++) {
            double[] who = who(Math.clamp(seconds + i * 0.12, 0, length()));
            if (who != null) {
                x += -Math.sin(Math.toRadians(who[3]));
                z += Math.cos(Math.toRadians(who[3]));
            }
        }
        return Math.toDegrees(Math.atan2(-x, z));
    }

    private static Quaternionf look(double yaw, double pitch) {
        return new Quaternionf().rotationYXZ((float) Math.PI - (float) Math.toRadians(yaw), (float) -Math.toRadians(pitch), 0);
    }

    private static Quaternionf look(Vec3 from, Vec3 to) {
        Vec3 d = to.subtract(from);
        return look(Math.toDegrees(Math.atan2(-d.x, d.z)), Math.toDegrees(-Math.atan2(d.y, Math.max(1e-4, d.horizontalDistance()))));
    }

    /** Not behind a wall. */
    private static Vec3 clear(Vec3 from, Vec3 to) {
        var level = Minecraft.getInstance().level;
        var hit = level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
        return hit.getType() == HitResult.Type.MISS ? to : hit.getLocation().add(from.subtract(to).normalize().scale(0.25));
    }

    private static Vec3 around(String kind, Cut cut, double seconds, Vec3 head, double heading, double beside) {
        double yaw = Math.toRadians((kind.equals("orbit") ? (seconds - cut.from) * 25 + 30 : heading + (kind.equals("front") ? 180 : 0)) + beside);
        double away = kind.equals("follow") ? 4.2 : kind.equals("front") ? 3.2 : 5;
        return clear(head, head.add(Math.sin(yaw) * away, kind.equals("front") ? 0.1 : 1.1, -Math.cos(yaw) * away));
    }

    private Vec3 around(String kind, Cut cut, double seconds, Vec3 head, double beside) {
        return around(kind, cut, seconds, head, kind.equals("orbit") ? 0 : heading(seconds), beside);
    }

    /** By how much a camera that goes with someone turns around them, for the whole of its cut: where the walls leave it the most room. */
    private final java.util.Map<String, Double> turned = new java.util.HashMap<>();

    private double beside(int index) {
        Cut cut = cuts.get(index);
        double end = end(index);
        if (turned.size() > 200) {
            turned.clear();
        }
        return turned.computeIfAbsent(cut.camera + cut.from + "|" + end, k -> {
            double best = 0, most = -1;
            for (double beside : new double[] {0, 35, -35, 70, -70, 110, -110, 150, -150}) {
                double least = Double.MAX_VALUE;
                for (int i = 0; i <= 8; i++) {
                    double at = cut.from + (end - cut.from) * i / 8;
                    double[] who = who(at);
                    if (who != null) {
                        Vec3 head = new Vec3(who[0], who[1] + 1.45, who[2]);
                        least = Math.min(least, around(cut.camera, cut, at, head, beside).distanceTo(head));
                    }
                }
                double worth = least - Math.abs(beside) * 0.004; // rather as it was asked
                if (worth > most) {
                    most = worth;
                    best = beside;
                }
            }
            return best;
        });
    }

    /** What the camera of a moment sees. */
    public Cutscenes.Shot shot(double seconds) {
        int index = at(seconds);
        Cut cut = cuts.get(index);
        double[] who = who(seconds);
        Vec3 head = who == null ? null : new Vec3(who[0], who[1] + 1.45, who[2]);
        List<Placed> placed = cameras();
        String[] kind = cut.camera.split(":");
        int number = kind.length > 1 ? Integer.parseInt(kind[1]) - 1 : 0;
        if (kind.length > 1 && number >= 0 && number < placed.size()) {
            Placed a = placed.get(number);
            Vec3 at = new Vec3(a.x, a.y, a.z);
            Quaternionf turned = look(a.yaw, a.pitch);
            float fov = a.fov;
            if (kind[0].equals("glide") && number + 1 < placed.size()) {
                Placed b = placed.get(number + 1);
                double t = Math.clamp((seconds - cut.from) / Math.max(1e-3, end(index) - cut.from), 0, 1), soft = t * t * (3 - 2 * t);
                at = at.lerp(new Vec3(b.x, b.y, b.z), soft);
                turned.slerp(look(b.yaw, b.pitch), (float) soft);
                fov += (float) ((b.fov - a.fov) * soft);
            }
            return new Cutscenes.Shot(at, cut.aim && head != null ? look(at, head) : turned, fov);
        }
        if (head != null && !kind[0].equals("film")) {
            Vec3 at = around(kind[0], cut, seconds, head, beside(index));
            return new Cutscenes.Shot(at, look(at, head), 60);
        }
        JsonArray rows = data.getAsJsonArray("camera");
        double at = Math.clamp(seconds * 20, 0, rows.size() - 1);
        int a = (int) at, b = Math.min(a + 1, rows.size() - 1);
        JsonArray from = rows.get(a).getAsJsonArray(), to = rows.get(b).getAsJsonArray();
        double t = at - a;
        return new Cutscenes.Shot(new Vec3(lerp(from, to, 0, t), lerp(from, to, 1, t), lerp(from, to, 2, t)), look(turn(from, to, 3, t), lerp(from, to, 4, t)), (float) lerp(from, to, 5, t));
    }

    // ---------------------------------------------------------------- seen in the world

    /** The world shows the take at this moment, with its camera; null: the world as it is. */
    public static void show(Montage montage, double seconds) {
        shown = montage;
        moment = seconds;
    }

    /** Before a frame of the game. */
    public static void frame() {
        if (shown != null && !shown.here()) {
            shown = null;
        }
        if (shown != null && Picture.now() == null) {
            Cutscenes.Shot shot = shown.shot(moment);
            Replay.show(shown.take, (float) (moment * 20), 20, 0, shot.position());
        }
    }

    public static boolean showing() {
        return shown != null;
    }

    static Cutscenes.Shot now() {
        return shown == null ? null : shown.shot(moment);
    }

    // ---------------------------------------------------------------- the video

    /** A video on its way. */
    private static final class Job {
        Montage montage;
        List<Double> moments;
        int next;
        int[] size;
        int rate;
        Path folder, video;
        double clock;
        final AtomicInteger waiting = new AtomicInteger(), written = new AtomicInteger();
        volatile String failed;
        boolean encoding;
        final ExecutorService writers = Executors.newFixedThreadPool(Math.clamp(Runtime.getRuntime().availableProcessors() / 3, 1, 6), work -> {
            Thread thread = new Thread(work, "Blenmine film");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static Job job;
    /** The last one that was made, for the tests. */
    public static volatile Path made;

    public static boolean filming() {
        return job != null;
    }

    /** From 0 to 1, or -1. */
    public static double progress() {
        return job == null ? -1 : job.encoding ? 1 : (double) job.next / job.moments.size();
    }

    public void film() {
        if (job != null || !here()) {
            return;
        }
        Job one = new Job();
        one.montage = this;
        one.moments = pictures();
        one.size = SIZES[size];
        one.rate = RATES[rate];
        Path videos = Minecraft.getInstance().gameDirectory.toPath().resolve("blendermine").resolve("videos");
        one.folder = videos.resolve(".pictures-" + take + "-" + System.currentTimeMillis());
        one.video = videos.resolve(take + ".mp4");
        for (int i = 2; Files.exists(one.video); i++) {
            one.video = videos.resolve(take + " (" + i + ").mp4");
        }
        try {
            Files.createDirectories(one.folder);
        } catch (IOException e) {
            BlenderMineClient.tell(true, "montage.failed", e.toString());
            return;
        }
        one.clock = Minecraft.getInstance().level.getGameTime();
        show(null, 0);
        job = one;
        BlenderMineClient.tell(false, "montage.started", one.moments.size());
    }

    public static void stop() {
        if (job != null && !job.encoding) {
            job.failed = "";
        }
    }

    /** Every tick: some pictures more. A shader pack forgets everything at each change of size: it gets many at once. */
    static void tick(Minecraft mc) {
        Job now = job;
        if (now == null || now.encoding) {
            return;
        }
        if (now.failed != null || mc.level == null || !now.montage.here()) {
            job = null;
            now.writers.shutdown();
            String why = now.failed;
            CompletableFuture.runAsync(() -> clean(now));
            if (why == null || why.isEmpty()) {
                BlenderMineClient.tell(true, "montage.stopped");
            } else {
                BlenderMineClient.tell(true, "montage.failed", why);
            }
            return;
        }
        if (now.waiting.get() > 24) {
            return; // the disk is behind
        }
        BlenderMineClient.overlay("montage.progress", now.next * 100 / now.moments.size());
        boolean shaders = Picture.shaders();
        int many = Math.min(shaders ? 40 : 8, now.moments.size() - now.next);
        long until = System.nanoTime() + (shaders ? 3_000_000_000L : 60_000_000L);
        try (Picture.Reel reel = Picture.reel(now.size[0], now.size[1])) {
            for (int i = 0; i < many && (i == 0 || System.nanoTime() < until); i++) {
                double moment = now.moments.get(now.next);
                int number = ++now.next;
                Cutscenes.Shot shot = now.montage.shot(moment);
                Replay.show(now.montage.take, (float) (moment * 20), 20, 0, shot.position());
                now.waiting.incrementAndGet();
                reel.take(shot, now.clock + moment * 20, i == 0 && shaders ? 14 : 1, image -> now.writers.execute(() -> write(now, image, number)));
            }
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The film cannot be made", e);
            now.failed = e.toString();
            return;
        }
        if (now.next >= now.moments.size()) {
            now.encoding = true;
            BlenderMineClient.overlay("montage.encoding");
            Replay.clear();
            CompletableFuture.runAsync(() -> encode(now)).whenComplete((done, error) -> mc.execute(() -> {
                job = null;
                if (error == null) {
                    made = now.video;
                    BlenderMineClient.tell(false, "montage.done", now.video.toAbsolutePath().toString());
                } else {
                    BlenderMine.LOG.warn("The video cannot be written", error);
                    BlenderMineClient.tell(true, "montage.failed", error.getCause() == null ? error.toString() : error.getCause().getMessage());
                }
            }));
        }
    }

    private static void write(Job job, NativeImage image, int number) {
        try (image) {
            int w = image.getWidth(), h = image.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    pixels[y * w + x] = image.getPixel(x, y) & 0xFFFFFF;
                }
            }
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            out.setRGB(0, 0, w, h, pixels, 0, w);
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
            ImageWriteParam how = writer.getDefaultWriteParam();
            how.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            how.setCompressionQuality(0.95F);
            try (OutputStream file = Files.newOutputStream(job.folder.resolve(String.format("%05d.jpg", number))); var stream = ImageIO.createImageOutputStream(file)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(out, null, null), how);
            } finally {
                writer.dispose();
            }
            job.written.incrementAndGet();
        } catch (IOException | RuntimeException e) {
            job.failed = e.toString();
        } finally {
            job.waiting.decrementAndGet();
        }
    }

    private static void encode(Job job) {
        try {
            long limit = System.nanoTime() + 120_000_000_000L;
            while (job.waiting.get() > 0 && System.nanoTime() < limit) {
                Thread.sleep(20);
            }
            if (job.failed != null || job.written.get() < job.moments.size()) {
                throw new IOException(job.failed == null ? "pictures are missing" : job.failed);
            }
            Path log = Minecraft.getInstance().gameDirectory.toPath().resolve("logs").resolve("blendermine-film.log");
            Film.make(BlenderMineClient.installation(), job.folder, job.rate, job.video, log);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            job.writers.shutdown();
            clean(job);
        }
    }

    /** The pictures that were made for the video, and nothing else. */
    private static void clean(Job job) {
        try {
            for (int i = 1; i <= job.moments.size(); i++) {
                Files.deleteIfExists(job.folder.resolve(String.format("%05d.jpg", i)));
            }
            Files.deleteIfExists(job.folder);
        } catch (IOException e) {
            BlenderMine.LOG.debug("Pictures of a film are left in {}", job.folder, e);
        }
    }

    static void clear() {
        shown = null;
        if (job != null && !job.encoding) {
            Job left = job;
            job = null;
            left.writers.shutdown();
            CompletableFuture.runAsync(() -> clean(left));
        }
    }
}
