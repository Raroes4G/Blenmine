package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.portal.Gate;
import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Portals of Blender (extra "portals", see {@code portals.py}): where each leads, who goes through, and, for the players who see one,
 * the part of the world that is on the other side, when they do not have it already.
 */
public final class Portals {
    /** In chunks around the exit, what is sent of the other side; and after how long, in ticks, a player who asks no more has none. */
    private static final int REACH = 6, FORGET = 100;

    /** A portal as the world has it now. */
    private record Portal(String scene, String object, String link, String dimension, Gate gate, boolean both, String toDimension, Gate place) {
        String id() {
            return scene + "|" + object;
        }
    }

    private record Way(Portal from, String dimension, Gate exit) {}

    private static Map<String, Way> ways = Map.of();
    private static String told = "";
    private static final Map<SceneModel.Mesh, Gate.Face> faces = new WeakHashMap<>();
    /** Where entities were a tick ago. */
    private static final Map<Entity, Vec3> before = new WeakHashMap<>();

    private Portals() {}

    static void clear() {
        ways = Map.of();
        told = "";
        before.clear();
        watches.clear();
        Holes.server = Map.of();
    }

    // ---------------------------------------------------------------- where they are

    static float[] matrix(SceneServer scenes, SceneEntry entry, SceneModel model, SceneModel.Instance instance, long time) {
        SceneModel.Animation animation = model.animation();
        float frame = animation == null || !entry.playing() ? -1 : (float) (time / 20.0 * animation.fps % animation.frames);
        float[] out = new float[16];
        Motion motion = scenes.scripts() == null ? null : scenes.scripts().motion(entry.id());
        if (motion != null) {
            motion.matrix(instance, animation, 1, frame, out);
        } else if (frame < 0 || !animation.matrix(instance.key(), frame, out)) {
            System.arraycopy(instance.matrix(), 0, out, 0, 16);
        }
        return out;
    }

    static void tick(MinecraftServer server, SceneServer scenes) {
        List<Portal> found = new ArrayList<>();
        scenes.extras("portals", (entry, model) -> {
            if (!entry.placed()) {
                return;
            }
            for (JsonElement element : model.extra("portals").json.getAsJsonArray("items")) {
                JsonObject one = element.getAsJsonObject();
                String object = one.get("object").getAsString();
                for (SceneModel.Instance instance : model.instances()) {
                    SceneModel.Mesh mesh = instance.key().equals(object) ? model.mesh(instance.mesh()) : null;
                    if (mesh == null || mesh.corners() < 3) {
                        continue;
                    }
                    Gate.Face face = faces.computeIfAbsent(mesh, m -> Gate.face(m, instance.matrix()));
                    Gate gate = face == null ? null : Gate.of(face, entry, matrix(scenes, entry, model, instance, server.overworld().getGameTime() + 1));
                    if (gate == null) {
                        continue;
                    }
                    Gate place = null;
                    String to = "";
                    if (one.has("place")) {
                        JsonArray p = one.getAsJsonArray("place");
                        to = one.get("dimension").getAsString();
                        place = Gate.standing(p.get(0).getAsDouble(), p.get(1).getAsDouble(), p.get(2).getAsDouble(), p.get(3).getAsDouble(), gate.wide(), gate.high());
                    }
                    found.add(new Portal(entry.id(), object, one.get("link").getAsString(), entry.dimension(), gate, !one.has("both") || one.get("both").getAsBoolean(), to, place));
                }
            }
        });
        Map<String, Way> now = new LinkedHashMap<>();
        for (Portal one : found) {
            if (one.place != null) {
                if (level(server, one.toDimension) != null) {
                    now.put(one.id(), new Way(one, one.toDimension, one.place));
                }
                continue;
            }
            List<Portal> same = one.link.isEmpty() ? List.of() : found.stream().filter(other -> other.link.equals(one.link)).sorted(java.util.Comparator.comparing(Portal::id)).toList();
            if (same.size() > 1) {
                Portal next = same.get((same.indexOf(one) + 1) % same.size());
                now.put(one.id(), new Way(one, next.dimension, next.gate));
            }
        }
        ways = now;
        holes(now);
        tell(scenes);
        if (!now.isEmpty()) {
            move(server, scenes);
        } else if (!before.isEmpty()) {
            before.clear();
        }
        watch(server);
    }

