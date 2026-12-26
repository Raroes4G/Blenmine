package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.physics.PhysicsServer;
import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.solid.SolidScene;
import blendermine.core.water.Vessel;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * Objects of Blender that hold the water of Minecraft, moving or not (extra "tight", see {@code tight.py}). A wall stops the water that
 * flows from block to block; a basin is a part of the world whose water has one height, that goes up and down through what is open
 * around it; a vessel carries its own water, which weighs on it.
 */
public final class Tanks {
    /** The most blocks of a basin. */
    private static final int LARGEST = 20_000;

    private static final class Basin {
        final String id;
        int x0, y0, z0, nx, ny, nz;
        ServerLevel level;
        /** Which of its blocks may hold water; how many of them there are at each height. */
        boolean[] open;
        int[] area;
        double height = Double.NaN, shown = Double.NaN, flow, fill;
        long looked = Long.MIN_VALUE;
        /** Blocks inside and outside that touch: x, y, z of the inner one, and the direction. */
        final List<int[]> sides = new ArrayList<>();
        final List<Boolean> closed = new ArrayList<>();

        Basin(String id) {
            this.id = id;
        }

        boolean has(int x, int y, int z) {
            return open != null && x >= x0 && y >= y0 && z >= z0 && x < x0 + nx && y < y0 + ny && z < z0 + nz && open[((z - z0) * ny + y - y0) * nx + x - x0];
        }

        double volume(double height) {
            double sum = 0;
            for (int y = 0; y < ny; y++) {
                sum += area[y] * Math.clamp(height - y0 - y, 0, 1);
            }
            return sum;
        }

        double height(double volume) {
            for (int y = 0; y < ny; y++) {
                if (area[y] > 0 && volume <= area[y]) {
                    return y0 + y + Math.max(0, volume) / area[y];
                }
                volume -= area[y];
            }
            return y0 + ny;
        }
    }

    private static final class Hold {
        double fill;
        double sent = -1;
        double spilt;
        /** Newtons are for the physics: what it weighs, what it keeps out, and where. */
        double[] load;
    }

    private static final Map<String, Basin> basins = new LinkedHashMap<>();
    private static final Map<String, Hold> holds = new HashMap<>();
    private static final Map<SceneModel.Mesh, Vessel> vessels = new WeakHashMap<>();
    /** Dimensions where something stops the water: the names of the scenes. */
    private static volatile Map<String, List<Wall>> walls = Map.of();
    private static final Map<Long, Boolean> asked = new HashMap<>();
    private static long askedAt = Long.MIN_VALUE;
    private static Path file;
    private static JsonObject saved = new JsonObject();
    private static boolean unwritten;

    private record Wall(String scene, String key) {}

    private Tanks() {}

    // ---------------------------------------------------------------- walls

    /** Whether an object of Blender stands between the middles of two blocks that touch. */
    public static boolean blocked(BlockGetter getter, BlockPos from, BlockPos to) {
        if (walls.isEmpty() || !(getter instanceof ServerLevel level)) {
            return false;
        }
        List<Wall> here = walls.get(name(level));
        SceneServer scenes = WorldScenes.get();
        if (here == null || scenes == null) {
            return false;
        }
        long time = level.getGameTime();
        if (time != askedAt) {
            askedAt = time;
            asked.clear();
        }
        BlockPos low = from.compareTo(to) < 0 ? from : to;
        int axis = from.getX() != to.getX() ? 0 : from.getY() != to.getY() ? 1 : 2;
        long key = low.asLong() * 3 + axis;
        Boolean known = asked.get(key);
        if (known != null) {
            return known;
        }
        double[] a = {from.getX() + 0.5, from.getY() + 0.5, from.getZ() + 0.5}, b = {to.getX() + 0.5, to.getY() + 0.5, to.getZ() + 0.5};
        int hits = 0;
        for (int i = 0; i < 5 && hits < 3; i++) { // most of the opening, not a hinge that is in the way
            double[] p = a.clone(), q = b.clone();
            if (i > 0) {
                int side = (axis + 1 + (i - 1) / 2) % 3;
                double by = i % 2 == 0 ? 0.3 : -0.3;
                p[side] += by;
                q[side] += by;
            }
            for (Wall wall : here) {
                SolidScene solid = scenes.solid(wall.scene);
                SceneEntry entry = scenes.get(wall.scene);
                if (solid != null && entry != null && solid.between(wall.key, p, q, time + 1, entry.playing())) {
                    hits++;
                    break;
                }
            }
        }
        asked.put(key, hits >= 3);
        return hits >= 3;
    }

