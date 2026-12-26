package blendermine.client.bridge;

import blendermine.BlenderMine;
import blendermine.client.mixin.RenderSectionRegionAccessor;
import blendermine.client.mixin.SpriteContentsAccessor;
import blendermine.client.mixin.TextureAtlasAccessor;
import blendermine.client.render.GameView;
import blendermine.client.render.Picture;
import blendermine.client.render.WaterMesh;
import blendermine.client.render.WaterRenderer;
import blendermine.client.screen.BlenderScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.water.Shore;
import blendermine.core.water.Water;
import blendermine.core.water.WaterState;
import blendermine.core.world.SceneEntry;
import blendermine.water.Waters;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4fc;

/**
 * The world around the player, for Blender: the very surfaces Minecraft draws (its own section compiler makes them, so
 * resource packs, fluids and biome colours are right), its sun and its sky. Sent section by section, the nearest first,
 * and again when blocks change. Runs only while Blender shows it.
 */
public final class WorldFeed {
    public static final WorldFeed INSTANCE = new WorldFeed();

    /** Farther than this, what neither the sky nor a lamp lights (caves) is left out. */
    private static final int DARK = 24;
    /** Farther than this, leaves have no holes: there are hundreds of thousands of them in a forest, and their shadows are slow. */
    private static final int FINE = 16;
    /** The three layers of Minecraft, then leaves with holes, then the water that the scene changes. */
    private static final int KINDS = 5, LEAVES = 3, WATER = 4;
    /** Bytes of each corner of the water for a flood. */
    private static final int FLOOD = 28;
    private static final int PER_TICK = 8, BUSY = 24, UNREAD = 3, BATCH = 1 << 20;
    /** A scene this far, or in another dimension, is put aside: Blender's numbers are precise near its origin only. */
    private static final double FAR = 1024;
    private static final CardinalLighting EVEN = new CardinalLighting(1, 1, 1, 1, 1, 1);

    /** @param dark some of it was left out because it is far and dark */
    private record Known(boolean near, boolean dark, boolean fine, boolean leaves, int hash) {}

    private record Built(int generation, long section, boolean near, boolean dark, boolean fine, boolean leaves, int[] counts, byte[] data, int hash) {
        Built(int generation, long section, boolean near) {
            this(generation, section, near, false, true, false, new int[KINDS], new byte[0], 0);
        }
    }

    /** What the worker does now, for {@link #hidesLeaves}. */
    private static final class Work {
        static volatile Thread thread;
        static boolean full, leaves;
    }

    /** Between leaves without holes, nothing is seen. Asked by every thread that builds sections, true on ours only. */
    public static boolean hidesLeaves() {
        if (Thread.currentThread() != Work.thread) {
            return false;
        }
        Work.leaves = true;
        return Work.full;
    }

