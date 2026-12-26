package blendermine.client;

import blendermine.BlenderMine;
import blendermine.client.bridge.WorldFeed;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.player.Player;
import org.joml.Matrix4d;

/**
 * A take: what the camera and the creatures around did, tick after tick. Blender gets the camera as an animated
 * camera and the creatures as moving markers; a render with MC Renderer plays the creatures again (see {@link Replay}).
 */
public final class Recorder {
    static final int MAX_TICKS = 20 * 60 * 10, MAX_ENTITIES = 48;
    private static final double RANGE = 48;
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private static final class Track {
        final Entity entity;
        final int first;
        final JsonArray steps = new JsonArray();
        final String data;

        Track(Entity entity, int first, String data) {
            this.entity = entity;
            this.first = first;
            this.data = data;
        }
    }

    private static boolean recording;
    private static JsonArray camera = new JsonArray();
    private static final Map<UUID, Track> tracks = new LinkedHashMap<>();
    private static int ticks;
    private static String dimension = "";
    private static String filming = "";
    /** Motion capture: the skeleton of who is filmed, and where each of its parts is at each tick (see Rigs). */
    private static Message rig;
    private static java.io.ByteArrayOutputStream poses = new java.io.ByteArrayOutputStream();
    private static int bones, posed;
    private static float[] lastPose;

    private Recorder() {}

    public static boolean recording() {
        return recording;
    }

