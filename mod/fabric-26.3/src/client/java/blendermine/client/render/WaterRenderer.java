package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.client.bridge.WorldFeed;
import blendermine.client.render.WaterMesh.Zone;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.scene.SceneModel;
import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.water.Ground;
import blendermine.core.water.Story;
import blendermine.core.water.Water;
import blendermine.core.water.Water.Key;
import blendermine.core.water.WaterState;
import blendermine.water.Shores;
import blendermine.water.Waters;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * The water of Minecraft where a scene of Blender changes it. Minecraft leaves it out of its own sections
 * ({@link #hides}); the same faces are kept here, and drawn over the finished picture of what is behind them: waves, what is
 * seen through and what is mirrored are worked out by the shader ({@code water.vsh}, {@code water.fsh}).
 */
public final class WaterRenderer {
    public static final WaterRenderer INSTANCE = new WaterRenderer();

    private static final VertexFormat FORMAT = VertexFormat.builder(0).addAttribute("Position", GpuFormat.RGB32_FLOAT).addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM).addAttribute("Normal", GpuFormat.RGBA8_SNORM).addAttribute("UV2", GpuFormat.RGBA8_UNORM)
            .addAttribute("Hold", GpuFormat.RGBA32_FLOAT).addAttribute("Room", GpuFormat.RG32_FLOAT).build();
    private static final BindGroupLayout SETTINGS = BindGroupLayout.builder().withUniform("Water", UniformType.UNIFORM_BUFFER)
            .withUniform("Hulls", UniformType.UNIFORM_BUFFER).withUniform("Cubes", UniformType.COMBINED_IMAGE_SAMPLER).build();
    private static final BindGroupLayout SCENE = BindGroupLayout.builder().withUniform("SceneColor", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("SceneDepth", UniformType.COMBINED_IMAGE_SAMPLER).build();
    private static final RenderPipeline WATER = pipeline("water").withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1_SAMPLER2).withBindGroupLayout(SCENE)
            .withFragmentShader(BlenderMine.id("core/water")).build();
    /** Only where it is. */
    private static final RenderPipeline PLACE = pipeline("water_place").withFragmentShader(BlenderMine.id("core/water_place")).build();
    /** A matrix, the waves, and 14 times 4 numbers. */
    private static final int UNIFORMS = 64 + 16 * (WaterState.WAVES + 14);
    private static final int PER_TICK = 32, BUSY = 96, UPLOADS = 24;

    private static RenderPipeline.Builder pipeline(String name) {
        return RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/" + name)).withBindGroupLayout(BindGroupLayouts.GLOBALS)
                .withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.FOG)
                .withBindGroupLayout(SETTINGS).withVertexShader(BlenderMine.id("core/water")).withVertexBinding(0, FORMAT)
                .withPrimitiveTopology(PrimitiveTopology.QUADS).withCull(false).withDepthStencilState(DepthStencilState.DEFAULT)
                .withColorTargetState(ColorTargetState.DEFAULT);
    }

    /** Read by every thread that builds sections. */
    private static volatile List<Zone> zones = List.of();

    /** This block of water is not for Minecraft to draw. */
    public static boolean hides(BlockPos pos) {
        List<Zone> now = zones;
        return !now.isEmpty() && !(Thread.currentThread() instanceof WaterMesh.Raw) && WaterMesh.whose(now, pos.getX() + 0.5, pos.getZ() + 0.5) >= 0;
    }

    /** Whether this is the world whose water is looked at here; and not one seen through a portal. */
    public static boolean of(ClientLevel level) {
        return INSTANCE.level == null || INSTANCE.level == level;
    }

    /** Where the water is the one of a scene. */
    public static List<Zone> zones() {
        return zones;
    }

    private record Built(int generation, long section, WaterMesh.Faces[] faces) {}

    /** @param low the lowest a flood may be in it, and the highest */
    private record Part(GpuBuffer buffer, int quads, float low, float high) {}

    /** On the GPU: for each zone, or null where it has no water. */
    private record Section(Part[] parts) {
        void close() {
            for (Part part : parts) {
                if (part != null) {
                    part.buffer.close();
                }
            }
        }
    }

    private record Draw(int zone, Part part, GpuBufferSlice transform) {}

    private final Long2ObjectMap<Section> sections = new Long2ObjectOpenHashMap<>();
    private final LongSet dirty = new LongOpenHashSet(), busy = new LongOpenHashSet();
    private final LongArrayList wanted = new LongArrayList();
    private final Queue<Built> built = new ConcurrentLinkedQueue<>();
    private final ExecutorService worker = Executors.newFixedThreadPool(2, task -> new WaterMesh.Raw(task, "Blenmine water"));
    /** One for each worker, made again with each generation: resource packs bring other textures. */
    private final ThreadLocal<Map.Entry<Integer, WaterMesh>> meshes = new ThreadLocal<>();
    private volatile int generation;
    private int tick;
    private ClientLevel level;
    private boolean marking, failed;
    /** Some waves go over the land, now or at another moment. */
    private static boolean flooding;
    /** The distances from the sea that the sections of a chunk were built with. */
    private final Long2ObjectMap<Flood.Tile> floods = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectMap<Deluge.Result> deluges = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap edges = new Long2IntOpenHashMap();
    private final HullView hulls = new HullView();
    private HullView.Inside inside;
    private long center = Long.MIN_VALUE;

    /** For the frame being drawn. */
    private final List<WaterState> states = new ArrayList<>();
    private final List<Draw> draws = new ArrayList<>();
    private final List<GpuBuffer> uniforms = new ArrayList<>();
    private final Map<String, ImageTexture> images = new HashMap<>();
    private final Map<String, SceneModel> imagesOf = new HashMap<>();
    private Matrix4f projection = new Matrix4f();
    private float partial;
    private RenderTarget behind;
    private ImageTexture white;
    /** Faces of the last frame, and how many frames had some, for the tests. */
    public int quads, frames, uploads;

    private WaterRenderer() {}

    // ---------------------------------------------------------------- every tick

    /** Something changed in a section: the shore of those next to it may be another. */
    public void changed(int x, int y, int z) {
        if (!zones.isEmpty() && !marking) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    dirty.add(SectionPos.asLong(x + dx, y, z + dz));
                }
            }
        }
    }

    /** How far the sea is around a chunk, if its waves may come there; otherwise null. On the thread of the game. */
    public static Flood.Tile tile(ClientLevel level, int cx, int cz) {
        return flooding ? Waters.shores(level).known(cx * 16, cz * 16) : null;
    }

    /** What the waves do around a chunk; null if none passes the shore there, or if it is not known yet. */
    public static Deluge.Result deluge(ClientLevel level, int cx, int cz) {
        return flooding ? Waters.deluge(level, cx * 16, cz * 16) : null;
    }

    /** The sides of a chunk where the next one is in a square not worked out yet: see {@link WaterMesh#flood}. */
    private static int edges(ClientLevel level, int cx, int cz) {
        int side = Ground.CORE / 16, x = Math.floorMod(cx, side), z = Math.floorMod(cz, side);
        if (x > 0 && z > 0 && x < side - 1 && z < side - 1 || deluge(level, cx, cz) == null) {
            return 0;
        }
        return (x == side - 1 && deluge(level, cx + 1, cz) == null ? 1 << Deluge.EAST : 0) | (x == 0 && deluge(level, cx - 1, cz) == null ? 1 << Deluge.WEST : 0)
                | (z == side - 1 && deluge(level, cx, cz + 1) == null ? 1 << Deluge.SOUTH : 0) | (z == 0 && deluge(level, cx, cz - 1) == null ? 1 << Deluge.NORTH : 0);
    }

    /** The distances are worked out a little with each tick, the nearest first. */
    private void shores(Minecraft mc, Vec3 eyes) {
        Shores shores = Waters.shores(level);
        int tiles = mc.options.getEffectiveRenderDistance() * 16 / Flood.TILE + 1;
        for (int r = 0; r <= tiles; r++) {
            for (int i = -r; i <= r; i++) {
                for (int k = -r; k <= r; k += Math.abs(i) == r ? 1 : 2 * r) {
                    shores.at(level, (int) Math.floor(eyes.x) + i * Flood.TILE, (int) Math.floor(eyes.z) + k * Flood.TILE);
                }
            }
        }
    }

    private static boolean wet(LevelChunk chunk, int index) {
        LevelChunkSection section = chunk.getSection(index);
        return section.hasFluid() && section.maybeHas(state -> state.getFluidState().is(FluidTags.WATER));
    }

    public void tick(Minecraft mc) {
        if (level != mc.level) {
            clear();
            level = mc.level;
        }
        Studio studio = BlenderMineClient.studio();
        if (failed || level == null || mc.player == null || studio == null) {
            return;
        }
        Waters.breathe(level);
        ClientWrecks.INSTANCE.tick(mc, level);
        List<Zone> now = new ArrayList<>();
        boolean flood = false;
        for (WaterState state : Waters.states(studio, level.dimension().identifier().toString(), level.getGameTime())) {
            if (!(state.on(Key.KEEP_PACK) && Shaders.active())) {
                flood |= state.floods;
                now.add(new Zone(state.entry.id(), state.entry.x(), state.entry.z(), state.water.radius() * state.entry.scale()));
            }
        }
        Vec3 eyes = mc.gameRenderer.mainCamera().position();
        if (!now.equals(zones)) {
            forget();
            zones = List.copyOf(now);
            center = Long.MIN_VALUE;
            mark(mc, eyes);
        }
        if (flood != flooding) {
            flooding = flood;
            center = Long.MIN_VALUE;
        }
        if (!zones.isEmpty()) {
            if (flooding) {
                shores(mc, eyes);
                Waters.prepare(level, eyes.x, eyes.z, reach(mc));
            }
            search(mc, eyes);
            compile(eyes);
        }
        upload(); // behind Blender, no frame does it
        ticks++;
        if (!busy.isEmpty() || !built.isEmpty() || !wanted.isEmpty() || flooding && !Waters.ready(level, eyes.x, eyes.z, reach(mc))) {
            lastBusy = ticks;
        }
    }

    private int ticks, lastBusy;

    /** What is still to come, for the tests. */
    public String pending() {
        Minecraft mc = Minecraft.getInstance();
        Vec3 eyes = mc.gameRenderer.mainCamera().position();
        return "sections " + wanted.size() + " " + busy.size() + " " + built.size() + ", squares " + (level == null || !flooding || Waters.ready(level, eyes.x, eyes.z, reach(mc))
                ? "ready" : Waters.pending(level, eyes.x, eyes.z, reach(mc))) + ", settled " + settled();
    }

    /** The game draws one chunk more than its distance: without it, that strip stayed calm beside high waves. */
    private static double reach(Minecraft mc) {
        return Math.min(256, mc.options.getEffectiveRenderDistance() * 16 + 16);
    }

    /** Nobody asks what the waves do there: too far. */
    private static boolean beyond(double reach, Vec3 eyes, int cx, int cz) {
        int side = Ground.CORE / 16, x = Math.floorDiv(cx, side), z = Math.floorDiv(cz, side);
        return Math.abs((x + 0.5) * Ground.CORE - eyes.x) >= reach + Ground.CORE / 2.0 || Math.abs((z + 0.5) * Ground.CORE - eyes.z) >= reach + Ground.CORE / 2.0;
    }

    /** All of the water is there, and what its waves do is worked out. */
    static boolean settled() {
        return zones.isEmpty() || INSTANCE.ticks - INSTANCE.lastBusy > 12;
    }

    /** Minecraft builds again the sections that have water, with or without it. */
    private void mark(Minecraft mc, Vec3 eyes) {
        marking = true;
        int reach = mc.options.getEffectiveRenderDistance() + 1, cx = SectionPos.blockToSectionCoord(eyes.x), cz = SectionPos.blockToSectionCoord(eyes.z);
        for (int x = cx - reach; x <= cx + reach; x++) {
            for (int z = cz - reach; z <= cz + reach; z++) {
                if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) instanceof LevelChunk chunk) {
                    for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
                        if (wet(chunk, chunk.getSectionIndexFromSectionY(y))) {
                            mc.levelExtractor.setSectionDirty(x, y, z);
                        }
                    }
                }
            }
        }
        marking = false;
    }

    /** Lists the sections with water that are not there yet, or have changed, the nearest first. */
    private void search(Minecraft mc, Vec3 eyes) {
        long middle = SectionPos.asLong(BlockPos.containing(eyes));
        if (middle == center && tick++ % 10 != 0 && dirty.isEmpty()) {
            return;
        }
        center = middle;
        wanted.clear();
        int reach = mc.options.getEffectiveRenderDistance(), cx = SectionPos.x(middle), cy = SectionPos.y(middle), cz = SectionPos.z(middle);
        LongSet again = new LongOpenHashSet();
        for (int x = cx - reach; x <= cx + reach; x++) {
            for (int z = cz - reach; z <= cz + reach; z++) {
                if (!loaded(x, z)) {
                    continue;
                }
                LevelChunk chunk = level.getChunk(x, z);
                Flood.Tile tile = tile(level, x, z), before = floods.get(ChunkPos.pack(x, z));
                int sea = tile == null ? Flood.NONE : tile.chunk(Math.floorMod(x, Flood.TILE / 16), Math.floorMod(z, Flood.TILE / 16)), flooded = sea == Flood.NONE ? sea : sea >> 4;
                Deluge.Result deluge = deluge(level, x, z), earlier = deluges.get(ChunkPos.pack(x, z));
                long wets = deluge == null ? 0 : deluge.sections(x, z, level.getMinSectionY());
                if (before != tile || deluge != earlier) {
                    long then = earlier == null ? 0 : earlier.sections(x, z, level.getMinSectionY());
                    floods.put(ChunkPos.pack(x, z), tile);
                    deluges.put(ChunkPos.pack(x, z), deluge);
                    for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
                        long section = SectionPos.asLong(x, y, z);
                        if ((y == flooded || sections.containsKey(section) || busy.contains(section)) && (before != tile || deluge != null && earlier != null && (deluge.count != earlier.count || !java.util.Arrays.equals(deluge.sea, earlier.sea)) || (deluge == null) != (earlier == null)) || ((wets | then) >> y - level.getMinSectionY() & 1) != 0 || before != null && !before.empty() && sections.containsKey(section)) {
                            dirty.add(section);
                            WorldFeed.INSTANCE.changed(x, y, z);
                        }
                    }
                }
                int ends = edges(level, x, z);
                if (edges.put(ChunkPos.pack(x, z), ends) != ends) {
                    for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
                        if ((wets >> y - level.getMinSectionY() & 1) != 0 || y == flooded) {
                            dirty.add(SectionPos.asLong(x, y, z));
                        }
                    }
                }
                for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
                    long section = SectionPos.asLong(x, y, z);
                    if ((wets >> y - level.getMinSectionY() & 1) == 0 && !wet(chunk, chunk.getSectionIndexFromSectionY(y))) {
                        Section gone = sections.remove(section);
                        if (gone != null) {
                            gone.close();
                        }
                    } else if (dirty.contains(section) || !sections.containsKey(section)) {
                        if (dirty.contains(section)) {
                            again.add(section); // until it is on its way
                        }
                        if (!busy.contains(section)) {
                            wanted.add(section);
                        }
                    }
                }
            }
        }
        dirty.clear();
        dirty.addAll(again);
        wanted.sort((a, b) -> Integer.compare(distance(a, cx, cy, cz), distance(b, cx, cy, cz)));
        sections.long2ObjectEntrySet().removeIf(entry -> {
            int dx = SectionPos.x(entry.getLongKey()) - cx, dz = SectionPos.z(entry.getLongKey()) - cz;
            boolean far = Math.max(Math.abs(dx), Math.abs(dz)) > reach + 2;
            if (far) {
                entry.getValue().close();
            }
            return far;
        });
    }

    private static int distance(long section, int cx, int cy, int cz) {
        int x = SectionPos.x(section) - cx, y = SectionPos.y(section) - cy, z = SectionPos.z(section) - cz;
        return x * x + y * y + z * z;
    }

    private boolean loaded(int x, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (level.getChunkSource().getChunk(x + dx, z + dz, ChunkStatus.FULL, false) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    private void compile(Vec3 eyes) {
        RenderRegionCache cache = new RenderRegionCache();
        List<Zone> now = zones;
        for (int i = 0; i < PER_TICK && !wanted.isEmpty() && busy.size() < BUSY; i++) {
            long section = wanted.removeLong(0);
            if (!loaded(SectionPos.x(section), SectionPos.z(section))) {
                continue;
            }
            RenderSectionRegion region = cache.createRegion(level, section);
            dirty.remove(section);
            busy.add(section);
            int number = generation;
            Flood.Tile tile = tile(level, SectionPos.x(section), SectionPos.z(section));
            Deluge.Result deluge = deluge(level, SectionPos.x(section), SectionPos.z(section));
            int ends = deluge != null ? edges(level, SectionPos.x(section), SectionPos.z(section))
                    : beyond(reach(Minecraft.getInstance()), eyes, SectionPos.x(section), SectionPos.z(section)) ? WaterMesh.BEYOND : 0;
            worker.execute(() -> {
                WaterMesh.Faces[] faces = new WaterMesh.Faces[now.size()];
                try {
                    if (number == generation) {
                        faces = mesh(number).build(region, section, now, tile, deluge, ends);
                    }
                } catch (Throwable e) {
                    BlenderMine.LOG.warn("The water of a section cannot be drawn", e);
                }
                built.add(new Built(number, section, faces));
            });
        }
    }

    private WaterMesh mesh(int number) {
        Map.Entry<Integer, WaterMesh> known = meshes.get();
        if (known == null || known.getKey() != number) {
            known = Map.entry(number, new WaterMesh(Minecraft.getInstance().getModelManager().getFluidStateModelSet()));
            meshes.set(known);
        }
        return known.getValue();
    }

    private void forget() {
        generation++;
        sections.values().forEach(Section::close);
        sections.clear();
        floods.clear();
        deluges.clear();
        edges.clear();
        dirty.clear();
        busy.clear();
        wanted.clear();
        built.clear();
        draws.clear();
    }

    /** The world is left. */
    public void clear() {
        forget();
        zones = List.of();
        images.values().forEach(ImageTexture::close);
        images.clear();
        imagesOf.clear();
        states.clear();
        hulls.clear();
        inside = null;
        failed = false;
    }

    /** Minecraft builds everything again: with other textures, maybe. */
    public void reload() {
        if (!zones.isEmpty()) {
            forget();
        }
    }

    // ---------------------------------------------------------------- every frame

    /** The view of this frame is final. */
    public void begin(Matrix4f projection, float partial) {
        if (Realm.active() != null) {
            return;
        }
        this.projection = new Matrix4f(projection);
        this.partial = partial;
    }

    /** Whether eyes at this place are under the water of a scene; null where there is none. */
    public Boolean covers(Vec3 eyes) {
        Waters.Surface surface = over(eyes);
        return surface == null ? null : eyes.y < surface.y();
    }

    /** The surface over or under this place, at this very moment; null where the water is not the one of a scene. */
    public Waters.Surface over(Vec3 eyes) {
        Studio studio = BlenderMineClient.studio();
        ClientLevel now = Minecraft.getInstance().level;
        if (studio == null || now == null || now != level || zones.isEmpty() && !failed) {
            return null;
        }
        double ticks = now.getGameTime() + (double) Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        Picture picture = Picture.now();
        List<WaterState> moment = picture == null ? Waters.states(studio, now.dimension().identifier().toString(), ticks) : pictured(studio, now, picture, ticks);
        return Waters.dry(now, moment, eyes.x, eyes.y, eyes.z, 1) ? new Waters.Surface(-1e9, 0, Waters.at(moment, eyes.x, eyes.z))
                : Waters.surface(now, moment, eyes.x, eyes.y, eyes.z);
    }

    /** The waters in a render of Blender: at its frame of the timeline for the scene it is of, now for the others. */
    static List<WaterState> pictured(Studio studio, ClientLevel level, Picture picture, double ticks) {
        List<WaterState> found = new ArrayList<>();
        for (WaterState state : Waters.states(studio, level.dimension().identifier().toString(), ticks)) {
            ClientScene scene = studio.scene(state.entry.id());
            if (scene != studio.current() || scene.model() == null) {
                found.add(state);
                continue;
            }
            SceneModel.Animation animation = scene.model().animation();
            WaterState one = Story.frame(scene.entry(), state.water, scene.model(), picture.frame);
            if (one == null) {
                boolean plays = animation != null && animation.changesWater();
                double time = plays ? Math.clamp((picture.frame - animation.start) / animation.step, 0, animation.frames - 1) / animation.fps : picture.frame / picture.fps;
                one = new WaterState(scene.entry(), state.water, plays ? animation : null, time * 20, false);
            }
            double at = animation == null ? 0 : Math.clamp((picture.frame - animation.start) / animation.step, 0, animation.frames - 1) / animation.fps * 20;
            one.scene = new WaterState.Scene(scene.model(), animation, true, null, at);
            found.add(one);
        }
        return found;
    }

    private void upload() {
        for (int i = 0; i < UPLOADS; i++) {
            Built one = built.poll();
            if (one == null) {
                return;
            }
            if (one.generation != generation) {
                continue;
            }
            busy.remove(one.section);
            uploads++;
            Part[] parts = new Part[one.faces.length];
            for (int k = 0; k < parts.length; k++) {
                byte[] faces = one.faces[k] == null ? null : one.faces[k].data();
                if (faces != null) {
                    ByteBuffer direct = MemoryUtil.memAlloc(faces.length);
                    try {
                        direct.put(faces).flip();
                        parts[k] = new Part(RenderSystem.getDevice().createBuffer(() -> "Blender water", GpuBuffer.USAGE_VERTEX, direct), faces.length / WaterMesh.CORNER / 4, one.faces[k].low(), one.faces[k].high());
                    } finally {
                        MemoryUtil.memFree(direct);
                    }
                }
            }
            Section before = sections.put(one.section, new Section(parts));
            if (before != null) {
                before.close();
            }
        }
    }

    /** The water of this frame, zone by zone; null for one that has just gone. */
    /** The waters of the frame being drawn, once it is prepared. */
    List<WaterState> moment() {
        return states.stream().filter(java.util.Objects::nonNull).toList();
    }

    private void states(Studio studio) {
        states.clear();
        double ticks = Picture.clock(level::getGameTime, partial);
        Picture picture = Picture.now();
        List<WaterState> now = picture == null || picture.film() ? Waters.states(studio, level.dimension().identifier().toString(), ticks) : pictured(studio, level, picture, ticks);
        for (Zone zone : zones) {
            states.add(now.stream().filter(state -> state.entry.id().equals(zone.id())).findFirst().orElse(null));
        }
    }

    /** Lists what is to draw, and uploads it. Outside of any pass. */
    public void prepare(CameraRenderState camera) {
        draws.clear();
        quads = 0;
        Studio studio = BlenderMineClient.studio();
        if (failed || level == null || studio == null || level != Minecraft.getInstance().level) {
            return;
        }
        try {
            upload();
            if (zones.isEmpty() || sections.isEmpty()) {
                return;
            }
            states(studio);
            hulls.prepare(level, states, camera.pos, partial);
            inside = hulls.inside(level, camera.pos);
            Matrix4f view = RenderSystem.getModelViewMatrixCopy();
            double reach = states.stream().mapToDouble(state -> state == null ? 0 : state.reach()).max().orElse(0);
            int most = 0;
            for (Long2ObjectMap.Entry<Section> entry : sections.long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                double x = SectionPos.x(key) * 16, y = SectionPos.y(key) * 16, z = SectionPos.z(key) * 16;
                Part[] parts = entry.getValue().parts;
                GpuBufferSlice transform = null;
                double low = y, high = y + 16;
                for (Part part : parts) {
                    low = part == null ? low : Math.min(low, part.low);
                    high = part == null ? high : Math.max(high, part.high);
                }
                for (int k = 0; k < parts.length; k++) {
                    if (parts[k] == null || k >= states.size() || states.get(k) == null) {
                        continue;
                    }
                    if (transform == null) {
                        if (!camera.cullFrustum.isVisible(new AABB(x, low - reach, z, x + 16, high + reach, z + 16))) {
                            break;
                        }
                        transform = RenderSystem.getDynamicUniforms().writeTransform(view, new Vector4f(1), new Vector3f((float) (x - camera.pos.x),
                                (float) (y - camera.pos.y), (float) (z - camera.pos.z)), new Matrix4f());
                    }
                    draws.add(new Draw(k, parts[k], transform));
                    quads += parts[k].quads;
                    most = Math.max(most, parts[k].quads);
                }
            }
            if (inside != null && states.contains(inside.state())) {
                GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(view, inside.water(), new Vector3f(), inside.place());
                draws.add(new Draw(states.indexOf(inside.state()), new Part(inside.buffer(), inside.quads(), 0, 0), transform));
                quads += inside.quads();
                most = Math.max(most, inside.quads());
            }
            if (draws.isEmpty()) {
                return;
            }
            frames++;
            draws.sort(Comparator.comparingInt(Draw::zone));
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(most * 6); // it cannot grow inside a pass
            for (int k = 0; k < states.size(); k++) {
                if (states.get(k) != null) {
                    write(k, states.get(k), camera, view);
                }
            }
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void fail(RuntimeException e) {
        BlenderMine.LOG.error("The water of Blender cannot be drawn: it is again the one of Minecraft", e);
        clear();
        failed = true;
        if (level != null) {
            mark(Minecraft.getInstance(), Minecraft.getInstance().gameRenderer.mainCamera().position());
        }
    }

    private static TextureAtlas atlas() {
        return (TextureAtlas) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
    }

    private static float turns(double x, double every) {
        return (float) (x - Math.floor(x / every) * every);
    }

    /** The numbers of {@code water.glsl}, in the same order. */
    private void write(int index, WaterState s, CameraRenderState camera, Matrix4f view) {
        while (uniforms.size() <= index) {
            uniforms.add(RenderSystem.getDevice().createBuffer(() -> "Blender water settings", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, UNIFORMS));
        }
        Vec3 eyes = camera.pos;
        Matrix4f toWorld = new Matrix4f(projection).mul(view).invert();
        if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
            toWorld.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2)); // the depth is read between 0 and 1
        }
        EnvironmentAttributeProbe probe = Minecraft.getInstance().gameRenderer.mainCamera().attributeProbe();
        Vector3fc up = probe.getValue(EnvironmentAttributes.SKY_COLOR, partial), low = probe.getValue(EnvironmentAttributes.FOG_COLOR, partial);
        Vector4fc dusk = probe.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, partial);
        double angle = Math.toRadians(probe.getValue(EnvironmentAttributes.SUN_ANGLE, partial)), height = Math.cos(angle);
        boolean skylit = level.dimensionType().hasSkyLight(), day = height > -0.05;
        float clear = skylit ? 1 - level.getRainLevel(partial) : 0, strength = clear * (day ? (float) Math.clamp((height + 0.05) * 6, 0, 1) : 0.25F);
        float evening = day ? (float) Math.clamp(1 - height * 3, 0, 1) : 0, glow = dusk.w() * 0.5F;
        boolean minecraft = s.water.source == Water.Source.MINECRAFT;
        TextureAtlasSprite sprite = atlas().getSprite(Identifier.withDefaultNamespace("block/water_still"));
        double scale = 1 / Math.max(0.01, s.get(Key.TEXTURE_SCALE)), small = 1 / Math.max(0.05, s.get(Key.RIPPLE_SCALE));
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Std140Builder out = Std140Builder.onStack(stack, UNIFORMS);
            out.putMat4f(toWorld);
            for (int i = 0; i < WaterState.WAVES; i++) { // from the eyes: far from the middle of the world, the numbers of a GPU are too coarse
                out.putVec4((float) s.kx[i], (float) s.kz[i], (float) s.height[i], turns(s.kx[i] * eyes.x + s.kz[i] * eyes.z - s.turn[i], 2 * Math.PI));
            }
            out.putVec4((float) s.sharp, s.get(Key.LEVEL), s.get(Key.REALISM), s.get(Key.OPACITY));
            out.putVec4(s.get(Key.COLOR_R), s.get(Key.COLOR_G), s.get(Key.COLOR_B), s.get(Key.COLOR_MIX));
            out.putVec4(s.get(Key.GLOW_R), s.get(Key.GLOW_G), s.get(Key.GLOW_B), Math.max(0.05F, s.get(Key.CLARITY)));
            out.putVec4(s.get(Key.ROUGHNESS), s.get(Key.METALLIC), s.get(Key.REFLECTION), s.get(Key.REFRACTION));
            out.putVec4(s.get(Key.FOAM), s.get(Key.CAUSTICS), s.get(Key.RIPPLES), (float) small);
            out.putVec4(turns((eyes.x - s.driftX) * small, 256), turns((eyes.z - s.driftZ) * small, 256), turns(s.ripple, 4096), s.get(Key.WAVE_HEIGHT));
            out.putVec4(minecraft ? sprite.getU0() : 0, minecraft ? sprite.getV0() : 0, minecraft ? sprite.getU1() - sprite.getU0() : 1,
                    minecraft ? sprite.getV1() - sprite.getV0() : 1);
            out.putVec4(turns((eyes.x - s.driftX) * scale, 1), turns((eyes.z - s.driftZ) * scale, 1), (float) scale, s.get(Key.TEXTURE_MIX));
            out.putVec4(s.water.textureB.isEmpty() ? 0 : s.get(Key.TEXTURE_BLEND), s.water.source.ordinal(), turns(s.ripple * scale, 1), turns(eyes.y * scale, 1));
            out.putVec4((float) (day ? -Math.sin(angle) : Math.sin(angle)), (float) Math.abs(height), 0, strength);
            out.putVec4(day ? 1 : 0.6F, day ? 0.94F - 0.4F * evening : 0.75F, day ? 0.82F - 0.55F * evening : 1, skylit ? 1 : 0);
            out.putVec4(up.x(), up.y(), up.z(), camera.fogType == FogType.WATER ? 1 : 0);
            out.putVec4(low.x() + (dusk.x() - low.x()) * glow, low.y() + (dusk.y() - low.y()) * glow, low.z() + (dusk.z() - low.z()) * glow, 0);
            out.putVec4((float) s.surge, Math.min(s.get(Key.FLOOD), Flood.REACH), (float) s.clock, (float) s.fade);
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(uniforms.get(index).slice(), out.get());
        }
    }

    private GpuTextureView image(ClientScene scene, String id) {
        if (white == null) {
            white = ImageTexture.white();
        }
        SceneModel model = scene == null ? null : scene.model();
        SceneModel.Texture texture = model == null || id.isEmpty() ? null : model.texture(id);
        if (texture == null) {
            return white.view();
        }
        String prefix = scene.entry().id() + "/";
        if (imagesOf.put(scene.entry().id(), model) != model) { // revisions count from the start of each model
            images.entrySet().removeIf(entry -> {
                boolean old = entry.getKey().startsWith(prefix);
                if (old) {
                    entry.getValue().close();
                }
                return old;
            });
        }
        ImageTexture uploaded = images.computeIfAbsent(prefix + id, key -> new ImageTexture());
        uploaded.update(texture);
        return uploaded.view();
    }

    /** What has gone by for the waves of the scene in Blender ({@link Water.Key#PHASE} and after), then since their story began; null if they are still. */
    public double[] time(float partial) {
        Studio studio = BlenderMineClient.studio();
        ClientScene scene = studio == null ? null : studio.current();
        Water water = scene == null || scene.model() == null || level == null ? null : scene.model().water();
        if (water == null) {
            return null;
        }
        double[] grown = new double[Water.GROWN];
        boolean plays = studio.animates(scene);
        float[] values = water.at(plays ? scene.model().animation() : null, level.getGameTime() + (double) partial, false, grown);
        double[] all = java.util.Arrays.copyOf(grown, Water.GROWN + 1);
        List<WaterState> now = Waters.states(studio, level.dimension().identifier().toString(), level.getGameTime() + (double) partial);
        WaterState state = now.stream().filter(one -> one.entry.id().equals(scene.entry().id())).findFirst().orElse(null);
        all[Water.GROWN] = state == null || state.story == null ? 0 : Math.min(state.clock, state.story.length);
        return values[Key.ENABLED.ordinal()] >= 0.5F && (state != null && state.story != null || values[Key.WAVE_SPEED.ordinal()] > 0 || values[Key.CURRENT.ordinal()] > 0) ? all : null;
    }

    /** There is water of Blender in this frame, and Minecraft draws it. */
    public boolean any() {
        if (Realm.active() != null) {
            return false;
        }
        return !draws.isEmpty() && !GameView.INSTANCE.active();
    }

    /** A shader pack draws: the water comes after it. */
    public boolean waits() {
        if (Realm.active() != null) {
            return false;
        }
        return Shaders.active();
    }

    /** With a shader pack: over its picture, when it is done. */
    public void drawAfterShaders() {
        if (Realm.active() != null) {
            return;
        }
        if (Shaders.active()) {
            draw(null);
        }
    }

    /**
     * Over what is solid. Outside of any pass.
     *
     * @param mask draws where no water may be (inside of boats), or null
     */
    public void draw(Consumer<RenderPass> mask) {
        if (!any()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.gameRenderer.mainRenderTarget();
        try {
            if (behind == null || behind.width != main.width || behind.height != main.height) {
                if (behind != null) {
                    behind.destroyBuffers();
                }
                behind = new TextureTarget("Blenmine behind water", main.width, main.height, main.getColorTexture().getFormat(), GpuFormat.D32_FLOAT);
            }
            behind.copyColorFrom(main);
            behind.copyDepthFrom(main);
            Studio studio = BlenderMineClient.studio();
            GpuTextureView[][] textures = new GpuTextureView[states.size()][]; // uploads are forbidden inside a pass
            for (int k = 0; k < textures.length; k++) {
                WaterState state = states.get(k);
                if (state != null) {
                    ClientScene scene = studio.scene(state.entry.id());
                    GpuTextureView first = state.water.source == Water.Source.MINECRAFT ? atlas().getTextureView() : image(scene, state.water.texture);
                    textures[k] = new GpuTextureView[] {first, image(scene, state.water.textureB)};
                }
            }
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Blender water", main.getColorTextureView(), Optional.empty(),
                    main.getDepthTextureView(), OptionalDouble.empty())) {
                RenderSystem.bindDefaultUniforms(pass);
                if (mask != null) {
                    mask.accept(pass);
                }
                pass.setPipeline(RenderSystem.getCompiledPipeline(WATER));
                RenderSystem.bindDefaultUniforms(pass);
                GpuSampler clamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
                pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), clamp);
                pass.setUniform("SceneColor", behind.getColorTextureView(), clamp);
                pass.setUniform("SceneDepth", behind.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                drawAll(pass, zone -> {
                    WaterState state = states.get(zone);
                    boolean minecraft = state.water.source == Water.Source.MINECRAFT;
                    GpuSampler repeat = RenderSystem.getSamplerCache().getRepeat(state.water.nearest ? FilterMode.NEAREST : FilterMode.LINEAR, true);
                    pass.setUniform("Sampler0", textures[zone][0], minecraft ? RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST, true) : repeat);
                    pass.setUniform("Sampler1", textures[zone][1], repeat);
                });
            }
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void drawAll(RenderPass pass, IntConsumer zoneStarts) {
        RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        pass.setIndexBuffer(indices.getBuffer(), indices.type());
        int bound = -1;
        for (Draw draw : draws) {
            if (draw.zone != bound) {
                bound = draw.zone;
                pass.setUniform("Water", uniforms.get(bound));
                pass.setUniform("Hulls", hulls.uniform());
                pass.setUniform("Cubes", hulls.image(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                zoneStarts.accept(bound);
            }
            pass.setUniform("DynamicTransforms", draw.transform);
            pass.setVertexBuffer(0, draw.part.buffer.slice());
            pass.drawIndexed(draw.part.quads * 6, 1, 0, 0, 0);
        }
    }

    /** Only how far it is, where Blender draws it itself. */
    void drawPlace(RenderPass pass) {
        if (!draws.isEmpty()) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(PLACE));
            RenderSystem.bindDefaultUniforms(pass);
            drawAll(pass, zone -> {});
        }
    }
}
