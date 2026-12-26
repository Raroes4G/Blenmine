package blendermine.water;

import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.water.Ground;
import blendermine.core.water.Hulls;
import blendermine.core.water.Shore;
import blendermine.core.water.Story;
import blendermine.core.water.Water.Key;
import blendermine.core.water.WaterState;
import blendermine.core.water.WaterWorld;
import blendermine.server.WorldScenes;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** The water as the Blender scenes of the world want it, for all that swims, floats and sinks. */
public final class Waters {
    /** What the client knows; set by the client. */
    public static Supplier<WaterWorld> client = () -> null;
    private static final int MEMORY = 1 << 14;

    /** What is asked again and again during a tick; the client and the server each have theirs, for each level. */
    private static final class Side {
        private long tick = Long.MIN_VALUE, seen = Long.MIN_VALUE, beat;
        private List<WaterState> states = List.of();
        private final Long2FloatOpenHashMap corners = new Long2FloatOpenHashMap(), falls = new Long2FloatOpenHashMap();
        private final Shores shores = new Shores();
        private final Deluges deluges = new Deluges(Wrecks::originals);
        /** Scene -> what is closed in it. */
        private final Map<String, Hulls> hulls = new HashMap<>();
    }

    private static final ThreadLocal<Map<Level, Side>> SIDES = ThreadLocal.withInitial(WeakHashMap::new);

    private Waters() {}

    /** The moment an entity moves to, as in {@link blendermine.solid.Solids}. */
    private static double time(Level level) {
        return level.getGameTime() + (level.isClientSide() ? 2 : 1);
    }

    private static Side side(Level level) {
        Side side = SIDES.get().computeIfAbsent(level, key -> new Side());
        if (side.tick != level.getGameTime()) {
            side.tick = level.getGameTime();
            beat(level, side);
        }
        return side;
    }

    private static void beat(Level level, Side side) {
        side.beat++;
        side.shores.begin(side.beat);
        side.deluges.begin(side.beat);
        side.states = states(level.isClientSide() ? client.get() : WorldScenes.get(), level.dimension().identifier().toString(), time(level));
        if (side.beat % 20 == 0 || side.corners.size() > MEMORY || side.falls.size() > MEMORY) {
            side.corners.clear(); // blocks change
            side.falls.clear();
            side.hulls.values().forEach(Hulls::refresh);
            side.hulls.keySet().removeIf(id -> side.states.stream().noneMatch(state -> state.entry.id().equals(id)));
        }
    }

    /** A tick of the client, whose world may be paused: what Blender shows changes all the same. */
    public static void breathe(Level level) {
        Side side = side(level);
        if (side.tick == side.seen) {
            beat(level, side);
        }
        side.seen = side.tick;
    }

    /** A block of this level is another one, for good: not because of a wave. */
    public static void changed(Level level, BlockPos pos, BlockState before, BlockState after) {
        Map<Level, Side> sides = SIDES.get();
        Side side = sides.isEmpty() ? null : sides.get(level);
        if (side != null && Kinds.of(before) != Kinds.of(after) && !Wrecks.own(level, pos)) {
            side.deluges.changed(pos.getX(), pos.getZ());
        }
    }

    /** How many ticks this side has counted, even while its world is paused. */
    static long beats(Level level) {
        return side(level).beat;
    }

    /** Works out, when its turn comes, what the waves do to the square {@code rx, rz}. */
    static Deluges.Region region(Level level, int rx, int rz) {
        Side side = side(level);
        return side.deluges.want(level, side.shores, over(side.states, rx, rz), rx, rz, side.beat);
    }

    /** Whose waves come in the square {@code rx, rz}: those of the nearest scene whose water is in it; or null. */
    public static WaterState over(List<WaterState> states, int rx, int rz) {
        WaterState best = null;
        double near = Double.MAX_VALUE;
        for (WaterState state : states) {
            double x = state.entry.x(), z = state.entry.z(), radius = state.water.radius() * state.entry.scale();
            double dx = x - Math.clamp(x, rx * (double) Ground.CORE, (rx + 1.0) * Ground.CORE), dz = z - Math.clamp(z, rz * (double) Ground.CORE, (rz + 1.0) * Ground.CORE),
                    away = Math.hypot(dx, dz);
            if (state.story != null && away < near && (radius <= 0 || away < radius)) {
                near = away;
                best = state;
            }
        }
        return best;
    }