    /** The water of a basin does as the basin says. */
    public static boolean holds(ServerLevel level, BlockPos pos) {
        for (Basin basin : basins.values()) {
            if (basin.level == level && basin.has(pos.getX(), pos.getY(), pos.getZ())) {
                return true;
            }
        }
        return false;
    }

    private static String name(Level level) {
        return level.dimension().identifier().toString();
    }

    // ---------------------------------------------------------------- every tick

    static void tick(MinecraftServer server, SceneServer scenes) {
        Map<String, List<Wall>> now = new HashMap<>();
        Set<String> alive = new HashSet<>();
        JsonObject news = new JsonObject();
        long time = server.overworld().getGameTime() + 1;
        scenes.extras("tight", (entry, model) -> {
            ServerLevel level = Wreckers.level(server, entry.dimension());
            if (!entry.placed() || level == null) {
                return;
            }
            JsonObject json = model.extra("tight").json;
            boolean near = level.isPositionEntityTicking(BlockPos.containing(entry.x(), entry.y(), entry.z()));
            for (JsonElement element : json.getAsJsonArray("walls")) {
                for (JsonElement key : element.getAsJsonObject().getAsJsonArray("keys")) {
                    now.computeIfAbsent(entry.dimension(), d -> new ArrayList<>()).add(new Wall(entry.id(), key.getAsString()));
                    if (near) {
                        stir(level, scenes.solid(entry.id()), key.getAsString(), time, entry.playing());
                    }
                }
            }
            for (JsonElement element : json.getAsJsonArray("basins")) {
                JsonObject one = element.getAsJsonObject();
                String id = entry.id() + "|" + one.get("name").getAsString();
                alive.add(id);
                if (near && !scenes.looked(entry.id())) {
                    basin(level, entry, one, basins.computeIfAbsent(id, Basin::new));
                }
            }
            JsonObject told = new JsonObject();
            for (JsonElement element : json.getAsJsonArray("vessels")) {
                JsonObject one = element.getAsJsonObject();
                String name = one.get("name").getAsString(), id = entry.id() + "|" + name;
                alive.add(id);
                Hold hold = holds.computeIfAbsent(id, key -> {
                    Hold made = new Hold();
                    made.fill = saved.has(key) ? saved.get(key).getAsDouble() : one.get("fill").getAsDouble();
                    return made;
                });
                if (near) {
                    vessel(level, scenes, entry, model, one, name, hold, time);
                }
                if (Math.abs(hold.fill - hold.sent) > 0.002 || hold.sent != hold.fill && server.getTickCount() % 20 == 0) {
                    hold.sent = hold.fill;
                    told.addProperty(name, Math.round(hold.fill * 1e4) / 1e4);
                }
            }
            if (told.size() > 0) {
                news.add(entry.id(), told);
            }
        });
        walls = now;
        basins.keySet().retainAll(alive);
        holds.keySet().retainAll(alive);
        run();
        if (news.size() > 0) {
            unwritten = true;
            scenes.broadcast(message(news));
        }
        if (unwritten && server.getTickCount() % 200 == 0) {
            store();
        }
    }

    private static Message message(JsonObject news) {
        JsonObject json = Message.json("scene_water");
        json.add("scenes", news);
        return Message.of(json);
    }

    /** For someone who comes. */
    static Message all() {
        JsonObject all = new JsonObject();
        holds.forEach((id, hold) -> {
            String scene = id.substring(0, id.indexOf('|'));
            if (!all.has(scene)) {
                all.add(scene, new JsonObject());
            }
            all.getAsJsonObject(scene).addProperty(id.substring(id.indexOf('|') + 1), Math.round(hold.fill * 1e4) / 1e4);
        });
        return message(all);
    }