    private int radius;
    private Studio studio;
    private int generation;
    private ClientLevel level;
    private Object atlas;
    /** This dimension has a sky that gives light. */
    private volatile boolean skylit = true;
    private String place = "";
    /** Blender's axes of the scene -> the world. */
    private Matrix4d sceneToWorld = new Matrix4d();
    private final Long2ObjectMap<Known> known = new Long2ObjectOpenHashMap<>();
    private final LongSet dirty = new LongOpenHashSet(), busy = new LongOpenHashSet();
    private final LongArrayList wanted = new LongArrayList();
    private long center = Long.MIN_VALUE;
    private int tick, batches, read;
    /** The corner of the section the blocks are counted from; the creatures too. */
    private BlockPos origin = BlockPos.ZERO;
    private final Creatures creatures = new Creatures();
    private final LightVolume light = new LightVolume();
    private final HullFeed hulls = new HullFeed();
    private boolean lightChanged;
    /** Messages about creatures, for the tests. */
    public int posted;
    private boolean complete;
    private final Queue<Built> built = new ConcurrentLinkedQueue<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new WaterMesh.Raw(task, "Blenmine world");
        Work.thread = thread;
        return thread;
    });
    private SectionBufferBuilderPack buffers;
    private SectionCompiler compiler, plain;
    /** Where leaves are in the block textures, in squares of 16 pixels. */
    private volatile boolean[][] leafy = new boolean[0][], wet = new boolean[0][];
    private double[] sky = new double[0];
    private final Vector3f skyColor = new Vector3f();

    private WorldFeed() {}

    // ---------------------------------------------------------------- state

    /** How far Blender shows the world, in blocks; 0 when it does not. */
    public int reach() {
        return radius * 16;
    }

    BlockPos origin() {
        return origin;
    }

    /** Blender has everything around the player, a first time. */
    public boolean complete() {
        return complete;
    }

    /** How much of it Blender has, from 0 to 1. */
    public float progress() {
        int missing = wanted.size() + busy.size() + built.size();
        return known.isEmpty() ? 0 : (float) known.size() / (known.size() + missing);
    }

    /** The way from the axes of Blender's scene to those of the world. */
    public Matrix4d sceneToWorld() {
        return sceneToWorld;
    }

    /** x, y, z of Blender are x, -z, y here. */
    private static Matrix4d axes() {
        return new Matrix4d().m00(1).m11(0).m12(-1).m21(1).m22(0);
    }

    public static Matrix4d sceneToWorld(SceneEntry entry) {
        return new Matrix4d().translation(entry.x(), entry.y(), entry.z()).rotateY(Math.toRadians(-entry.yaw())).scale(entry.scale()).mul(axes());
    }

    public void want(Studio studio, int radius, boolean fresh) {
        this.studio = studio;
        if (radius == 0) {
            stop();
            studio.post(Message.of(Message.json("mc_clear")));
            return;
        }
        if (fresh) {
            place = "";
        }
        this.radius = radius;
        center = Long.MIN_VALUE;
    }

    /** Blender is gone, or no longer wants the world. */
    public void stop() {
        radius = 0;
        place = "";
        generation++;
        known.clear();
        dirty.clear();
        busy.clear();
        wanted.clear();
        built.clear();
        complete = false;
        level = null;
    }

    public void acknowledged() {
        read++;
    }

    /** Something changed in a section. */
    public void changed(int x, int y, int z) {
        if (radius > 0) {
            dirty.add(SectionPos.asLong(x, y, z));
            lightChanged = true;
        }
    }

    // ---------------------------------------------------------------- every tick

    public void tick(Minecraft mc) {
        if (radius == 0 || studio == null || !studio.running() || mc.level == null || mc.player == null) {
            return;
        }
        if (BlenderScreen.active() == null && !GameView.INSTANCE.wanted() && !Picture.busy() && !blendermine.client.PhotoMode.needsWorld()) {
            return; // nobody looks at it: Blender would draw its views for nothing. What changes is sent when someone does
        }
        Vec3 eyes = mc.player.getEyePosition();
        settle(mc, eyes);
        if (tick++ % 10 == 0) {
            sky(mc);
        }
        if (tick % 2 == 0) {
            creatures.update(mc, eyes, origin, radius * 16, message -> {
                posted++;
                studio.post(message);
            });
        }
        // light spreads a few ticks after its source; the objects may have moved too
        if (tick % 5 == 0 && lightChanged || tick % 20 == 0) {
            lightChanged = false;
            ClientScene scene = studio.current();
            Message message = light.update(mc.level, place.startsWith("far") ? null : scene, sceneToWorld, origin, eyes);
            if (message != null) {
                studio.post(message);
            }
        }
        Message closed = place.startsWith("far") ? null : hulls.update(mc.level, studio.current(), origin, eyes);
        if (closed != null) {
            studio.post(closed);
        }
        search(mc.level, eyes);
        compile(mc.level, eyes);
        send();
    }

    /** Where the world goes in the scene of Blender. */
    private void settle(Minecraft mc, Vec3 eyes) {
        ClientScene scene = studio.current();
        SceneEntry entry = scene == null ? null : scene.entry();
        String dimension = mc.level.dimension().identifier().toString();
        boolean here = entry != null && entry.dimension().equals(dimension) && entry.distanceTo(eyes.x, eyes.y, eyes.z) < FAR;
        String now = here ? entry.id() + entry.x() + "/" + entry.y() + "/" + entry.z() + "/" + entry.yaw() + "/" + entry.scale() : "far " + dimension;
        TextureAtlas blocks = (TextureAtlas) mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        Object textures = ((TextureAtlasAccessor) blocks).blendermine$sprites();
        if (now.equals(place) && level == mc.level && atlas == textures) {
            return;
        }
        int wantedRadius = radius;
        stop();
        radius = wantedRadius;
        level = mc.level;
        skylit = level.dimensionType().hasSkyLight();
        atlas = textures;
        place = now;
        compiler = new SectionCompiler(false, true, mc.getModelManager().getBlockStateModelSet(), mc.getModelManager().getFluidStateModelSet(), mc.getBlockColors());
        plain = new SectionCompiler(false, false, mc.getModelManager().getBlockStateModelSet(), mc.getModelManager().getFluidStateModelSet(), mc.getBlockColors());
        BlockPos base = here ? BlockPos.containing(entry.x(), entry.y(), entry.z()) : BlockPos.containing(eyes);
        base = new BlockPos(base.getX() & ~15, base.getY() & ~15, base.getZ() & ~15);
        origin = base;
        creatures.forget();
        light.forget();
        hulls.forget();
        Matrix4d axes = axes();
        sceneToWorld = here ? sceneToWorld(entry) : new Matrix4d().translation(base.getX() - 5000, base.getY(), base.getZ()).mul(axes);
        Matrix4d root = sceneToWorld.invert(new Matrix4d()).translate(base.getX(), base.getY(), base.getZ()).mul(axes);
        leafy = squares(blocks, "leaves");
        wet = squares(blocks, "block/water_");
        studio.post(atlas(blocks));
        JsonObject json = Message.json("mc_world");
        json.addProperty("fresh", true);
        json.add("matrix", rows(root));
        JsonArray array = new JsonArray();
        array.add(base.getX());
        array.add(base.getY());
        array.add(base.getZ());
        json.add("base", array);
        studio.post(Message.of(json));
        sky = new double[0];
        tick = 0;
        read = batches;
    }

    public static JsonArray rows(Matrix4d m) {
        JsonArray rows = new JsonArray();
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                rows.add(m.get(column, row));
            }
        }
        return rows;
    }

    /** Where the textures with such a name are. */
    private static boolean[][] squares(TextureAtlas atlas, String name) {
        TextureAtlasAccessor access = (TextureAtlasAccessor) atlas;
        int width = access.blendermine$width(), height = access.blendermine$height();
        boolean[][] squares = new boolean[height / 16 + 1][width / 16 + 1];
        for (TextureAtlasSprite sprite : access.blendermine$sprites().values()) {
            if (sprite.contents().name().getPath().contains(name)) {
                for (int y = (int) (sprite.getV0() * height / 16); y < sprite.getV1() * height / 16; y++) {
                    for (int x = (int) (sprite.getU0() * width / 16); x < sprite.getU1() * width / 16; x++) {
                        squares[y][x] = true;
                    }
                }
            }
        }
        return squares;
    }

    private static boolean isIn(boolean[][] squares, ByteBuffer in, int quad, int size) {
        float u = (in.getFloat(quad * 4 * size + 16) + in.getFloat((quad * 4 + 2) * size + 16)) / 2;
        float v = (in.getFloat(quad * 4 * size + 20) + in.getFloat((quad * 4 + 2) * size + 20)) / 2;
        int y = (int) (v * (squares.length - 1)), x = squares.length == 0 ? 0 : (int) (u * (squares[0].length - 1));
        return y >= 0 && y < squares.length && x >= 0 && x < squares[y].length && squares[y][x];
    }

    /** The block textures, where Minecraft has them in its own image. First frame of those that are animated. */
    private static Message atlas(TextureAtlas atlas) {
        TextureAtlasAccessor access = (TextureAtlasAccessor) atlas;
        int width = access.blendermine$width(), height = access.blendermine$height();
        byte[] pixels = new byte[width * height * 4];
        ByteBuffer out = ByteBuffer.wrap(pixels).order(ByteOrder.LITTLE_ENDIAN);
        for (TextureAtlasSprite sprite : access.blendermine$sprites().values()) {
            SpriteContents contents = sprite.contents();
            NativeImage image = ((SpriteContentsAccessor) contents).blendermine$image();
            int left = Math.round(sprite.getU0() * width), top = Math.round(sprite.getV0() * height);
            for (int y = 0; y < contents.height(); y++) {
                for (int x = 0; x < contents.width(); x++) {
                    int column = left + x, row = height - 1 - top - y;
                    if (column < width && row >= 0) {
                        int argb = image.getPixel(x, y);
                        out.putInt((row * width + column) * 4, argb & 0xFF00FF00 | (argb & 0xFF) << 16 | argb >> 16 & 0xFF);
                    }
                }
            }
        }
        JsonObject json = Message.json("mc_atlas");
        json.addProperty("width", width);
        json.addProperty("height", height);
        return Message.of(json, pixels);
    }

    /** Lists the sections around the player that Blender does not have, the nearest first. */
    private void search(ClientLevel level, Vec3 eyes) {
        long middle = SectionPos.asLong(BlockPos.containing(eyes));
        if (middle == center && tick % 10 != 0) {
            return;
        }
        center = middle;
        wanted.clear();
        int cx = SectionPos.x(middle), cy = SectionPos.y(middle), cz = SectionPos.z(middle), reach = radius + 1;
        for (int x = cx - reach; x <= cx + reach; x++) {
            for (int z = cz - reach; z <= cz + reach; z++) {
                if ((x - cx) * (x - cx) + (z - cz) * (z - cz) > reach * reach + 1 || !loaded(level, x, z)) {
                    continue;
                }
                LevelChunk chunk = level.getChunk(x, z);
                Deluge.Result deluge = WaterRenderer.deluge(level, x, z);
                long wets = deluge == null ? 0 : deluge.sections(x, z, level.getMinSectionY()); // a wave may fill the air
                for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
                    long section = SectionPos.asLong(x, y, z);
                    Known has = known.get(section);
                    if (busy.contains(section)) {
                        continue;
                    }
                    if (chunk.getSection(chunk.getSectionIndexFromSectionY(y)).hasOnlyAir() && (wets >> y - level.getMinSectionY() & 1) == 0) {
                        dirty.remove(section);
                        if (has != null) {
                            known.remove(section);
                            built.add(new Built(generation, section, true));
                        }
                    } else if (has == null || dirty.contains(section) || has.dark && !has.near && near(section, eyes, DARK)
                            || has.leaves && (has.fine ? !near(section, eyes, FINE + 12) : near(section, eyes, FINE))) {
                        wanted.add(section);
                    }
                }
            }
        }
        wanted.sort((a, b) -> Integer.compare(distance(a, cx, cy, cz), distance(b, cx, cy, cz)));
        LongArrayList gone = new LongArrayList();
        for (long section : known.keySet()) {
            int dx = SectionPos.x(section) - cx, dz = SectionPos.z(section) - cz;
            if (dx * dx + dz * dz > (reach + 2) * (reach + 2)) {
                gone.add(section);
            }
        }
        for (long section : gone) {
            known.remove(section);
            built.add(new Built(generation, section, true));
        }
        if (wanted.isEmpty() && busy.isEmpty() && built.isEmpty() && read >= batches && !known.isEmpty()) {
            if (!complete) {
                studio.post(Message.of(Message.json("mc_complete")));
            }
            complete = true;
        }
    }

    private static int distance(long section, int cx, int cy, int cz) {
        int x = SectionPos.x(section) - cx, y = SectionPos.y(section) - cy, z = SectionPos.z(section) - cz;
        return x * x + y * y + z * z;
    }

    private static boolean loaded(ClientLevel level, int x, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (level.getChunkSource().getChunk(x + dx, z + dz, ChunkStatus.FULL, false) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean near(long section, Vec3 eyes, int blocks) {
        double x = SectionPos.x(section) * 16 + 8 - eyes.x, y = SectionPos.y(section) * 16 + 8 - eyes.y, z = SectionPos.z(section) * 16 + 8 - eyes.z;
        return x * x + y * y + z * z < (blocks + 14) * (blocks + 14);
    }

    private void compile(ClientLevel level, Vec3 eyes) {
        if (batches - read >= UNREAD) {
            return; // Blender is behind
        }
        RenderRegionCache cache = new RenderRegionCache();
        boolean caves = level.dimensionType().hasSkyLight();
        for (int i = 0; i < PER_TICK && !wanted.isEmpty() && busy.size() < BUSY; i++) {
            long section = wanted.removeLong(0);
            if (!loaded(level, SectionPos.x(section), SectionPos.z(section))) {
                continue;
            }
            RenderSectionRegion region = cache.createRegion(level, section);
            ((RenderSectionRegionAccessor) region).blendermine$lighting(EVEN);
            boolean near = !caves || near(section, eyes, DARK), fine = near(section, eyes, FINE);
            dirty.remove(section);
            busy.add(section);
            int now = generation;
            SectionCompiler with = fine ? compiler : plain;
            TextureAtlasSprite water = ((TextureAtlas) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS))
                    .getSprite(Identifier.withDefaultNamespace("block/water_still"));
            WaterState state = Waters.at(level, SectionPos.x(section) * 16 + 8, SectionPos.z(section) * 16 + 8);
            Coast coast = new Coast(WaterRenderer.tile(level, SectionPos.x(section), SectionPos.z(section)),
                    WaterRenderer.deluge(level, SectionPos.x(section), SectionPos.z(section)), state == null ? 0 : state.get(Water.Key.FLOOD), state == null ? 0.7 : state.fade,
                    new float[] {water.getU0(), water.getV0(), water.getU1(), water.getV1()});
            worker.execute(() -> {
                try {
                    built.add(build(with, now, section, region, near, fine, coast));
                } catch (Throwable e) {
                    BlenderMine.LOG.warn("A part of the world cannot go to Blender", e);
                    built.add(new Built(now, section, near));
                }
            });
        }
    }

    // ---------------------------------------------------------------- on the worker

    /**
     * @param tile   how far the sea is, or null where its waves stay
     * @param deluge what they do, or null
     * @param flood  how far they go; {@code fade}, see {@link WaterState#fade}
     * @param still  where the texture of still water is
     */
    private record Coast(Flood.Tile tile, Deluge.Result deluge, float flood, double fade, float[] still) {}

    private Built build(SectionCompiler with, int generation, long section, RenderSectionRegion region, boolean near, boolean fine, Coast coast) {
        if (buffers == null) {
            buffers = new SectionBufferBuilderPack();
        }
        buffers.clearAll();
        Work.full = !fine;
        Work.leaves = false;
        SectionCompiler.Results results = with.compile(SectionPos.of(section), region, VertexSorting.DISTANCE_TO_ORIGIN, buffers);
        int[] counts = new int[KINDS];
        boolean dark = false;
        ByteArrayOutputStream out = new ByteArrayOutputStream(), leavesOut = new ByteArrayOutputStream(), waterOut = new ByteArrayOutputStream();
        ByteArrayOutputStream bedOut = new ByteArrayOutputStream();
        ByteBuffer beds = ByteBuffer.allocate(4 * 16).order(ByteOrder.LITTLE_ENDIAN);
        float[] bed = new float[4];
        boolean[][] squares = leafy, waves = wet;
        List<WaterMesh.Zone> waters = WaterRenderer.zones();
        boolean outside = skylit;
        for (ChunkSectionLayer layer : List.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT, ChunkSectionLayer.TRANSLUCENT)) {
            MeshData mesh = results.renderedLayers.get(layer);
            if (mesh == null) {
                continue;
            }
            ByteBuffer in = mesh.vertexBuffer().order(ByteOrder.nativeOrder());
            int size = mesh.drawState().format().getVertexSize(), quads = mesh.drawState().vertexCount() / 4;
            ByteBuffer corners = ByteBuffer.allocate(quads * 4 * 28).order(ByteOrder.LITTLE_ENDIAN);
            for (int quad = 0; quad < quads; quad++) {
                int lit = 0;
                for (int c = 0; c < 4; c++) {
                    lit |= in.getInt((quad * 4 + c) * size + 24);
                }
                if (!near && lit == 0) {
                    dark = true;
                    continue;
                }
                boolean leaf = fine && layer == ChunkSectionLayer.CUTOUT && isIn(squares, in, quad, size);
                boolean water = layer == ChunkSectionLayer.TRANSLUCENT && !waters.isEmpty() && isIn(waves, in, quad, size) && WaterMesh.whose(waters,
                        SectionPos.x(section) * 16 + (in.getFloat(quad * 4 * size) + in.getFloat((quad * 4 + 2) * size)) / 2,
                        SectionPos.z(section) * 16 + (in.getFloat(quad * 4 * size + 8) + in.getFloat((quad * 4 + 2) * size + 8)) / 2) >= 0;
                int begin = corners.position(), of = water ? block(region, section, in, quad * 4 * size, size) : 0;
                counts[leaf ? LEAVES : water ? WATER : layer.ordinal()]++;
                // the grass on the sides of a block is drawn over the earth, at the same place: Blender needs one in front
                float nx = 0, ny = 0, nz = 0;
                if (layer == ChunkSectionLayer.CUTOUT) {
                    int a = quad * 4 * size, b = a + size, d = a + 3 * size;
                    float ux = in.getFloat(b) - in.getFloat(a), uy = in.getFloat(b + 4) - in.getFloat(a + 4), uz = in.getFloat(b + 8) - in.getFloat(a + 8);
                    float vx = in.getFloat(d) - in.getFloat(a), vy = in.getFloat(d + 4) - in.getFloat(a + 4), vz = in.getFloat(d + 8) - in.getFloat(a + 8);
                    nx = uy * vz - uz * vy;
                    ny = uz * vx - ux * vz;
                    nz = ux * vy - uy * vx;
                    float scale = (fine ? 0.003F : 0.01F) / Math.max(1e-6F, (float) Math.sqrt(nx * nx + ny * ny + nz * nz));
                    nx *= scale;
                    ny *= scale;
                    nz *= scale;
                }
                for (int c = 0; c < 4; c++) {
                    int o = (quad * 4 + c) * size;
                    corners.putFloat(in.getFloat(o) + nx).putFloat(-in.getFloat(o + 8) - nz).putFloat(in.getFloat(o + 4) + ny);
                    corners.putFloat(in.getFloat(o + 16)).putFloat(1 - in.getFloat(o + 20));
                    // how much of the sky is seen goes in the alpha: Blender does not find it out by itself (see LightVolume)
                    float sky = Math.min(1, (in.getShort(o + 26) & 0xFFFF) / 240F), block = Math.min(1, (in.getShort(o + 24) & 0xFFFF) / 240F);
                    byte seen = (byte) Math.round(255 * (outside ? Math.max(0.03F, sky / (4 - 3 * sky)) : 0.35F));
                    float glow = (float) Math.sqrt(block / (4 - 3 * block)); // these bytes are sRGB
                    int r = in.get(o + 12) & 0xFF, g = in.get(o + 13) & 0xFF, b = in.get(o + 14) & 0xFF;
                    corners.put((byte) r).put((byte) g).put((byte) b).put(seen);
                    corners.put((byte) (r * glow)).put((byte) (g * glow * 0.9F)).put((byte) (b * glow * 0.78F)).put(water ? open(region, section, in, o, of, coast, bed) : seen);
                    if (water) {
                        beds.putFloat(bed[2]).putFloat(bed[3]).putFloat(bed[0]).putFloat(bed[1]);
                    }
                }
                if (water) {
                    bedOut.write(beds.array(), 0, beds.position());
                    beds.clear();
                }
                if (leaf || water) {
                    (leaf ? leavesOut : waterOut).write(corners.array(), begin, corners.position() - begin);
                    corners.position(begin);
                }
            }
            out.write(corners.array(), 0, corners.position());
        }
        results.release();
        BlockPos from = SectionPos.of(section).origin();
        // what a flood brings: after all the corners, seven more numbers for each of those of the water
        ByteBuffer face = ByteBuffer.allocate(4 * 28).order(ByteOrder.LITTLE_ENDIAN), more = ByteBuffer.allocate(4 * FLOOD).order(ByteOrder.LITTLE_ENDIAN);
        ByteArrayOutputStream floodOut = new ByteArrayOutputStream();
        byte[] bottoms = bedOut.toByteArray(), world = new byte[counts[WATER] * 4 * FLOOD];
        for (int i = 0; i < bottoms.length / 16; i++) { // for the water of the world: how deep it is, how near its shore; how far it may go down, and whether up too
            System.arraycopy(bottoms, i * 16, world, i * FLOOD, 8);
            System.arraycopy(bottoms, i * 16 + 8, world, i * FLOOD + 16, 8);
        }
        floodOut.writeBytes(world);
        float[] still = coast.still;
        WaterMesh.flood(region, from, waters, coast.tile, coast.deluge, 0, quad -> {
            int argb = BiomeColors.getAverageWaterColor(region, new BlockPos(from.getX() + (int) quad.x[0], from.getY(), from.getZ() + (int) quad.z[0]));
            face.clear();
            more.clear();
            float sky = quad.sky / 240F, lamp = quad.lamps / 240F, glow = (float) Math.sqrt(lamp / (4 - 3 * lamp));
            int seen = Math.round(255 * (outside ? Math.max(0.03F, sky / (4 - 3 * sky)) : 0.35F)), r = argb >> 16 & 255, g = argb >> 8 & 255, b = argb & 255;
            // seen from the dry side only
            float ax = quad.x[1] - quad.x[0], ay = quad.y[1] - quad.y[0], az = quad.z[1] - quad.z[0], bx = quad.x[2] - quad.x[0], by = quad.y[2] - quad.y[0], bz = quad.z[2] - quad.z[0];
            boolean turned = quad.wall && (ay * bz - az * by) * quad.nx + (az * bx - ax * bz) * quad.ny + (ax * by - ay * bx) * quad.nz < 0;
            for (int i = 0; i < 4; i++) {
                int c = turned ? 3 - i : i;
                float u = quad.wall && quad.nx != 0 ? quad.z[c] : quad.x[c], v = quad.wall && quad.ny == 0 ? quad.y[c] : quad.z[c];
                u = Math.min(1, u - (float) Math.floor(Math.min(quad.x[0], quad.x[2]) * (quad.wall && quad.nx != 0 ? 0 : 1) + (quad.wall && quad.nx != 0 ? Math.min(quad.z[0], quad.z[2]) : 0)));
                v = Math.min(1, v - (float) Math.floor(quad.wall && quad.ny == 0 ? Math.min(quad.y[0], quad.y[1]) : Math.min(quad.z[0], quad.z[2])));
                face.putFloat(quad.x[c]).putFloat(-quad.z[c]).putFloat(quad.wall ? quad.y[c] : quad.hold[c * 4] > -1e4F ? quad.hold[c * 4] : quad.sea);
                face.putFloat(still[0] + (still[2] - still[0]) * u).putFloat(1 - still[1] - (still[3] - still[1]) * v);
                face.put((byte) r).put((byte) g).put((byte) b).put((byte) seen);
                face.put((byte) (r * glow)).put((byte) (g * glow * 0.9F)).put((byte) (b * glow * 0.78F))
                        .put((byte) Math.round(255 * (quad.far[c] == Flood.NEVER ? 0 : WaterState.run(coast.flood, quad.far[c] / 2.0, coast.fade))));
                // in the axes of all the blocks
                float base = from.getY() - origin.getY();
                more.putFloat(quad.hold[c * 4] + base).putFloat(quad.hold[c * 4 + 1] + base).putFloat(quad.hold[c * 4 + 2]).putFloat(quad.hold[c * 4 + 3]);
                more.putFloat(quad.wall ? quad.sea + base : quad.floor + base).putFloat(quad.wall ? -2e5F : Math.min(quad.ceiling + base, 1e5F)).putFloat(quad.sea + base);
            }
            waterOut.write(face.array(), 0, face.capacity());
            floodOut.write(more.array(), 0, more.capacity());
            counts[WATER]++;
        });
        out.writeBytes(leavesOut.toByteArray());
        out.writeBytes(waterOut.toByteArray());
        out.writeBytes(floodOut.toByteArray());
        byte[] data = out.toByteArray();
        return new Built(generation, section, near, dark, fine, Work.leaves, counts, data, Arrays.hashCode(data));
    }

    /** The block of water that a face belongs to, in its section: x + 16 z. A side is between two blocks. */
    private static int block(RenderSectionRegion region, long section, ByteBuffer in, int face, int size) {
        float x = 0, z = 0, top = 0;
        for (int c = 0; c < 4; c++) {
            x += in.getFloat(face + c * size) / 4;
            top = Math.max(top, in.getFloat(face + c * size + 4));
            z += in.getFloat(face + c * size + 8) / 4;
        }
        int y = SectionPos.y(section) * 16 + (int) Math.floor(top - 0.01F), bx = 0, bz = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (float near : new float[] {-0.1F, 0.1F}) {
            bx = Math.clamp((int) Math.floor(x + near), 0, 15);
            bz = Math.clamp((int) Math.floor(z + near), 0, 15);
            if (!region.getFluidState(pos.set(SectionPos.x(section) * 16 + bx, y, SectionPos.z(section) * 16 + bz)).isEmpty()) {
                break;
            }
        }
        return bx + 16 * bz;
    }

    /**
     * How open the water is at a corner of its surface (see {@link Shore}).
     *
     * @param of the block of the face, as in {@link WaterMesh}: all its corners go up with the wave, or none, else a face of the
     *           shore would hang from the wave to the ground
     */
    private static byte open(RenderSectionRegion region, long section, ByteBuffer in, int corner, int of, Coast coast, float[] bed) {
        bed[0] = 0;
        bed[1] = 1;
        bed[2] = 3;
        bed[3] = 0;
        float y = in.getFloat(corner + 4);
        int x = SectionPos.x(section) * 16 + Math.round(in.getFloat(corner)), z = SectionPos.z(section) * 16 + Math.round(in.getFloat(corner + 8));
        if (y - Math.floor(y) < 0.05) {
            return 0;
        }
        int height = SectionPos.y(section) * 16 + (int) Math.floor(y);
        Shore.Blocks around = Waters.blocks(region, height);
        bed[0] = Shore.fall(around, x, z);
        bed[2] = 0;
        for (int i = 0; i < 4; i++) {
            int deep = around.deep(x - (i & 1), z - (i >> 1));
            bed[2] += deep / 4F;
            bed[3] = deep == 0 ? 1 : bed[3];
        }
        if (coast.tile != null && !coast.tile.empty()) { // high waves go past the shore: see WaterState.open
            int tx = Math.floorMod(SectionPos.x(section) * 16, Flood.TILE), tz = Math.floorMod(SectionPos.z(section) * 16, Flood.TILE);
            int dx = x - SectionPos.x(section) * 16, dz = z - SectionPos.z(section) * 16, far = coast.tile.far(tx + dx, tz + dz);
            int blockX = SectionPos.x(section) * 16 + (of & 15), blockZ = SectionPos.z(section) * 16 + (of >> 4);
            int column = coast.deluge == null ? -1 : coast.deluge.column(blockX, blockZ);
            if (far != Flood.NEVER && column >= 0 && coast.deluge.sea[column] && coast.tile.sea(tx + (of & 15), tz + (of >> 4)) == height) {
                bed[1] = 0;
                return (byte) Math.round(255 * WaterState.run(coast.flood, far / 2.0, coast.fade));
            }
            if (far != Flood.NEVER && column >= 0 && coast.deluge.over(blockX, height, blockZ)) { // a pond: see WaterState.calm
                return (byte) Math.round(255 * Shore.corner(Waters.blocks(region, height), x, z) * (1 - WaterState.run(coast.flood, far / 2.0, coast.fade)));
            }
        }
        return (byte) Math.round(255 * Shore.corner(Waters.blocks(region, height), x, z));
    }

    // ---------------------------------------------------------------- sending

    private void send() {
        while (!built.isEmpty() && batches - read < UNREAD) {
            JsonArray items = new JsonArray();
            ByteArrayOutputStream blob = new ByteArrayOutputStream();
            for (Built next = built.poll(); next != null; next = blob.size() < BATCH ? built.poll() : null) {
                if (next.generation != generation) {
                    continue;
                }
                busy.remove(next.section);
                Known before = known.get(next.section);
                boolean empty = next.data.length == 0;
                boolean same = before != null && before.hash == next.hash;
                if (next.hash != 0 || !empty) {
                    known.put(next.section, new Known(next.near, next.dark, next.fine, next.leaves, next.hash));
                } else if (next.dark || before != null) {
                    known.put(next.section, new Known(next.near, next.dark, next.fine, next.leaves, 0));
                }
                if (same) {
                    continue;
                }
                JsonArray item = new JsonArray();
                item.add(SectionPos.x(next.section));
                item.add(SectionPos.y(next.section));
                item.add(SectionPos.z(next.section));
                for (int count : next.counts) {
                    item.add(count);
                }
                items.add(item);
                blob.writeBytes(next.data);
            }
            if (!items.isEmpty()) {
                JsonObject json = Message.json("mc_sections");
                json.add("items", items);
                json.addProperty("batch", ++batches);
                studio.post(Message.of(json, blob.toByteArray()));
            }
        }
    }

    // ---------------------------------------------------------------- light

    /** For the parts of the sky that Blender has not drawn yet. */
    public Vector3f skyColor() {
        return skyColor;
    }

    private static double linear(double srgb) {
        return srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }

    private static double smooth(double from, double to, double x) {
        double t = Mth.clamp((x - from) / (to - from), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** The sun, or the moon, and the colours of the sky, when they changed enough to be worth a new image. */
    private void sky(Minecraft mc) {
        EnvironmentAttributeProbe probe = mc.gameRenderer.mainCamera().attributeProbe();
        Vector3fc up = probe.getValue(EnvironmentAttributes.SKY_COLOR, 1), fog = probe.getValue(EnvironmentAttributes.FOG_COLOR, 1);
        skyColor.set(up).lerp(fog, 0.35F);
        Vector4fc dusk = probe.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, 1);
        double angle = Math.toRadians(probe.getValue(EnvironmentAttributes.SUN_ANGLE, 1));
        double height = Math.cos(angle), rain = 1 - 0.8 * level.getRainLevel(1);
        boolean outside = level.dimensionType().hasSkyLight() && level.dimensionType().skybox() == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD;
        boolean day = height > -0.04;
        Vector3d sun = new Vector3d(-Math.sin(angle), height, 0), light = day ? new Vector3d(sun) : new Vector3d(sun).negate();
        double low = 1 - smooth(0.02, 0.35, height);
        double[] color = day ? new double[] {1, 0.95 - 0.4 * low, 0.86 - 0.62 * low} : new double[] {0.6, 0.75, 1};
        double energy = !outside ? 0 : day ? 3.4 * smooth(-0.04, 0.2, height) * rain : 0.16 * smooth(0.04, 0.3, -height) * rain;
        double night = outside ? 1 - smooth(-0.15, 0.15, height) : 0;
        double[] floor = outside ? new double[] {0.010 * night, 0.014 * night, 0.028 * night} : new double[] {0.06, 0.06, 0.06};
        double[] zenith = new double[3], horizon = new double[3];
        for (int k = 0; k < 3; k++) {
            zenith[k] = linear((outside ? up : fog).get(k)) + floor[k];
            horizon[k] = linear(fog.get(k)) + floor[k];
        }
        // as Blender's scene sees it
        Matrix4d turn = sceneToWorld.invert(new Matrix4d());
        turn.transformDirection(sun).normalize();
        turn.transformDirection(light).normalize();
        double glow = outside ? dusk.w() : 0;
        double lamps = outside ? 1 - 0.65 * smooth(-0.1, 0.3, height) * rain : 1;
        double[] now = {zenith[0], zenith[1], zenith[2], horizon[0], horizon[1], horizon[2], linear(dusk.x()), linear(dusk.y()), linear(dusk.z()), glow,
                energy / 3, lamps, light.x, light.y, light.z};
        boolean changed = sky.length == 0;
        for (int i = 0; i < now.length && !changed; i++) {
            changed = Math.abs(now[i] - sky[i]) > (i < 12 ? Math.max(0.002, now[i] * 0.04) : 0.035);
        }
        if (!changed) {
            return;
        }
        sky = now;
        JsonObject json = Message.json("mc_sky");
        json.add("light", array(light.x, light.y, light.z));
        json.add("sun", array(sun.x, sun.y, sun.z));
        json.add("light_color", array(color));
        json.addProperty("light_energy", energy);
        json.add("zenith", array(zenith));
        json.add("horizon", array(horizon));
        json.add("ground", array(horizon[0] * 0.35, horizon[1] * 0.35, horizon[2] * 0.35));
        json.add("glow", array(now[6], now[7], now[8], glow));
        json.addProperty("lamps", lamps);
        studio.post(Message.of(json));
    }

    private static JsonArray array(double... values) {
        JsonArray array = new JsonArray();
        for (double value : values) {
            array.add(Math.round(value * 1e6) / 1e6);
        }
        return array;
    }
}