    /** The same for the square of a block; null if nothing is known yet. */
    public static Deluge.Result deluge(Level level, int x, int z) {
        return side(level).deluges.known(x, z);
    }

    /** Asks for what is around a place, the nearest first. */
    public static void prepare(Level level, double x, double z, double reach) {
        int cx = Deluges.region(x), cz = Deluges.region(z), most = (int) (reach / Ground.CORE) + 1;
        for (int r = 0; r <= most; r++) {
            for (int i = -r; i <= r; i++) {
                for (int k = -r; k <= r; k += Math.abs(i) == r ? 1 : 2 * r) {
                    if (Math.abs((cx + i + 0.5) * Ground.CORE - x) < reach + Ground.CORE / 2.0 && Math.abs((cz + k + 0.5) * Ground.CORE - z) < reach + Ground.CORE / 2.0) {
                        region(level, cx + i, cz + k);
                    }
                }
            }
        }
    }

    /** What is not, for the tests. */
    public static String pending(Level level, double x, double z, double reach) {
        StringBuilder out = new StringBuilder();
        for (int rx = Deluges.region(x - reach); rx <= Deluges.region(x + reach); rx++) {
            for (int rz = Deluges.region(z - reach); rz <= Deluges.region(z + reach); rz++) {
                WaterState state = over(side(level).states, rx, rz);
                if (state != null && !side(level).deluges.ready(level, state, rx, rz)) {
                    out.append(rx).append(' ').append(rz).append(side(level).deluges.why(rx, rz, state)).append("; ");
                }
            }
        }
        return out.toString();
    }

