package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.mixin.CameraAccessor;
import blendermine.client.mixin.GameRendererAccessor;
import blendermine.client.mixin.LightmapRenderStateExtractorAccessor;
import blendermine.client.mixin.MinecraftAccessor;
import blendermine.core.link.Message;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.phys.Vec3;

/**
 * A part of the world that the player does not have: another dimension, or a place too far away, around the exit of a portal. It is a
 * second world of the game, with its own sections, that only {@link Views} draws; the server sends its chunks (see {@code Portals}).
 */
public final class Realm {
    /** How far it goes, in chunks. */
    public static final int DISTANCE = 6;

    private static volatile Realm active;

    final String id, dimension;
    final int x, z;
    private final ClientLevel level;
    private final LevelRenderer renderer;
    private final LevelExtractor extractor;
    private final EnvironmentAttributeProbe probe = new EnvironmentAttributeProbe();
    /** As they came: the game gets them at once when the player goes there. */
    private final Map<Long, ClientboundLevelChunkWithLightPacket> chunks = new LinkedHashMap<>();
    private final Map<Integer, Double[]> goals = new HashMap<>();
    /** When it was last looked at. */
    long used = System.nanoTime();
    private Vec3 eyes;
    private boolean closed;

    Realm(Message message) {
        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener connection = mc.getConnection();
        id = message.string("realm");
        dimension = message.string("dimension");
        x = message.integer("x");
        z = message.integer("z");
        eyes = new Vec3(x * 16 + 8, 64, z * 16 + 8);
        CommonPlayerSpawnInfo info = CommonPlayerSpawnInfo.STREAM_CODEC.decode(new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(message.bytes()), connection.registryAccess()));
        renderer = new LevelRenderer(mc.getEntityRenderDispatcher(), mc.getBlockEntityRenderDispatcher(), mc.getModelManager(), mc.getTextureManager(), mc.getAtlasManager(),
                mc.getShaderManager(), mc.gameRenderer, mc.getWindow().getWidth(), mc.getWindow().getHeight());
        extractor = new LevelExtractor(mc, mc.gameRenderer.gameRenderState().levelRenderState, renderer);
        ClientLevel.ClientLevelData data = new ClientLevel.ClientLevelData(mc.level.getLevelData().getDifficulty(), mc.level.getLevelData().isHardcore(), info.isFlat());
        level = new ClientLevel(connection, data, info.dimension(), info.dimensionType(), DISTANCE, DISTANCE, extractor, info.isDebug(), info.seed(), info.seaLevel());
        level.getChunkSource().updateViewCenter(x, z);
        inside(() -> extractor.setLevel(level)); // Sodium looks at the renderer of the moment
        BlenderMine.LOG.info("A portal opens on {}", id);
    }

    private void inside(Runnable what) {
        Runnable home = enter(Minecraft.getInstance());
        try {
            what.run();
        } finally {
            home.run();
        }
    }

    /** The one whose world is there instead of the player's, for a moment; or null. */
    public static Realm active() {
        return active;
    }

    /** What is near the exit has come. */
    boolean ready() {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!chunks.containsKey(ChunkPos.pack(x + dx, z + dz))) {
                    return false;
                }
            }
        }
        return !closed;
    }

    public int count() {
        return chunks.size();
    }

    /** What is drawn of it, in words: for the tests. */
    public String drawn() {
        String[] out = {""};
        inside(() -> out[0] = extractor.sectionStatistics());
        return out[0];
    }

    public int creatures() {
        return level.getEntityCount();
    }

    void chunk(Message message) {
        Minecraft mc = Minecraft.getInstance();
        ClientboundLevelChunkWithLightPacket packet = ClientboundLevelChunkWithLightPacket.STREAM_CODEC.decode(new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(message.bytes()),
                mc.getConnection().registryAccess()));
        chunks.put(ChunkPos.pack(packet.x(), packet.z()), packet);
        Runnable home = enter(mc);
        try {
            level.getChunkSource().replaceWithPacketData(packet.x(), packet.z(), packet.chunkData());
            level.queueLightUpdate(() -> light(packet));
        } finally {
            home.run();
        }
    }

    /** As the game does with the light of a chunk. */
    private void light(ClientboundLevelChunkWithLightPacket packet) {
        LevelLightEngine engine = level.getChunkSource().getLightEngine();
        ClientboundLightUpdatePacketData data = packet.lightData();
        layer(engine, LightLayer.SKY, packet.x(), packet.z(), data.skyYMask(), data.emptySkyYMask(), data.skyUpdates().iterator());
        layer(engine, LightLayer.BLOCK, packet.x(), packet.z(), data.blockYMask(), data.emptyBlockYMask(), data.blockUpdates().iterator());
        engine.setLightEnabled(new ChunkPos(packet.x(), packet.z()), true);
        LevelChunk chunk = level.getChunkSource().getChunk(packet.x(), packet.z(), false);
        if (chunk != null) {
            for (int i = 0; i < chunk.getSections().length; i++) {
                engine.updateSectionStatus(SectionPos.of(chunk.getPos(), level.getSectionYFromSectionIndex(i)), chunk.getSections()[i].hasOnlyAir());
            }
            level.setSectionRangeDirty(packet.x() - 1, level.getMinSectionY(), packet.z() - 1, packet.x() + 1, level.getMaxSectionY(), packet.z() + 1);
        }
        SodiumLink.lit(level, packet.x(), packet.z());
    }

    private static void layer(LevelLightEngine engine, LightLayer layer, int x, int z, java.util.BitSet some, java.util.BitSet none, Iterator<byte[]> updates) {
        for (int i = 0; i < engine.getLightSectionCount(); i++) {
            if (some.get(i) || none.get(i)) {
                engine.queueSectionData(layer, SectionPos.of(x, engine.getMinLightSection() + i, z), some.get(i) ? new DataLayer(updates.next().clone()) : new DataLayer());
            }
        }
    }

    /** The creatures near the exit, as they are now. */
    void entities(Message message) {
        Minecraft mc = Minecraft.getInstance();
        level.setRainLevel(message.number("rain", 0));
        level.setThunderLevel(message.number("thunder", 0));
        message.json.getAsJsonArray("gone").forEach(id -> {
            level.removeEntity(id.getAsInt(), Entity.RemovalReason.DISCARDED);
            goals.remove(id.getAsInt());
        });
        RegistryFriendlyByteBuf in = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(message.bytes()), mc.getConnection().registryAccess());
        int count = in.readVarInt();
        for (int i = 0; i < count; i++) {
            int number = in.readVarInt(), type = in.readVarInt();
            UUID uuid = in.readUUID();
            double px = in.readDouble(), py = in.readDouble(), pz = in.readDouble();
            float yaw = in.readFloat(), pitch = in.readFloat(), head = in.readFloat();
            Entity entity = level.getEntity(number);
            if (entity == null) {
                var kind = BuiltInRegistries.ENTITY_TYPE.byId(type);
                PlayerInfo player = mc.getConnection().getPlayerInfo(uuid);
                entity = player != null ? new RemotePlayer(level, player.getProfile()) : kind.create(level, EntitySpawnReason.LOAD);
                if (entity != null) {
                    entity.setId(number);
                    entity.setUUID(uuid);
                    entity.snapTo(px, py, pz, yaw, pitch);
                    entity.setYHeadRot(head);
                    level.addEntity(entity);
                }
            }
            goals.put(number, new Double[] {px, py, pz, (double) yaw, (double) pitch, (double) head});
            if (in.readBoolean()) {
                ClientboundSetEntityDataPacket data = ClientboundSetEntityDataPacket.STREAM_CODEC.decode(in);
                if (entity != null) {
                    entity.getEntityData().assignValues(data.packedItems());
                }
            }
        }
    }

    /** Every tick of the game. */
    void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        level.setTimeFromServer(mc.level.getGameTime());
        probe.tick(level, eyes);
        List<Entity> all = new ArrayList<>();
        level.entitiesForRendering().forEach(all::add);
        for (Entity entity : all) {
            Double[] goal = goals.get(entity.getId());
            if (goal == null) {
                continue;
            }
            entity.tickCount++;
            entity.setOldPosAndRot();
            entity.setPos(entity.getX() + (goal[0] - entity.getX()) * 0.5, entity.getY() + (goal[1] - entity.getY()) * 0.5, entity.getZ() + (goal[2] - entity.getZ()) * 0.5);
            entity.setYRot(net.minecraft.util.Mth.rotLerp(0.5F, entity.getYRot(), goal[3].floatValue()));
            entity.setXRot(goal[4].floatValue());
            if (entity instanceof LivingEntity living) {
                living.yBodyRotO = living.yBodyRot;
                living.yHeadRotO = living.yHeadRot;
                living.yBodyRot = entity.getYRot();
                living.yHeadRot = net.minecraft.util.Mth.rotLerp(0.5F, living.yHeadRot, goal[5].floatValue());
                living.calculateEntityAnimation(false);
            }
        }
    }

    /** The game has this world instead of its own until what is returned is run. */
    Runnable enter(Minecraft mc) {
        ClientLevel world = mc.level;
        LevelRenderer sections = mc.levelRenderer;
        LevelExtractor lists = mc.levelExtractor;
        Realm outer = active;
        MinecraftAccessor game = (MinecraftAccessor) mc;
        CameraAccessor camera = (CameraAccessor) mc.gameRenderer.mainCamera();
        EnvironmentAttributeProbe air = mc.gameRenderer.mainCamera().attributeProbe();
        LightmapRenderStateExtractorAccessor light = (LightmapRenderStateExtractorAccessor) ((GameRendererAccessor) mc.gameRenderer).blendermine$lights();
        active = this;
        mc.level = level;
        game.blendermine$renderer(renderer);
        game.blendermine$extractor(extractor);
        mc.gameRenderer.setLevel(level);
        camera.blendermine$probe(probe);
        light.blendermine$update(true);
        return () -> {
            active = outer;
            mc.level = world;
            game.blendermine$renderer(sections);
            game.blendermine$extractor(lists);
            mc.gameRenderer.setLevel(world);
            camera.blendermine$probe(air);
            light.blendermine$update(true); // that of the game, again
        };
    }

    /** Before it is drawn, inside of {@link #enter}. */
    void prepare(Vec3 from) {
        used = System.nanoTime();
        if (eyes.distanceToSqr(from) > 64 * 64) {
            probe.reset();
            probe.tick(level, from);
        }
        eyes = from;
        for (int i = 0; i < 6; i++) { // the light of a few dozen chunks at a time
            level.update();
        }
    }

    /** After a frame. */
    void ended() {
        renderer.endFrame();
    }

    /** The player is there now: the game has at once what is known of it. */
    void give(Minecraft mc) {
        mc.level.getChunkSource().updateViewCenter(mc.player.chunkPosition().x(), mc.player.chunkPosition().z());
        for (ClientboundLevelChunkWithLightPacket packet : chunks.values()) {
            mc.getConnection().handleLevelChunkWithLight(packet);
        }
        BlenderMine.LOG.info("Through the portal: {} chunks are there already", chunks.size());
    }

    boolean holds(double px, double pz) {
        return Math.abs((int) Math.floor(px / 16) - x) <= 1 && Math.abs((int) Math.floor(pz / 16) - z) <= 1;
    }

    void close() {
        if (!closed) {
            closed = true;
            inside(() -> extractor.setLevel(null));
            renderer.close();
            try {
                level.close();
            } catch (java.io.IOException e) {
                BlenderMine.LOG.warn("The other side of a portal is not closed", e);
            }
        }
    }
}