    public static Path folder() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("blendermine").resolve("recordings");
    }

    static void toggle(Minecraft mc, Studio studio) {
        if (recording) {
            stop(mc, studio);
            return;
        }
        if (mc.level == null) {
            return;
        }
        recording = true;
        camera = new JsonArray();
        tracks.clear();
        ticks = 0;
        dimension = mc.level.dimension().identifier().toString();
        filming = mc.getCameraEntity() == null ? "" : mc.getCameraEntity().getUUID().toString();
        rig = mc.getCameraEntity() == null ? null : blendermine.client.bridge.Rigs.rig(mc, mc.getCameraEntity(), "take");
        bones = rig == null ? 0 : rig.json.getAsJsonArray("bones").size();
        poses = new java.io.ByteArrayOutputStream();
        posed = 0;
        lastPose = null;
        BlenderMineClient.tell(false, "recording_started");
    }

    static void tick(Minecraft mc, Studio studio) {
        if (!recording || mc.isPaused()) {
            return;
        }
        if (mc.level == null || !mc.level.dimension().identifier().toString().equals(dimension) || ticks >= MAX_TICKS) {
            stop(mc, studio);
            return;
        }
        Camera eye = mc.gameRenderer.mainCamera();
        var at = eye.position();
        camera.add(row(at.x, at.y, at.z, eye.yRot(), eye.xRot(), mc.options.fov().get()));
        if (rig != null && mc.getCameraEntity() != null) {
            float[] pose = blendermine.client.bridge.Rigs.pose(mc, mc.getCameraEntity(), 1);
            pose = pose != null && pose.length == bones * 16 ? pose : lastPose;
            if (pose != null) {
                java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(pose.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for (float v : pose) {
                    bytes.putFloat(v);
                }
                poses.writeBytes(bytes.array());
                posed++;
                lastPose = pose;
            }
        }
        List<Entity> near = new ArrayList<>();
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (worth(entity) && entity.position().distanceToSqr(at) < RANGE * RANGE) {
                near.add(entity);
            }
        }
        near.sort(Comparator.comparingDouble(e -> e.position().distanceToSqr(at)));
        for (Entity entity : near) {
            Track track = tracks.get(entity.getUUID());
            if (track == null) {
                if (tracks.size() >= MAX_ENTITIES * 4) {
                    continue;
                }
                track = new Track(entity, ticks, data(mc, entity));
                tracks.put(entity.getUUID(), track);
            }
            while (track.first + track.steps.size() < ticks) {
                track.steps.add(com.google.gson.JsonNull.INSTANCE); // gone for a while
            }
            track.steps.add(step(entity));
        }
        ticks++;
    }

    private static boolean worth(Entity entity) {
        return !(entity instanceof Display || entity instanceof Marker || entity instanceof AreaEffectCloud || entity instanceof Interaction) && !entity.isRemoved();
    }

    private static JsonArray step(Entity entity) {
        float head = entity.getYHeadRot(), body = entity instanceof LivingEntity living ? living.yBodyRot : entity.getYRot();
        float walk = 0, speed = 0;
        if (entity instanceof LivingEntity living) {
            walk = living.walkAnimation.position();
            speed = living.walkAnimation.speed();
        }
        return row(entity.getX(), entity.getY(), entity.getZ(), entity.getYRot(), entity.getXRot(), head, body, walk, speed, entity.getPose().ordinal(),
                (entity.isShiftKeyDown() ? 1 : 0) | (entity instanceof LivingEntity living && living.hurtTime > 0 ? 2 : 0) | (entity.isInvisible() ? 4 : 0));
    }

    /** What makes it look as it does: variant, colour, baby, items held... as the game sends it. */
    private static String data(Minecraft mc, Entity entity) {
        List<SynchedEntityData.DataValue<?>> values = entity.getEntityData().getNonDefaultValues();
        if (values == null || values.isEmpty()) {
            return "";
        }
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), mc.level.registryAccess());
        try {
            for (SynchedEntityData.DataValue<?> value : values) {
                value.write(buffer);
            }
            buffer.writeByte(255);
            byte[] bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return Base64.getEncoder().encodeToString(bytes);
        } catch (RuntimeException e) {
            return "";
        } finally {
            buffer.release();
        }
    }

    private static JsonArray row(double... values) {
        JsonArray row = new JsonArray();
        for (double v : values) {
            row.add(Math.round(v * 1000) / 1000.0);
        }
        return row;
    }

    private static void stop(Minecraft mc, Studio studio) {
        recording = false;
        if (ticks < 2) {
            BlenderMineClient.tell(true, "recording_empty");
            return;
        }
        JsonObject take = new JsonObject();
        take.addProperty("version", 1);
        take.addProperty("dimension", dimension);
        take.addProperty("ticks", ticks);
        take.addProperty("camera_entity", filming);
        take.add("camera", camera);
        JsonArray entities = new JsonArray();
        tracks.values().stream().sorted(Comparator.comparingInt(t -> -t.steps.size())).limit(MAX_ENTITIES).forEach(track -> {
            JsonObject e = new JsonObject();
            e.addProperty("uuid", track.entity.getUUID().toString());
            e.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(track.entity.getType()).toString());
            e.addProperty("name", track.entity.getName().getString());
            e.addProperty("player", track.entity instanceof Player);
            e.addProperty("data", track.data);
            e.addProperty("first", track.first);
            e.add("steps", track.steps);
            entities.add(e);
        });
        take.add("entities", entities);
        String name = LocalDateTime.now().format(NAME);
        try {
            Files.createDirectories(folder());
            try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(folder().resolve(name + ".json.gz")))) {
                out.write(take.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (rig != null && posed == ticks) {
                // the skeleton, then its poses: motion capture
                JsonObject json = rig.json.deepCopy();
                json.addProperty("poses", posed);
                json.addProperty("take", name);
                json.addProperty("uuid", filming);
                byte[] rest = new byte[rig.blob().capacity()];
                rig.blob().get(0, rest);
                java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
                all.writeBytes(rest);
                all.writeBytes(poses.toByteArray());
                try (OutputStream out = Files.newOutputStream(folder().resolve(name + ".rig"))) {
                    blendermine.core.scene.SceneModel.write(List.of(Message.of(json, all.toByteArray())), out);
                }
            }
        } catch (IOException e) {
            BlenderMine.LOG.warn("The take cannot be written", e);
            BlenderMineClient.tell(true, "recording_failed");
            return;
        }
        BlenderMineClient.tell(false, "recording_saved", name, String.format("%.1f", ticks / 20.0), entities.size());
        camera = new JsonArray();
        tracks.clear();
    }

    static String latest() {
        try (Stream<Path> files = Files.list(folder())) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json.gz")).map(n -> n.substring(0, n.length() - 8))
                    .max(Comparator.naturalOrder()).orElse("");
        } catch (IOException e) {
            return "";
        }
    }

    static boolean valid(String name) {
        return name != null && name.matches("[0-9_-]{1,40}");
    }

    static JsonObject read(String name) throws IOException {
        if (!valid(name)) {
            throw new IOException("not a take: " + name);
        }
        try (var in = new GZIPInputStream(Files.newInputStream(folder().resolve(name + ".json.gz")))) {
            return com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    /** Blender asks for a take: it comes with the way from the world to the open scene. */
    static void send(Studio studio, Message message) {
        String name = message.string("name");
        if (name.isEmpty()) {
            name = latest();
        }
        JsonObject json = Message.json("mc_recording");
        json.addProperty("request", message.integer("request"));
        json.addProperty("name", name);
        ClientScene scene = studio.current();
        byte[] blob = new byte[0];
        try {
            if (name.isEmpty() || scene == null) {
                throw new IOException("nothing to send");
            }
            blob = Files.readAllBytes(folder().resolve(name + ".json.gz"));
            Matrix4d toScene = WorldFeed.sceneToWorld(scene.entry()).invert(new Matrix4d());
            json.add("to_scene", WorldFeed.rows(toScene));
            json.addProperty("yaw", scene.entry().yaw());
            json.addProperty("scale", scene.entry().scale());
            json.addProperty("found", true);
        } catch (IOException | RuntimeException e) {
            json.addProperty("found", false);
            blob = new byte[0];
        }
        studio.post(Message.of(json, blob));
        Path captured = folder().resolve(name + ".rig");
        if (json.get("found").getAsBoolean() && Files.exists(captured)) {
            try (var in = Files.newInputStream(captured)) {
                blendermine.core.scene.SceneModel.messages(in).forEach(studio::post);
            } catch (IOException | RuntimeException e) {
                BlenderMine.LOG.warn("The motion capture of the take {} cannot be read", name, e);
            }
        }
    }
}