    /** What {@link #prepare} asks for is worked out, for the waves of now. */
    public static boolean ready(Level level, double x, double z, double reach) {
        Side side = side(level);
        for (int rx = Deluges.region(x - reach); rx <= Deluges.region(x + reach); rx++) {
            for (int rz = Deluges.region(z - reach); rz <= Deluges.region(z + reach); rz++) {
                WaterState state = over(side.states, rx, rz);
                if (state != null && !side.deluges.ready(level, state, rx, rz)) {
                    return false;
                }
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- what is closed

    /** The closed objects of the scene of a water, where they are at its moment. */
    public static List<Hulls.Hull> hulls(Level level, WaterState state, float partial) {
        WaterState.Scene scene = state.scene;
        if (scene == null || scene.model() == null || scene.model().empty()) {
            return List.of();
        }
        Side side = side(level);
        Hulls hulls = side.hulls.computeIfAbsent(state.entry.id(), key -> new Hulls());
        float frame, fps;
        if (scene.animation() != null) {
            fps = scene.animation().fps;
            frame = (float) (scene.ticks() / 20 * fps % scene.animation().frames);
        } else {
            fps = scene.model().flow() == null ? 24 : scene.model().flow().fps * scene.model().flow().step;
            frame = scene.model().frame();
        }
        return hulls.at(state.entry, scene.model(), scene.animation(), frame, fps, scene.motion(), partial, state.get(Key.GAP), box -> wet(level, side, state, box));
    }

    /** There is water in this box, or a wave may come there. */
    private static boolean wet(Level level, Side side, WaterState state, double[] box) {
        int x = (int) Math.floor((box[0] + box[3]) / 2), z = (int) Math.floor((box[2] + box[5]) / 2);
        Flood.Tile tile = state.floods ? side.shores.at(level, x, z) : null;
        if (tile != null) {
            int tx = Math.floorMod(x, Flood.TILE), tz = Math.floorMod(z, Flood.TILE);
            if (tile.sea(tx, tz) != Flood.NONE && tile.distance(tx + 0.5, tz + 0.5) >= 0
                    && box[1] < tile.sea(tx, tz) + 2 + (state.story == null ? state.get(Key.WAVE_HEIGHT) : state.story.most(Key.WAVE_HEIGHT)) * 0.65) {
                return true;
            }
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 27; i++) {
            pos.set(Math.floor(box[0] + (box[3] - box[0]) * (i % 3) / 2), Math.floor(box[1] - state.reach() + (box[4] - box[1] + state.reach()) * (i / 9) / 2),
                    Math.floor(box[2] + (box[5] - box[2]) * (i / 3 % 3) / 2));
            if (level.getFluidState(pos).is(FluidTags.WATER)) {
                return true;
            }
        }
        return false;
    }

    /** This place is inside something closed: no water is there, whatever is around it. */
    public static boolean dry(Level level, double x, double y, double z) {
        Side side = side(level);
        return !side.states.isEmpty() && dry(level, side.states, x, y, z, 1);
    }

    /** @param states the waters at the moment that matters */
    public static boolean dry(Level level, List<WaterState> states, double x, double y, double z, float partial) {
        WaterState state = at(states, x, z);
        if (state != null) {
            for (Hulls.Hull hull : hulls(level, state, partial)) {
                if (hull.dry(x, y, z)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The middle of the body says it. */
    public static boolean dry(Entity entity) {
        return dry(entity.level(), entity.getX(), entity.getY() + Math.min(0.4, entity.getBbHeight() / 2), entity.getZ());
    }

    /** The waters of a dimension at a moment. */
    public static List<WaterState> states(WaterWorld world, String dimension, double ticks) {
        if (world == null) {
            return List.of();
        }
        List<WaterState> found = new ArrayList<>(1);
        world.waters(dimension, (entry, water, model, animation, still, motion) -> {
            WaterState state = Story.at(entry, water, model, animation, still, ticks);
            if (state.on(Key.ENABLED)) {
                state.scene = new WaterState.Scene(model, animation, still, motion, ticks);
                found.add(state);
            }
        });
        return found;
    }

    /** Whose water it is at a place: the nearest scene that reaches it; or null. */
    public static WaterState at(List<WaterState> states, double x, double z) {
        WaterState best = null;
        double near = Double.MAX_VALUE;
        for (WaterState state : states) {
            double dx = x - state.entry.x(), dz = z - state.entry.z(), distance = dx * dx + dz * dz;
            if (distance < near && state.covers(x, z)) {
                near = distance;
                best = state;
            }
        }
        return best;
    }

    /** The water of Blender at a place of this level, or null. */
    public static WaterState at(Level level, double x, double z) {
        Side side = side(level);
        return side.states.isEmpty() ? null : at(side.states, x, z);
    }

    /** Where the water of a square is in its story, in seconds; NaN without one. */
    static double clock(Level level, int rx, int rz) {
        WaterState state = over(side(level).states, rx, rz);
        return state == null ? Double.NaN : state.clock;
    }

    /** The waters of this level, at this tick. */
    public static List<WaterState> states(Level level) {
        return side(level).states;
    }

    /** The distances from the sea, as this thread knows them. */
    public static Shores shores(Level level) {
        return side(level).shores;
    }

    // ---------------------------------------------------------------- the surface

    /** The blocks of water at one height, for {@link Shore}. */
    public static Shore.Blocks blocks(BlockGetter level, int y) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        return new Shore.Blocks() {
            @Override
            public boolean open(int x, int z) {
                return Waters.open(level, pos, x, y, z);
            }

            @Override
            public int depth(int x, int z) {
                int depth = 0;
                while (depth < Shore.REACH && level.getFluidState(pos.set(x, y - depth, z)).is(FluidTags.WATER)) {
                    depth++;
                }
                return depth;
            }

            @Override
            public int deep(int x, int z) {
                int depth = 0;
                while (depth < Shore.DEEP && level.getFluidState(pos.set(x, y - depth, z)).is(FluidTags.WATER)) {
                    depth++;
                }
                return depth;
            }
        };
    }

    private static boolean open(BlockGetter level, BlockPos.MutableBlockPos pos, int x, int y, int z) {
        return level.getFluidState(pos.set(x, y, z)).isSource() && level.getFluidState(pos).is(FluidTags.WATER) && !level.getFluidState(pos.set(x, y + 1, z)).is(FluidTags.WATER);
    }

    /** How open the water is at a place of a surface, from 0 to 1. */
    private static double open(Level level, Side side, double x, int y, double z) {
        return corners(level, side.corners, x, y, z, Shore::corner);
    }

    /** How far its surface may go down there. */
    private static double fall(Level level, Side side, double x, int y, double z) {
        return corners(level, side.falls, x, y, z, Shore::fall);
    }

    private interface Corner {
        float of(Shore.Blocks blocks, int x, int z);
    }

    private static double corners(Level level, Long2FloatOpenHashMap known, double x, int y, double z, Corner corner) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        Shore.Blocks blocks = blocks(level, y);
        float[] c = new float[4];
        for (int i = 0; i < 4; i++) {
            int cx = bx + (i & 1), cz = bz + (i >> 1);
            long key = BlockPos.asLong(cx, y, cz);
            if (known.containsKey(key)) {
                c[i] = known.get(key);
            } else {
                c[i] = corner.of(blocks, cx, cz);
                known.put(key, c[i]);
            }
        }
        return Shore.between(c[0], c[1], c[2], c[3], x - bx, z - bz);
    }

    /** The surface of the water at a place: its height, how open it is, and whose it is. */
    public record Surface(double y, double open, WaterState state) {}

    /** The surface over or under a place, if it is in the water of a Blender scene or close over it; otherwise null. */
    public static Surface surface(Level level, double x, double y, double z) {
        return surface(level, side(level).states, x, y, z);
    }

    /** @param states the waters at the moment that matters */
    public static Surface surface(Level level, List<WaterState> states, double x, double y, double z) {
        WaterState state = states.isEmpty() ? null : at(states, x, z);
        if (state == null) {
            return null;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        Flood.Tile tile = state.story != null ? side(level).shores.at(level, bx, bz) : null;
        int tx = Math.floorMod(bx, Flood.TILE), tz = Math.floorMod(bz, Flood.TILE), sea = tile == null ? Flood.NONE : tile.sea(tx, tz);
        double far = sea == Flood.NONE ? -1 : tile.distance(tx + x - bx, tz + z - bz);
        Deluge.Result deluge = state.story == null ? null : side(level).deluges.known(bx, bz);
        if (deluge != null) {
            Surface flood = flood(state, deluge, x, y, z, sea, far);
            if (flood != null) {
                return flood;
            }
        }
        FluidState fluid = level.getFluidState(pos.set(bx, by, bz));
        if (fluid.is(FluidTags.WATER)) {
            for (int i = 0; i < 64; i++) {
                FluidState above = level.getFluidState(pos.set(bx, by + 1, bz));
                if (!above.is(FluidTags.WATER)) {
                    break;
                }
                by++;
                fluid = above;
            }
        } else {
            by = Math.min(by, level.getMaxY() + 1); // a wave may be higher than the world
            fluid = level.getFluidState(pos.set(bx, by, bz));
            int down = (int) Math.ceil(Math.min(state.reach() - (y - by) + 1, by - level.getMinY()));
            for (int i = 0; i < down && !fluid.is(FluidTags.WATER) && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty(); i++) {
                fluid = level.getFluidState(pos.set(bx, --by, bz));
            }
            if (!fluid.is(FluidTags.WATER)) {
                return null;
            }
        }
        double open = fluid.isSource() && state.reach() > 0 ? open(level, side(level), x, by, z) : 0;
        boolean both = true;
        if (deluge != null && deluge.over(bx, by, bz)) {
            open = state.calm(open, far); // the waves of the sea go over it, it does not follow them
        } else if (by == sea && deluge != null && deluge.sea[deluge.column(bx, bz)]) { // not a pond behind a wall
            open = state.open(open, far);
            both = false;
        }
        double fall = state.reach() > 0 ? fall(level, side(level), x, by, z) : 0;
        return new Surface(by + fluid.getHeight(level, pos.set(bx, by, bz)) + state.offset(x, z, open, fall, both), open, state);
    }

    /** The water that a wave has brought where there is none, or over the one that is there; null for nothing. */
    private static Surface flood(WaterState state, Deluge.Result deluge, double x, double y, double z, int sea, double far) {
        int place = deluge.at((int) Math.floor(x), y, (int) Math.floor(z));
        if (place < 0) {
            return null;
        }
        double open = state.open(0, far), wave = far < 0 || state.surge <= 0 ? Double.NEGATIVE_INFINITY : sea + STILL + state.offset(x, z, open);
        double top = deluge.level(place, wave, state.clock);
        if (top < deluge.floor[place] + FILM) {
            return null;
        }
        return top >= wave - 1e-6 && top <= wave + 1e-6 ? new Surface(top, open, state) : new Surface(top, 0, state); // what stays in a hollow is still
    }

    /** The surface of still water in its block; and less than this is not a flood, in blocks. */
    public static final double STILL = Deluge.STILL, FILM = 0.1;

    /** The surface under a boat, which is wider than a wave is sharp. */
    public static Surface under(Entity boat) {
        return under(boat, boat.getX(), boat.getZ());
    }

    private static Surface under(Entity boat, double x, double z) {
        AABB box = boat.getBoundingBox();
        Surface middle = surface(boat.level(), x, box.minY, z);
        if (middle == null) {
            return null;
        }
        double sum = middle.y, n = 1, r = boat.getBbWidth() * 0.35;
        for (int i = 0; i < 4; i++) {
            Surface side = surface(boat.level(), x + (i < 2 ? r : -r), box.minY, z + (i % 2 == 0 ? r : -r));
            if (side != null) {
                sum += side.y;
                n++;
            }
        }
        return new Surface(sum / n, middle.open, middle.state);
    }

    // ---------------------------------------------------------------- boats

    /** How deep a boat is in the water when nothing moves, in blocks: where its weight and the push of Minecraft are equal. */
    private static final double DRAUGHT = 0.366;
    /** A boat this close over the surface goes down with it. */
    private static final double CLOSE = 0.75;

    /** A wave has gone over the boat for good: not only a crest that it has no time to climb. */
    public static boolean sunk(Surface surface, Entity boat) {
        double rise = surface.open > 0 ? Math.abs(surface.state.rise(boat.getX(), boat.getZ(), surface.open)) / 20 : 0;
        return boat.getBoundingBox().maxY + 1.2 + rise * 6 < surface.y;
    }

    /** A boat moves with the water under it. After Minecraft has slowed it down and before it moves, where its moves are decided. */
    public static void sail(Entity boat) {
        Level level = boat.level();
        if (side(level).states.isEmpty()) {
            return;
        }
        Surface surface = under(boat);
        if (surface == null || surface.state.on(Key.SOLID) || surface.y < boat.getY() - CLOSE || sunk(surface, boat)) {
            return;
        }
        WaterState state = surface.state;
        Vec3 v = boat.getDeltaMovement();
        double x = v.x, y = v.y, z = v.z, push = state.get(Key.WAVE_PUSH);
        double[] carried = state.carry(boat.getX(), boat.getZ(), surface.open), slope = state.slope(boat.getX(), boat.getZ(), surface.open);
        double wx = (state.currentX + carried[0]) / 20, wz = (state.currentZ + carried[1]) / 20;
        // Minecraft brakes it by a tenth, as if the water stood still: it is the water that goes by
        x += wx * 0.1;
        z += wz * 0.1;
        double thick = state.get(Key.VISCOSITY);
        if (thick > 1) {
            double left = Math.pow(0.8, thick - 1);
            x = wx + (x - wx) * left;
            z = wz + (z - wz) * left;
        } else if (thick < 1 && x * x + z * z < 0.36) {
            double more = Math.min(1.08, Math.pow(0.8, thick - 1)); // less than the brake
            x *= more;
            z *= more;
        }
        // down the side of the wave, as on a hill
        double steep = Math.hypot(slope[0], slope[1]), slide = 0.02 * push / Math.max(1, steep);
        x -= slope[0] * slide;
        z -= slope[1] * slide;
        if (surface.open > 0 && state.height[0] > 0) { // on the surface, however fast it goes up or down
            Surface next = under(boat, boat.getX() + x, boat.getZ() + z);
            if (next != null) {
                double buoyancy = Math.max(0, state.get(Key.BUOYANCY)), deep = DRAUGHT * (buoyancy < 1 ? 2 - buoyancy : 1 / buoyancy);
                double whole = next.y - deep - boat.getY(); // half of what is missing, besides what the surface does in this tick
                double goes = next.y - surface.y + state.rise(boat.getX(), boat.getZ(), surface.open) / 20;
                y += (Math.clamp((whole + goes) / 2, -4, 4) - y) * 0.7;
            }
        }
        boat.setDeltaMovement(x, y, z);
    }

    /** How a boat leans: its mast goes this far along x and z for each block up. Follows {@code before} little by little. */
    public static double[] lean(Entity boat, double[] before) {
        double tx = 0, tz = 0, quick = 0.2; // in the air, it finds its balance again
        Level level = boat.level();
        if (!side(level).states.isEmpty()) {
            Surface middle = under(boat);
            if (middle != null && middle.y > boat.getY() - CLOSE && !sunk(middle, boat)) {
                double r = boat.getBbWidth() * 0.45;
                double[] h = new double[4];
                for (int i = 0; i < 4; i++) {
                    Surface side = surface(level, boat.getX() + (i == 0 ? r : i == 1 ? -r : 0), boat.getY(), boat.getZ() + (i == 2 ? r : i == 3 ? -r : 0));
                    h[i] = side == null ? middle.y : side.y;
                }
                tx = (h[1] - h[0]) / (2 * r);
                tz = (h[3] - h[2]) / (2 * r);
                double steep = Math.hypot(tx, tz);
                if (steep > STEEPEST) {
                    tx *= STEEPEST / steep;
                    tz *= STEEPEST / steep;
                }
                quick = 0.5;
            }
        } else if (before[0] == 0 && before[1] == 0) {
            return before;
        }
        tx = before[0] + (tx - before[0]) * quick;
        tz = before[1] + (tz - before[1]) * quick;
        return Math.abs(tx) + Math.abs(tz) < 1e-4 ? LEVEL : new double[] {tx, tz};
    }

    public static final double[] LEVEL = new double[2];
    /** 60 degrees. */
    private static final double STEEPEST = 1.73;

    // ---------------------------------------------------------------- what is in it

    /** As fast as a thing floats up, in blocks a tick. */
    private static final double RISE = 0.15;
    /** Over this, feet stand on solid water rather than in it. */
    private static final double SINK = 0.6;

    private static boolean stands(Surface surface, Entity entity) {
        return surface.state.on(Key.SOLID) && entity.getY() > surface.y - SINK;
    }

    /** The surface for what touches this water, or null where it is as Minecraft made it. */
    public static Surface bath(Entity entity) {
        return dry(entity) ? null : surface(entity.level(), entity.getX(), entity.getY(), entity.getZ());
    }

    /** How much water there is over the feet; 0 on solid water. */
    public static double height(Surface surface, Entity entity) {
        return stands(surface, entity) ? 0 : Math.max(0, surface.y - entity.getBoundingBox().minY);
    }

    /** A player moves in their own game, everything else on the server. */
    private static boolean moves(Entity entity) {
        return entity.level().isClientSide() ? entity.isLocalInstanceAuthoritative() : !(entity instanceof ServerPlayer);
    }

    /** What the water does to an entity this tick, besides what Minecraft does. */
    public static void push(Entity entity) {
        Level level = entity.level();
        if (side(level).states.isEmpty() || entity.noPhysics || entity.isSpectator()) {
            return;
        }
        Surface surface = bath(entity);
        if (surface == null) {
            return;
        }
        WaterState state = surface.state;
        if (stands(surface, entity)) {
            if (moves(entity) && !entity.isPassenger() && entity.getY() < surface.y && entity.getDeltaMovement().y <= 0.05) {
                entity.setPos(entity.getX(), surface.y, entity.getZ()); // a wave goes up under the feet
            }
            return;
        }
        double height = height(surface, entity);
        if (height <= 0) {
            return;
        }
        float damage = state.get(Key.DAMAGE);
        if (damage != 0 && level instanceof ServerLevel server && entity instanceof LivingEntity living && living.tickCount % 10 == 0) {
            if (damage > 0) {
                living.hurtServer(server, living.damageSources().magic(), damage / 2);
            } else {
                living.heal(-damage / 2);
            }
        }
        if (!moves(entity) || !entity.isPushedByFluid() || entity.isPassenger() || entity instanceof AbstractBoat) {
            return; // boats: sail
        }
        double under = Math.clamp(height / Math.max(0.1, entity.getBbHeight()), 0, 1);
        Vec3 v = entity.getDeltaMovement();
        double viscosity = state.get(Key.VISCOSITY), x = v.x, y = v.y, z = v.z;
        if (viscosity > 1) {
            double left = Math.pow(0.8, viscosity - 1);
            x *= left;
            y *= left;
            z *= left;
        } else if (viscosity < 1 && entity instanceof LivingEntity && x * x + z * z < 0.36) {
            double more = Math.min(1.2, Math.pow(0.8, viscosity - 1));
            x *= more;
            z *= more;
        }
        double buoyancy = state.get(Key.BUOYANCY) - 1;
        if (buoyancy < 0) {
            y += buoyancy * 0.04 * under;
        } else if (y < RISE) { // not so fast that it leaves the water
            y = Math.min(RISE, y + buoyancy * 0.02 * under);
        }
        // deeper, the water moves less, and all the less as the waves are short
        double deep = surface.open <= 0 ? 0 : Math.exp(-Math.max(0, height - entity.getBbHeight() - 1) * 2 * Math.PI / Math.max(0.5, state.get(Key.WAVE_LENGTH)));
        if (deep > 0.05) {
            double[] slope = state.slope(entity.getX(), entity.getZ(), surface.open); // down the side of the wave
            double push = 0.02 * state.get(Key.WAVE_PUSH) * deep;
            x -= Math.clamp(slope[0], -1, 1) * push;
            z -= Math.clamp(slope[1], -1, 1) * push;
            double[] carried = state.carry(entity.getX(), entity.getZ(), surface.open); // and with it
            double wx = carried[0] * deep / 20, wz = carried[1] * deep / 20;
            if (entity instanceof LivingEntity) { // water brakes it by a fifth
                x += wx * 0.2;
                z += wz * 0.2;
            } else {
                x += (wx - x) * 0.1 * deep;
                z += (wz - z) * 0.1 * deep;
            }
        }
        double cx = state.currentX / 20, cz = state.currentZ / 20, c = Math.sqrt(cx * cx + cz * cz);
        if (c > 1e-5) {
            double along = (x * cx + z * cz) / c;
            if (along < c) {
                double pull = (c - along) * 0.25 / c;
                x += cx * pull;
                z += cz * pull;
            }
        }
        if (x != v.x || y != v.y || z != v.z) {
            entity.setDeltaMovement(x, y, z);
        }
    }

    /** It is on the waves, or in them, even where Minecraft sees only air. */
    public static boolean afloat(Entity entity) {
        Surface surface = bath(entity);
        return surface != null && entity.getY() < surface.y + 1;
    }

    public static boolean breathable(Entity entity) {
        Surface surface = bath(entity);
        return surface != null && surface.state.on(Key.BREATHABLE);
    }

    /** The solid water under what comes from above, or null. */
    public static List<VoxelShape> floor(Level level, Entity source, AABB area) {
        if (source == null || side(level).states.stream().noneMatch(state -> state.on(Key.SOLID)) || area.getXsize() > 16 || area.getZsize() > 16) {
            return List.of();
        }
        List<VoxelShape> floors = new ArrayList<>();
        for (int x = (int) Math.floor(area.minX); x < area.maxX; x++) {
            for (int z = (int) Math.floor(area.minZ); z < area.maxZ; z++) {
                // where the feet are in this column: the same height as what lifts them
                double px = Math.clamp(source.getX(), x, x + 1), pz = Math.clamp(source.getZ(), z, z + 1);
                Surface surface = surface(level, Math.min(px, x + 0.999), area.minY, Math.min(pz, z + 0.999));
                if (surface == null || !stands(surface, source) || source.getY() <= surface.y - 1e-3) {
                    continue;
                }
                AABB floor = new AABB(x, surface.y - 0.2, z, x + 1, surface.y, z + 1);
                if (floor.intersects(area)) { // the server takes anything else for a wall the player went through
                    floors.add(Shapes.create(floor));
                }
            }
        }
        return floors;
    }

    /** How fast water spreads from a block: 1 as in Minecraft, 0 not at all. */
    public static float flow(Level level, BlockPos pos) {
        WaterState state = at(level, pos.getX() + 0.5, pos.getZ() + 0.5);
        return state == null ? 1 : state.get(Key.FLOW);
    }

}
