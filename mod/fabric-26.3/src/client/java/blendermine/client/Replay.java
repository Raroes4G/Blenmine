package blendermine.client;

import blendermine.BlenderMine;
import blendermine.client.mixin.WalkAnimationStateAccessor;
import blendermine.client.render.Picture;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;

/**
 * A take played again for a render of MC Renderer: copies of the creatures, which only this game sees, stand where the
 * originals stood at that frame of the timeline; the creatures of the moment stay out of the picture.
 */
public final class Replay {
    private static final long IDLE = 5_000_000_000L;
    private static String name = "";
    private static JsonObject take;
    private static final Map<Integer, Entity> puppets = new HashMap<>();
    private static final List<Boolean> shown = new ArrayList<>();
    private static long last;
    private static boolean playing;

    private Replay() {}

    /** Before a picture: the take, at a frame of Blender's timeline ({@code start} is the frame of its first tick). */
    public static void show(String take, float frame, float fps, float start, net.minecraft.world.phys.Vec3 eye) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !Recorder.valid(take)) {
            return;
        }
        try {
            if (!take.equals(name)) {
                clear();
                Replay.take = Recorder.read(take);
                name = take;
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The take {} cannot be played", take, e);
            clear();
            return;
        }
        last = System.nanoTime();
        playing = true;
        double tick = Math.max(0, (frame - start) * 20.0 / Math.max(fps, 1));
        int at = (int) Math.floor(tick);
        float blend = (float) (tick - at);
        JsonArray entities = Replay.take.getAsJsonArray("entities");
        for (int i = 0; i < entities.size(); i++) {
            JsonObject track = entities.get(i).getAsJsonObject();
            int first = track.get("first").getAsInt();
            JsonArray steps = track.getAsJsonArray("steps");
            JsonArray a = step(steps, at - first), b = step(steps, at + 1 - first);
            Entity puppet = puppets.get(i);
            if (a == null) {
                if (puppet != null) {
                    puppet.setInvisible(true);
                }
                continue;
            }
            if (puppet == null) {
                puppet = create(mc.level, track, i);
                if (puppet == null) {
                    continue;
                }
                puppets.put(i, puppet);
            }
            place(puppet, a, b == null ? a : b, blend);
            if (track.get("uuid").getAsString().equals(filming(Replay.take)) && puppet.getEyePosition().distanceTo(eye) < 1.2) {
                puppet.setInvisible(true); // the camera is in its eyes: who filmed is not in the film
            }
        }
    }

    private static String filming(JsonObject take) {
        return take.has("camera_entity") ? take.get("camera_entity").getAsString() : "";
    }

    private static JsonArray step(JsonArray steps, int index) {
        if (index < 0 || index >= steps.size()) {
            return null;
        }
        JsonElement step = steps.get(index);
        return step.isJsonArray() ? step.getAsJsonArray() : null;
    }

    private static Entity create(ClientLevel level, JsonObject track, int index) {
        try {
            Entity entity;
            if (track.get("player").getAsBoolean()) {
                UUID original = UUID.fromString(track.get("uuid").getAsString());
                var info = Minecraft.getInstance().getConnection() == null ? null : Minecraft.getInstance().getConnection().getPlayerInfo(original);
                GameProfile profile = info != null ? new GameProfile(UUID.randomUUID(), info.getProfile().name(), info.getProfile().properties())
                        : new GameProfile(UUID.randomUUID(), track.get("name").getAsString());
                entity = new RemotePlayer(level, profile);
            } else {
                EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse(track.get("type").getAsString()));
                entity = type == null ? null : type.create(level, EntitySpawnReason.LOAD);
                if (entity == null) {
                    return null;
                }
                entity.setUUID(UUID.randomUUID());
            }
            entity.setId(-200_000 - index);
            String data = track.get("data").getAsString();
            if (!data.isEmpty()) {
                RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(Base64.getDecoder().decode(data)), level.registryAccess());
                List<SynchedEntityData.DataValue<?>> values = new ArrayList<>();
                for (int id = buffer.readUnsignedByte(); id != 255; id = buffer.readUnsignedByte()) {
                    values.add(SynchedEntityData.DataValue.read(buffer, id));
                }
                try {
                    entity.getEntityData().assignValues(values);
                } catch (RuntimeException e) {
                    BlenderMine.LOG.debug("Some looks of a {} are lost", track.get("type"), e);
                }
            }
            entity.noPhysics = true;
            entity.setNoGravity(true);
            level.addEntity(entity);
            return entity;
        } catch (RuntimeException e) {
            BlenderMine.LOG.warn("A {} of the take cannot be played", track.get("type"), e);
            return null;
        }
    }

    private static float get(JsonArray a, JsonArray b, int i, float t) {
        return Mth.lerp(t, a.get(i).getAsFloat(), b.get(i).getAsFloat());
    }

    private static float angle(JsonArray a, JsonArray b, int i, float t) {
        return Mth.rotLerp(t, a.get(i).getAsFloat(), b.get(i).getAsFloat());
    }

    private static void place(Entity entity, JsonArray a, JsonArray b, float t) {
        double x = Mth.lerp(t, a.get(0).getAsDouble(), b.get(0).getAsDouble()), y = Mth.lerp(t, a.get(1).getAsDouble(), b.get(1).getAsDouble());
        double z = Mth.lerp(t, a.get(2).getAsDouble(), b.get(2).getAsDouble());
        entity.setPos(x, y, z);
        entity.setYRot(angle(a, b, 3, t));
        entity.setXRot(get(a, b, 4, t));
        entity.setOldPosAndRot();
        entity.setYHeadRot(angle(a, b, 5, t));
        int flags = a.get(10).getAsInt();
        entity.setInvisible((flags & 4) != 0);
        entity.setShiftKeyDown((flags & 1) != 0);
        int pose = a.get(9).getAsInt();
        if (pose >= 0 && pose < Pose.values().length) {
            entity.setPose(Pose.values()[pose]);
        }
        if (entity instanceof LivingEntity living) {
            living.yHeadRotO = living.yHeadRot;
            living.yBodyRot = living.yBodyRotO = angle(a, b, 6, t);
            WalkAnimationStateAccessor walk = (WalkAnimationStateAccessor) living.walkAnimation;
            walk.blendermine$setPosition(get(a, b, 7, t));
            walk.blendermine$setSpeed(get(a, b, 8, t));
            walk.blendermine$setSpeedOld(get(a, b, 8, t));
            living.hurtTime = (flags & 2) != 0 ? 5 : 0;
        }
    }

    /** For the tests: copies standing in the world. */
    public static int puppets() {
        return puppets.size();
    }

    /** Not drawn: the creatures of the moment while a take is played, its copies otherwise. */
    public static boolean hides(Entity entity) {
        if (!playing) {
            return false;
        }
        boolean puppet = entity.getId() <= -200_000 && entity.getId() > -200_000 - Recorder.MAX_ENTITIES - 1;
        boolean picture = Picture.now() != null || Montage.showing();
        return picture ? !puppet || entity.isInvisible() : puppet;
    }

    static void tick() {
        if (playing && System.nanoTime() - last > IDLE) {
            clear();
        }
    }

    public static void clear() {
        ClientLevel level = Minecraft.getInstance().level;
        for (Entity puppet : puppets.values()) {
            if (level != null) {
                level.removeEntity(puppet.getId(), Entity.RemovalReason.DISCARDED);
            }
        }
        puppets.clear();
        shown.clear();
        take = null;
        name = "";
        playing = false;
    }
}