    private static ServerLevel level(MinecraftServer server, String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (name(level).equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private static String name(Level level) {
        return level.dimension().identifier().toString();
    }

    private static Message message() {
        JsonObject json = Message.json("portals");
        JsonArray items = new JsonArray();
        for (Way way : ways.values()) {
            JsonObject one = new JsonObject();
            one.addProperty("scene", way.from.scene);
            one.addProperty("object", way.from.object);
            one.addProperty("in", way.from.dimension);
            one.add("gate", way.from.gate.toJson());
            one.addProperty("both", way.from.both);
            one.addProperty("dimension", way.dimension);
            one.add("exit", way.exit.toJson());
            items.add(one);
        }
        json.add("items", items);
        return Message.of(json);
    }

    private static void tell(SceneServer scenes) {
        String now = ways.isEmpty() ? "" : message().json.toString();
        if (!now.equals(told)) {
            told = now;
            scenes.broadcast(message());
        }
    }

    static Message all() {
        return message();
    }

    // ---------------------------------------------------------------- holes in the walls behind them

    /** What is solid behind a portal lets those through who stand in it: a portal may hang on a wall. */
    private static void holes(Map<String, Way> now) {
        Map<String, List<Gate>> made = new HashMap<>();
        for (Way way : now.values()) {
            made.computeIfAbsent(way.from.dimension, d -> new ArrayList<>()).add(way.from.gate);
        }
        Holes.server = made;
    }

    // ---------------------------------------------------------------- who goes through

    private static void move(MinecraftServer server, SceneServer scenes) {
        for (Way way : List.copyOf(ways.values())) {
            ServerLevel level = level(server, way.from.dimension), to = level(server, way.dimension);
            Gate gate = way.from.gate;
            if (level == null || to == null || !level.isLoaded(BlockPos.containing(gate.at()[0], gate.at()[1], gate.at()[2]))) {
                continue;
            }
            double reach = Math.max(gate.wide(), gate.high()) + 4;
            AABB near = new AABB(gate.at()[0] - reach, gate.at()[1] - reach, gate.at()[2] - reach, gate.at()[0] + reach, gate.at()[1] + reach, gate.at()[2] + reach);
            for (Entity entity : level.getEntities((Entity) null, near, one -> !one.isPassenger() && !one.isRemoved())) {
                if (entity instanceof ServerPlayer player && WorldScenes.hasMod(player)) {
                    continue; // they say it themselves, in the very frame
                }
                Vec3 now = middle(entity), was = before.put(entity, now);
                if (was == null || was.distanceToSqr(now) > 64) {
                    continue;
                }
                int side = gate.crossed(new double[] {was.x, was.y, was.z}, new double[] {now.x, now.y, now.z}, 0.05);
                if (side != 0 && (side > 0 || way.from.both)) {
                    pass(entity, way, to);
                }
            }
        }
    }

    private static Vec3 middle(Entity entity) {
        return entity instanceof LivingEntity ? entity.getEyePosition() : entity.getBoundingBox().getCenter();
    }

    private static void pass(Entity entity, Way way, ServerLevel to) {
        Vec3 middle = middle(entity), offset = entity.position().subtract(middle);
        double[] at = way.from.gate.through(way.exit, new double[] {middle.x, middle.y, middle.z});
        Vec3 look = Vec3.directionFromRotation(entity.getXRot(), entity.getYRot()), goes = entity.getDeltaMovement();
        double[] l = way.from.gate.turn(way.exit, new double[] {look.x, look.y, look.z}), v = way.from.gate.turn(way.exit, new double[] {goes.x, goes.y, goes.z});
        float yaw = (float) Math.toDegrees(Math.atan2(-l[0], l[2])), pitch = (float) -Math.toDegrees(Math.asin(Math.clamp(l[1], -1, 1)));
        Vec3 place = new Vec3(at[0], at[1], at[2]).add(offset);
        Entity moved = entity.teleport(new TeleportTransition(to, place, new Vec3(v[0], v[1], v[2]), yaw, pitch, Set.<Relative>of(), TeleportTransition.DO_NOTHING));
        before.remove(entity);
        if (moved != null) {
            before.put(moved, middle(moved));
        }
        if (moved == entity) { // the players would see it fly from one to the other
            JsonObject json = Message.json("portal_moved");
            json.addProperty("id", entity.getId());
            json.addProperty("x", place.x);
            json.addProperty("y", place.y);
            json.addProperty("z", place.z);
            json.addProperty("yaw", yaw);
            json.addProperty("pitch", pitch);
            WorldScenes.get().broadcast(Message.of(json));
        }
    }

    /** A player has gone through, and is on the other side already. */
    static void passed(ServerPlayer player, Message message) {
        Way way = ways.get(message.string("scene") + "|" + message.string("object"));
        double x = message.real("x"), y = message.real("y"), z = message.real("z");
        ServerLevel to = way == null ? null : level(player.level().getServer(), way.dimension);
        if (way == null || to == null || !name(player.level()).equals(way.from.dimension) || player.isPassenger()) {
            back(player);
            return;
        }
        double[] at = way.from.gate.at(), out = way.exit.at();
        double reach = Math.max(way.from.gate.wide(), way.from.gate.high()) + 6;
        boolean near = player.distanceToSqr(at[0], at[1], at[2]) < reach * reach && new Vec3(x, y, z).distanceToSqr(out[0], out[1], out[2]) < reach * reach;
        if (!near) {
            back(player);
            return;
        }
        float yaw = message.number("yaw", player.getYRot()), pitch = Math.clamp(message.number("pitch", player.getXRot()), -90, 90);
        Vec3 goes = new Vec3(message.real("vx"), message.real("vy"), message.real("vz"));
        if (to == player.level()) { // where it says: nothing goes back, which would shake it
            player.absSnapTo(x, y, z, yaw, pitch);
            player.setDeltaMovement(goes);
            player.connection.resetPosition();
            to.getChunkSource().move(player);
        } else {
            player.teleport(new TeleportTransition(to, new Vec3(x, y, z), goes, yaw, pitch, Set.<Relative>of(), TeleportTransition.DO_NOTHING));
        }
    }

    private static void back(ServerPlayer player) {
        player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
    }

    // ---------------------------------------------------------------- the other side, for those who do not have it

    private static final class Watch {
        final String dimension;
        final int x, z;
        long asked;
        final Set<Long> sent = new HashSet<>();
        final Set<Long> changed = new HashSet<>();
        final Set<Integer> entities = new HashSet<>();

        Watch(String dimension, int x, int z) {
            this.dimension = dimension;
            this.x = x;
            this.z = z;
        }

        String id() {
            return dimension + " " + x + " " + z;
        }
    }

    /** By player, then by what they call it. */
    private static final Map<UUID, Map<String, Watch>> watches = new HashMap<>();

    /** A player sees a portal whose other side they do not have. */
    static void wanted(ServerPlayer player, Message message) {
        Way way = ways.get(message.string("scene") + "|" + message.string("object"));
        MinecraftServer server = player.level().getServer();
        ServerLevel level = way == null ? null : level(server, way.dimension);
        if (level == null) {
            return;
        }
        double[] at = way.exit.at();
        int x = (int) Math.floor(at[0] / 16), z = (int) Math.floor(at[2] / 16);
        Map<String, Watch> own = watches.computeIfAbsent(player.getUUID(), id -> new HashMap<>());
        Watch watch = own.get(way.dimension + " " + x + " " + z);
        if (watch == null || message.flag("fresh")) {
            if (own.size() >= 3) {
                return;
            }
            watch = new Watch(way.dimension, x, z);
            own.put(watch.id(), watch);
            JsonObject json = Message.json("realm");
            json.addProperty("realm", watch.id());
            json.addProperty("dimension", watch.dimension);
            json.addProperty("x", x);
            json.addProperty("z", z);
            ByteBuf bytes = Unpooled.buffer();
            CommonPlayerSpawnInfo.STREAM_CODEC.encode(new RegistryFriendlyByteBuf(bytes, level.registryAccess()), player.createCommonSpawnInfo(level));
            send(player, json, bytes);
        }
        watch.asked = server.getTickCount();
    }

    private static void send(ServerPlayer player, JsonObject json, ByteBuf bytes) {
        byte[] data = new byte[bytes.readableBytes()];
        bytes.readBytes(data);
        bytes.release();
        WorldScenes.peer(player).send(Message.of(json, data));
    }

    private static void watch(MinecraftServer server) {
        long now = server.getTickCount();
        for (Iterator<Map.Entry<UUID, Map<String, Watch>>> it = watches.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Map<String, Watch>> one = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(one.getKey());
            one.getValue().values().removeIf(watch -> now - watch.asked > FORGET);
            if (player == null || one.getValue().isEmpty()) {
                it.remove();
                continue;
            }
            for (Watch watch : one.getValue().values()) {
                try {
                    show(server, player, watch, now);
                } catch (RuntimeException e) {
                    BlenderMine.LOG.warn("The other side of a portal cannot be sent", e);
                }
            }
        }
    }

    private static void show(MinecraftServer server, ServerPlayer player, Watch watch, long now) {
        ServerLevel level = level(server, watch.dimension);
        if (level == null) {
            return;
        }
        if (now % 20 == 0 || watch.sent.isEmpty()) {
            level.getChunkSource().addTicketWithRadius(TicketType.ENDER_PEARL, new ChunkPos(watch.x, watch.z), REACH + 1);
        }
        int budget = 6;
        for (int ring = 0; ring <= REACH && budget > 0; ring++) {
            for (int dx = -ring; dx <= ring && budget > 0; dx++) {
                for (int dz = -ring; dz <= ring && budget > 0; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    long key = ChunkPos.pack(watch.x + dx, watch.z + dz);
                    if (watch.sent.contains(key) && !(watch.changed.contains(key) && now % 5 == 0)) {
                        continue;
                    }
                    LevelChunk chunk = level.getChunkSource().getChunkNow(watch.x + dx, watch.z + dz);
                    if (chunk == null) {
                        continue;
                    }
                    watch.sent.add(key);
                    watch.changed.remove(key);
                    budget--;
                    ByteBuf bytes = Unpooled.buffer();
                    ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(new RegistryFriendlyByteBuf(bytes, level.registryAccess()),
                            new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
                    JsonObject json = Message.json("realm_chunk");
                    json.addProperty("realm", watch.id());
                    send(player, json, bytes);
                }
            }
        }
        if (now % 2 == 0) {
            entities(player, watch, level, now);
        }
    }

    /** Those near the exit, with what makes them look as they do. */
    private static void entities(ServerPlayer player, Watch watch, ServerLevel level, long now) {
        double x = watch.x * 16 + 8, z = watch.z * 16 + 8;
        List<Entity> there = new ArrayList<>();
        for (Entity entity : level.getEntities((Entity) null, new AABB(x - 48, level.getMinY(), z - 48, x + 48, level.getMaxY(), z + 48), one -> one != player && !one.isSpectator())) {
            if (there.size() < 60) {
                there.add(entity);
            }
        }
        JsonObject json = Message.json("realm_entities");
        json.addProperty("realm", watch.id());
        json.addProperty("rain", level.getRainLevel(1));
        json.addProperty("thunder", level.getThunderLevel(1));
        Set<Integer> ids = new HashSet<>();
        there.forEach(entity -> ids.add(entity.getId()));
        JsonArray gone = new JsonArray();
        watch.entities.stream().filter(id -> !ids.contains(id)).forEach(gone::add);
        json.add("gone", gone);
        ByteBuf bytes = Unpooled.buffer();
        RegistryFriendlyByteBuf out = new RegistryFriendlyByteBuf(bytes, level.registryAccess());
        out.writeVarInt(there.size());
        for (Entity entity : there) {
            boolean fresh = !watch.entities.contains(entity.getId());
            out.writeVarInt(entity.getId());
            out.writeVarInt(BuiltInRegistries.ENTITY_TYPE.getId(entity.getType()));
            out.writeUUID(entity.getUUID());
            out.writeDouble(entity.getX());
            out.writeDouble(entity.getY());
            out.writeDouble(entity.getZ());
            out.writeFloat(entity.getYRot());
            out.writeFloat(entity.getXRot());
            out.writeFloat(entity.getYHeadRot());
            var values = fresh || (now + entity.getId()) % 20 < 2 ? entity.getEntityData().getNonDefaultValues() : null;
            out.writeBoolean(values != null);
            if (values != null) {
                ClientboundSetEntityDataPacket.STREAM_CODEC.encode(out, new ClientboundSetEntityDataPacket(entity.getId(), values));
            }
        }
        watch.entities.clear();
        watch.entities.addAll(ids);
        send(player, json, bytes);
    }

    /** A block changed: those who see it through a portal get it again. */
    public static void changed(Level level, BlockPos pos) {
        if (watches.isEmpty() || level.isClientSide()) {
            return;
        }
        String dimension = name(level);
        long key = ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4);
        for (Map<String, Watch> own : watches.values()) {
            for (Watch watch : own.values()) {
                if (watch.dimension.equals(dimension) && watch.sent.contains(key)) {
                    watch.changed.add(key);
                }
            }
        }
    }

    /** For the tests: how many lead somewhere. */
    public static int open() {
        return ways.size();
    }

    /** The holes in what is solid, on each side: the client and the server find the same. */
    public static final class Holes {
        static volatile Map<String, List<Gate>> server = Map.of();
        public static volatile Map<String, List<Gate>> client = Map.of();

        private Holes() {}

        /** The shape of a block at its place in the world, without what a portal opens for this entity's box. */
        public static VoxelShape cut(Level level, BlockPos pos, VoxelShape shape, AABB box) {
            Map<String, List<Gate>> all = level.isClientSide() ? client : server;
            if (all.isEmpty() || shape.isEmpty()) {
                return shape;
            }
            for (Gate gate : all.getOrDefault(name(level), List.of())) {
                double cx = pos.getX() + 0.5 - gate.at()[0], cy = pos.getY() + 0.5 - gate.at()[1], cz = pos.getZ() + 0.5 - gate.at()[2];
                double reach = Math.max(gate.wide(), gate.high()) + 3;
                if (cx * cx + cy * cy + cz * cz > reach * reach) {
                    continue;
                }
                Vec3 middle = box.getCenter();
                double front = gate.before(middle.x, middle.y, middle.z);
                double depth = front(gate, cx, cy, cz);
                // for who stands in the opening, near its plane: what is on the plane, or behind it
                if (Math.abs(front) > 1.6 || !within(gate, middle, 0.15) || Math.abs(depth) > 2.6 || depth > 0.45 && front > 0.3) {
                    continue;
                }
                double[] low = new double[3], high = new double[3];
                for (int k = 0; k < 3; k++) {
                    double r = Math.abs(gate.right()[k]) * gate.wide() + Math.abs(gate.up()[k]) * gate.high() + Math.abs(gate.front()[k]) * 2.5;
                    low[k] = gate.at()[k] - r;
                    high[k] = gate.at()[k] + r;
                }
                VoxelShape hole = Shapes.create(low[0] - pos.getX(), low[1] - pos.getY(), low[2] - pos.getZ(), high[0] - pos.getX(), high[1] - pos.getY(), high[2] - pos.getZ());
                shape = Shapes.join(shape, hole, BooleanOp.ONLY_FIRST);
                if (shape.isEmpty()) {
                    return shape;
                }
            }
            return shape;
        }

        private static double front(Gate gate, double x, double y, double z) {
            return x * gate.front()[0] + y * gate.front()[1] + z * gate.front()[2];
        }

        private static boolean within(Gate gate, Vec3 p, double margin) {
            double x = p.x - gate.at()[0], y = p.y - gate.at()[1], z = p.z - gate.at()[2];
            return Math.abs(x * gate.right()[0] + y * gate.right()[1] + z * gate.right()[2]) < gate.wide() + margin
                    && Math.abs(x * gate.up()[0] + y * gate.up()[1] + z * gate.up()[2]) < gate.high() + margin;
        }
    }
}