    /** A gate moves: the water near it looks again where it can go. */
    private static void stir(ServerLevel level, SolidScene solid, String key, long time, boolean playing) {
        if (solid == null) {
            return;
        }
        Set<Long> cells = new HashSet<>();
        double[] speed = solid.sweep(key, time, playing, 2000, (x, y, z) -> {
            if (cells.size() < 3000) {
                cells.add(BlockPos.asLong(x, y, z));
            }
        });
        if (speed == null) {
            return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Set<Long> seen = new HashSet<>();
        for (long cell : cells) {
            for (int i = -1; i < 6; i++) {
                pos.set(cell);
                if (i >= 0) {
                    pos.move(Direction.from3DDataValue(i));
                }
                if (seen.add(pos.asLong()) && level.isLoaded(pos)) {
                    FluidState fluid = level.getFluidState(pos);
                    if (!fluid.isEmpty()) {
                        level.scheduleTick(pos.immutable(), fluid.getType(), 2);
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- basins

    private static void basin(ServerLevel level, SceneEntry entry, JsonObject one, Basin basin) {
        JsonArray b = one.getAsJsonArray("box");
        double[] low = {1e30, 1e30, 1e30}, high = {-1e30, -1e30, -1e30};
        for (int i = 0; i < 8; i++) {
            double[] p = Motion.world(entry, new double[] {b.get((i & 1) * 3).getAsDouble(), b.get((i >> 1 & 1) * 3 + 1).getAsDouble(), b.get((i >> 2) * 3 + 2).getAsDouble()});
            for (int k = 0; k < 3; k++) {
                low[k] = Math.min(low[k], p[k]);
                high[k] = Math.max(high[k], p[k]);
            }
        }
        int x0 = (int) Math.floor(low[0] + 0.05), y0 = (int) Math.floor(low[1] + 0.05), z0 = (int) Math.floor(low[2] + 0.05), nx = (int) Math.ceil(high[0] - 0.05) - x0,
                ny = (int) Math.ceil(high[1] - 0.05) - y0, nz = (int) Math.ceil(high[2] - 0.05) - z0;
        if (nx < 1 || ny < 1 || nz < 1 || (long) nx * ny * nz > LARGEST) {
            return;
        }
        basin.flow = one.get("flow").getAsDouble();
        boolean moved = basin.level != level || basin.x0 != x0 || basin.y0 != y0 || basin.z0 != z0 || basin.nx != nx || basin.ny != ny || basin.nz != nz;
        long time = level.getGameTime();
        if (!moved && time - basin.looked < 20) {
            return;
        }
        basin.looked = time;
        basin.level = level;
        basin.x0 = x0;
        basin.y0 = y0;
        basin.z0 = z0;
        basin.nx = nx;
        basin.ny = ny;
        basin.nz = nz;
        boolean[] open = new boolean[nx * ny * nz];
        int[] area = new int[ny];
        double there = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0, i = 0; z < nz; z++) {
            for (int y = 0; y < ny; y++) {
                for (int x = 0; x < nx; x++, i++) {
                    BlockState state = level.getBlockState(pos.set(x0 + x, y0 + y, z0 + z));
                    if (state.isAir() || state.getBlock() instanceof LiquidBlock && state.getFluidState().is(FluidTags.WATER)) {
                        open[i] = true;
                        area[y]++;
                        there += state.getFluidState().isEmpty() ? 0 : state.getFluidState().getHeight(level, pos) > 0.95F ? 1 : state.getFluidState().getAmount() / 8.0;
                    }
                }
            }
        }
        basin.open = open;
        basin.area = area;
        if (Double.isNaN(basin.height)) { // what it held, or what is there, or what Blender says
            double most = basin.volume(y0 + ny);
            basin.height = saved.has(basin.id) ? Math.clamp(saved.get(basin.id).getAsDouble(), y0, y0 + ny) : basin.height(Math.max(there, one.get("fill").getAsDouble() * most));
            basin.shown = Double.NaN;
        }
        basin.sides.clear();
        basin.closed.clear();
        for (int z = 0, i = 0; z < nz; z++) {
            for (int y = 0; y < ny; y++) {
                for (int x = 0; x < nx; x++, i++) {
                    if (!open[i] || x > 0 && x < nx - 1 && z > 0 && z < nz - 1) {
                        continue;
                    }
                    for (Direction side : Direction.Plane.HORIZONTAL) {
                        int ox = x0 + x + side.getStepX(), oz = z0 + z + side.getStepZ();
                        if (ox >= x0 && ox < x0 + nx && oz >= z0 && oz < z0 + nz) {
                            continue;
                        }
                        BlockState out = level.getBlockState(pos.set(ox, y0 + y, oz));
                        if (out.getCollisionShape(level, pos).isEmpty()) {
                            basin.sides.add(new int[] {x0 + x, y0 + y, z0 + z, side.get3DDataValue()});
                        }
                    }
                }
            }
        }
    }

    /** The top of the water that holds this block, or where it is when there is none: NaN. */
    private static double outside(ServerLevel level, BlockPos pos) {
        FluidState fluid = level.getFluidState(pos);
        if (!fluid.is(FluidTags.WATER)) {
            return Double.NaN;
        }
        BlockPos.MutableBlockPos at = pos.mutable();
        for (int i = 0; i < 64; i++) {
            FluidState above = level.getFluidState(at.move(Direction.UP));
            if (!above.is(FluidTags.WATER)) {
                at.move(Direction.DOWN);
                break;
            }
            fluid = above;
        }
        return at.getY() + (fluid.getAmount() >= 8 ? 1 : fluid.getAmount() / 8.0);
    }

    private static void run() {
        Map<Basin, Double> change = new HashMap<>();
        for (Basin basin : basins.values()) {
            if (basin.open == null || basin.level == null) {
                continue;
            }
            double surface = 0;
            for (int y = 0; y < basin.ny; y++) {
                surface = Math.max(surface, basin.area[y]);
            }
            for (int[] side : basin.sides) {
                BlockPos in = new BlockPos(side[0], side[1], side[2]), out = in.relative(Direction.from3DDataValue(side[3]));
                if (blocked(basin.level, in, out)) {
                    continue;
                }
                Basin other = null;
                for (Basin one : basins.values()) {
                    other = one != basin && one.level == basin.level && one.has(out.getX(), out.getY(), out.getZ()) ? one : other;
                }
                double there = other != null ? other.height : outside(basin.level, out), y = side[1];
                if (Double.isNaN(there)) {
                    there = y; // it falls away
                    if (basin.height > y + 0.12 && basin.level.getBlockState(out).isAir()) {
                        int much = Math.clamp((int) Math.round((basin.height - y) * 7), 1, 7);
                        basin.level.setBlock(out, Fluids.WATER.getFlowing(much, false).createLegacyBlock(), Block.UPDATE_ALL);
                        basin.level.scheduleTick(out, Fluids.FLOWING_WATER, 5);
                    }
                }
                double high = Math.max(basin.height, there), low = Math.max(Math.min(basin.height, there), y), wet = Math.clamp(high - y, 0, 1);
                if (wet <= 0 || high - low < 1e-4) {
                    continue;
                }
                double much = basin.flow * wet * Math.sqrt(2 * 9.81 * (high - low)) / 20;
                much = Math.min(much, (high - low) * Math.max(surface, 1) * 0.25 / Math.max(1, basin.sides.size() * 0.25));
                if (other != null && System.identityHashCode(other) < System.identityHashCode(basin)) {
                    continue; // the other one counts it
                }
                double sign = basin.height > there ? -1 : 1;
                change.merge(basin, sign * much, Double::sum);
                if (other != null) {
                    change.merge(other, -sign * much, Double::sum);
                }
            }
        }
        change.forEach((basin, much) -> {
            basin.height = basin.height(basin.volume(basin.height) + much);
            unwritten = true;
        });
        basins.values().forEach(Tanks::show);
    }

    /** The blocks say what the height is, to an eighth of a block. */
    private static void show(Basin basin) {
        if (basin.open == null) {
            return;
        }
        double rounded = Math.round(basin.height * 8) / 8.0;
        if (rounded == basin.shown) {
            return;
        }
        double from = Double.isNaN(basin.shown) ? basin.y0 : Math.min(rounded, basin.shown), to = Double.isNaN(basin.shown) ? basin.y0 + basin.ny : Math.max(rounded, basin.shown);
        basin.shown = rounded;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = Math.max(0, (int) Math.floor(from) - basin.y0 - 1); y < basin.ny && basin.y0 + y < to + 1; y++) {
            int amount = (int) Math.round(Math.clamp(rounded - basin.y0 - y, 0, 1) * 8);
            BlockState state = amount == 0 ? Blocks.AIR.defaultBlockState() : amount == 8 ? Blocks.WATER.defaultBlockState() : Fluids.WATER.getFlowing(amount, false).createLegacyBlock();
            for (int z = 0; z < basin.nz; z++) {
                for (int x = 0; x < basin.nx; x++) {
                    if (basin.open[(z * basin.ny + y) * basin.nx + x] && basin.level.isLoaded(pos.set(basin.x0 + x, basin.y0 + y, basin.z0 + z))) {
                        BlockState was = basin.level.getBlockState(pos);
                        if (was != state && (was.isAir() || was.getBlock() instanceof LiquidBlock)) {
                            basin.level.setBlock(pos, state, Block.UPDATE_CLIENTS | (x == 0 || z == 0 || x == basin.nx - 1 || z == basin.nz - 1 ? Block.UPDATE_NEIGHBORS : 0));
                        }
                    }
                }
            }
        }
    }

    /** The height of the water of a basin: for the tests, and for scripts. NaN if there is none. */
    public static double height(String scene, String object) {
        Basin basin = basins.get(scene + "|" + object);
        return basin == null ? Double.NaN : basin.height;
    }

    // ---------------------------------------------------------------- vessels

    private static void vessel(ServerLevel level, SceneServer scenes, SceneEntry entry, SceneModel model, JsonObject one, String name, Hold hold, long time) {
        SceneModel.Instance instance = null;
        for (SceneModel.Instance each : model.instances()) {
            instance = each.key().equals(name) ? each : instance;
        }
        SceneModel.Mesh mesh = instance == null ? null : model.mesh(instance.mesh());
        Vessel vessel = mesh == null ? null : vessels.computeIfAbsent(mesh, Vessel::of);
        float[] matrix = instance == null ? null : Portals.matrix(scenes, entry, model, instance, time);
        hold.load = null;
        if (vessel == null || matrix[15] == 0) {
            return;
        }
        double[] m = PhysicsServer.toWorld(entry, matrix);
        Vessel.Tilt tilt = vessel.tilt(m);
        Vessel.Tilt straight = tilt;
        double cell = vessel.cell(m), all = hold(vessel, mesh, m) * cell, room = tilt.cells * cell, water = hold.fill * all;
        double before = water;
        double[] flow = new double[3];
        Nature nature = WorldScenes.nature();
        double rim = m[7] + tilt.rim, bottom = m[7] + tilt.bottom();
        double[] middle = tilt.middle(1e30);
        if (middle != null) {
            double x = m[0] * middle[0] + m[1] * middle[1] + m[2] * middle[2] + m[3], z = m[8] * middle[0] + m[9] * middle[1] + m[10] * middle[2] + m[11];
            double sea = nature.water(entry.dimension(), x, Math.min(rim, bottom + (rim - bottom) * 0.5), z, flow);
            sea = Double.isNaN(sea) ? nature.water(entry.dimension(), x, bottom + 0.05, z, flow) : sea;
            double inside = tilt.level(water / cell), top = Double.isNaN(inside) ? bottom : m[7] + inside;
            if (!Double.isNaN(sea) && sea > rim + 0.01) { // over its edge
                water += all * Math.min(1, 0.25 + 1.6 * Math.sqrt(sea - rim)) / 20;
            }
            double leak = one.get("leak").getAsDouble() / 20;
            if (leak > 0) {
                water += !Double.isNaN(sea) && sea > top + 0.01 ? leak : -leak;
            }
        }
        water = Math.clamp(water, 0, all);
        if (water > room) { // it leans: what it cannot hold goes
            double spilt = Math.min(water - room, Math.max(all * 0.12, (water - room) * 0.4));
            water -= spilt;
            hold.spilt += spilt;
            if (spilt > 0.0005) {
                double[] at = lowest(m, mesh);
                level.sendParticles(ParticleTypes.SPLASH, at[0], at[1], at[2], (int) Math.clamp(spilt * 200, 2, 30), 0.15, 0.1, 0.15, 0.1);
                level.sendParticles(ParticleTypes.FALLING_WATER, at[0], at[1], at[2], (int) Math.clamp(spilt * 200, 2, 24), 0.12, 0.05, 0.12, 0);
                if (hold.spilt > 0.4) { // a puddle, for a moment
                    BlockPos ground = BlockPos.containing(at[0], at[1], at[2]);
                    for (int i = 0; i < 12 && level.getBlockState(ground.below()).isAir(); i++) {
                        ground = ground.below();
                    }
                    if (level.getBlockState(ground).isAir()) {
                        level.setBlock(ground, Fluids.WATER.getFlowing(Math.clamp((int) (hold.spilt * 6), 2, 7), false).createLegacyBlock(), Block.UPDATE_ALL);
                        level.scheduleTick(ground, Fluids.FLOWING_WATER, 15);
                    }
                    hold.spilt = 0;
                }
            }
        }
        hold.fill = all < 1e-9 ? 0 : Math.clamp(water / all, 0, 1);
        if (Math.abs(water - before) > 1e-9) {
            unwritten = true;
        }
        double[] where = straight.middle(Double.isNaN(tilt.level(water / cell)) ? -1e30 : tilt.level(water / cell));
        if (one.get("sinks").getAsBoolean() && model.physical() != null) {
            where = where == null ? middle : where;
            hold.load = where == null ? null : new double[] {hold.fill, all, m[0] * where[0] + m[1] * where[1] + m[2] * where[2] + m[3],
                    m[4] * where[0] + m[5] * where[1] + m[6] * where[2] + m[7], m[8] * where[0] + m[9] * where[1] + m[10] * where[2] + m[11]};
        }
    }

    private static final Map<SceneModel.Mesh, Integer> upright = new WeakHashMap<>();

    /** Cells that it fills when it stands as Blender has it: its size. */
    private static int hold(Vessel vessel, SceneModel.Mesh mesh, double[] m) {
        return upright.computeIfAbsent(mesh, key -> {
            double up = Math.sqrt(m[4] * m[4] + m[5] * m[5] + m[6] * m[6]);
            int best = 0;
            for (int axis = 0; axis < 3; axis++) { // the way in which it holds the most
                for (int sign = -1; sign <= 1; sign += 2) {
                    double[] one = new double[12];
                    one[4 + axis] = sign * up;
                    best = Math.max(best, vessel.tilt(one).cells);
                }
            }
            return Math.max(best, vessel.tilt(m).cells);
        });
    }

    /** The lowest corner of its upper half: where it pours. */
    private static double[] lowest(double[] m, SceneModel.Mesh mesh) {
        double[] best = null, middle = new double[3];
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < mesh.corners(); i++) {
                int o = i * SceneModel.CORNER;
                double x = mesh.data().getFloat(o), y = mesh.data().getFloat(o + 4), z = mesh.data().getFloat(o + 8);
                double[] p = {m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]};
                if (pass == 0) {
                    for (int k = 0; k < 3; k++) {
                        middle[k] += p[k] / mesh.corners();
                    }
                } else {
                    double score = Math.hypot(p[0] - middle[0], p[2] - middle[2]) - 0.6 * Math.abs(p[1] - middle[1] - 0.1);
                    if (best == null || score > best[3]) {
                        best = new double[] {p[0], p[1], p[2], score};
                    }
                }
            }
        }
        return best;
    }

    /** What the water in a body does to it: how full it is, how much it can hold (in cubic blocks), and where its water is. Or null. */
    static double[] load(String scene, String object) {
        Hold hold = holds.get(scene + "|" + object);
        return hold == null ? null : hold.load;
    }

    /** From 0 to 1: for the tests. */
    public static double fill(String scene, String object) {
        Hold hold = holds.get(scene + "|" + object);
        return hold == null ? Double.NaN : hold.fill;
    }

    // ---------------------------------------------------------------- what is kept

    static void start(Path folder) {
        file = folder.resolve("tanks.json");
        basins.clear();
        holds.clear();
        saved = new JsonObject();
        try {
            if (Files.exists(file)) {
                saved = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The water in the objects of Blender is forgotten", e);
        }
    }

    static void store() {
        if (file == null || !unwritten) {
            return;
        }
        unwritten = false;
        holds.forEach((id, hold) -> saved.addProperty(id, hold.fill));
        basins.forEach((id, basin) -> {
            if (!Double.isNaN(basin.height)) {
                saved.addProperty(id, basin.height);
            }
        });
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, saved.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("The water in the objects of Blender is not on the disk", e);
        }
    }

    static void clear() {
        basins.clear();
        holds.clear();
        walls = Map.of();
        asked.clear();
        file = null;
    }

    /** A scene is as it was at the start. */
    static void reset(String scene) {
        saved.keySet().stream().filter(id -> id.startsWith(scene + "|")).toList().forEach(saved::remove);
        basins.keySet().removeIf(id -> id.startsWith(scene + "|"));
        holds.keySet().removeIf(id -> id.startsWith(scene + "|"));
        unwritten = true;
    }
}
