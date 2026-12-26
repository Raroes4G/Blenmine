package blendermine.client.render;

import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.water.Ground;
import blendermine.core.water.WaterState;
import blendermine.water.Kinds;
import blendermine.water.Waters;
import blendermine.water.Wrecks;
import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.block.model.BlockDisplayContext;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Quaternionf;

/**
 * What is left of the trees and the houses that a wave has broken: boards, logs, leaves, that float with it, then lie where it leaves
 * them. Only seen, by each player alone. Where a piece is depends on the time alone, as everything that a flood does: to go back in the
 * timeline takes it back to its house.
 */
public final class Debris {
    public static final Debris INSTANCE = new Debris();
    private static final int MOST = 260;
    /** To know what they cost: for the tests. */
    public static boolean hidden;
    private static final double NEAR = 72, STEP = 0.75;
    /** Places of its way, at most. */
    private static final int WAY = 60;

    /**
     * @param when  it broke, in seconds of the story of the water
     * @param x     its way over the land: x, z and the ground under it, one after the other
     * @param speed in blocks per second
     * @param lasts how long the wave takes it along, in seconds
     * @param start how high it was
     */
    private record Piece(BlockState state, float when, double[] x, double[] z, double[] floor, double speed, double lasts, int seed, boolean wood, double start) {}

    private final Map<Deluge.Result, Long2ObjectOpenHashMap<Piece>> pieces = new HashMap<>();
    private final Map<BlockState, BlockModelRenderState> models = new HashMap<>();
    private BlockModelResolver resolver;
    private ClientLevel level;
    /** Seen in the last frame, and the farthest one went from its place: for the tests. */
    public int drawn;
    public double farthest, floating;

    private Debris() {}

    public void clear() {
        pieces.clear();
        models.clear();
        level = null;
    }

    /** With what the game lists for a frame. */
    public void submit(CameraRenderState camera, SubmitNodeCollector collector) {
        drawn = 0;
        farthest = floating = 0;
        Minecraft mc = Minecraft.getInstance();
        List<WaterState> states = mc.level == null || Views.around() ? List.of() : WaterRenderer.INSTANCE.moment();
        if (level != mc.level) {
            clear();
            level = mc.level;
        }
        if (states.stream().noneMatch(state -> state.story != null)) {
            pieces.clear();
            return;
        }
        Long2ObjectMap<BlockState> originals = null;
        List<double[]> places = new ArrayList<>();
        List<Piece> found = new ArrayList<>();
        Map<Deluge.Result, Boolean> seen = new HashMap<>();
        double ex = camera.pos.x, ez = camera.pos.z;
        for (int rx = (int) Math.floor((ex - NEAR) / Ground.CORE); rx <= (ex + NEAR) / Ground.CORE; rx++) {
            for (int rz = (int) Math.floor((ez - NEAR) / Ground.CORE); rz <= (ez + NEAR) / Ground.CORE; rz++) {
                Deluge.Result result = Waters.deluge(level, rx * Ground.CORE, rz * Ground.CORE);
                WaterState state = Waters.over(states, rx, rz);
                if (result == null || state == null || result.when.length == 0) {
                    continue;
                }
                seen.put(result, true);
                Long2ObjectOpenHashMap<Piece> known = pieces.computeIfAbsent(result, r -> new Long2ObjectOpenHashMap<>());
                int count = result.broken(state.clock);
                for (int i = 0; i < count; i++) {
                    int bx = result.broken[i * 3], by = result.broken[i * 3 + 1], bz = result.broken[i * 3 + 2], seed = (bx * 73428767 ^ by * 912931 ^ bz * 42317861) * 0x9E3779B1;
                    if ((seed >>> 28) > 6 || Math.abs(bx - ex) > NEAR || Math.abs(bz - ez) > NEAR) {
                        continue;
                    }
                    long key = BlockPos.asLong(bx, by, bz);
                    Piece piece = known.get(key);
                    if (piece == null) {
                        originals = originals == null ? Wrecks.originals(level) : originals;
                        BlockState was = originals.get(key);
                        int tough = was == null ? 0 : Ground.tough(Kinds.of(was));
                        if (tough < 2) {
                            continue; // glass and flowers leave nothing, or it is not known yet
                        }
                        piece = make(was, tough == 3, result.when[i], state, bx, by, bz, seed);
                        known.put(key, piece);
                    }
                    double[] at = where(piece, states, state.clock);
                    if (at != null) {
                        places.add(at);
                        found.add(piece);
                    }
                }
            }
        }
        pieces.keySet().removeIf(result -> !seen.containsKey(result));
        Integer[] order = new Integer[found.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        if (order.length > MOST) {
            java.util.Arrays.sort(order, Comparator.comparingDouble(i -> camera.pos.distanceToSqr(places.get(i)[0], places.get(i)[1], places.get(i)[2])));
        }
        Frustum frustum = camera.cullFrustum;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        PoseStack pose = new PoseStack();
        for (int n = 0; n < (hidden ? 0 : Math.min(MOST, order.length)); n++) {
            Piece piece = found.get(order[n]);
            double[] at = places.get(order[n]);
            farthest = Math.max(farthest, Math.hypot(at[0] - piece.x[0], at[2] - piece.z[0]));
            floating += at[3];
            if (!frustum.isVisible(new AABB(at[0] - 0.8, at[1] - 0.8, at[2] - 0.8, at[0] + 0.8, at[1] + 0.8, at[2] + 0.8))) {
                continue;
            }
            drawn++;
            float a = (piece.seed & 255) / 255F, b = (piece.seed >>> 8 & 255) / 255F, c = (piece.seed >>> 16 & 255) / 255F;
            double age = at[4], sway = at[3] > 0 ? 1 : 0;
            pose.pushPose();
            pose.translate(at[0] - camera.pos.x, at[1] - camera.pos.y, at[2] - camera.pos.z);
            pose.rotate(new Quaternionf().rotateY((float) (a * 6.2832 + (b - 0.5) * 1.6 * (1 - Math.exp(-age * 0.4)) * 4))
                    .rotateX((float) (0.12 * sway * Math.sin(age * 1.7 + a * 6))).rotateZ((float) (0.12 * sway * Math.sin(age * 1.3 + c * 6) + (sway == 0 ? (b - 0.5) * 0.2 : 0))));
            if (piece.wood) {
                pose.scale(0.7F + 0.5F * a, 0.12F + 0.1F * b, 0.2F + 0.15F * c);
            } else {
                pose.scale(0.35F + 0.25F * a, 0.3F + 0.2F * b, 0.35F + 0.25F * c);
            }
            pose.translate(-0.5, -0.5, -0.5);
            model(mc, piece.state).submit(pose, collector, LightCoordsUtil.getLightCoords(level, pos.set(at[0], at[1] + 0.5, at[2])), OverlayTexture.NO_OVERLAY, 0);
            pose.popPose();
        }
    }

    private BlockModelRenderState model(Minecraft mc, BlockState state) {
        return models.computeIfAbsent(state, key -> {
            resolver = resolver == null ? new BlockModelResolver(mc.getModelManager()) : resolver;
            BlockModelRenderState made = new BlockModelRenderState();
            resolver.update(made, key, BlockDisplayContext.create());
            return made;
        });
    }

    // ---------------------------------------------------------------- where it goes

    /** x, y, z, whether it floats, and how long ago it broke; or null. */
    private double[] where(Piece piece, List<WaterState> states, double clock) {
        double age = clock - piece.when, gone = piece.speed * piece.lasts * (1 - Math.exp(-age / piece.lasts)) / STEP;
        int last = piece.x.length - 1, i = Math.min((int) gone, last), j = Math.min(i + 1, last);
        double t = Math.min(1, gone - i), x = piece.x[i] + (piece.x[j] - piece.x[i]) * t, z = piece.z[i] + (piece.z[j] - piece.z[i]) * t;
        double ground = Math.max(piece.floor[i], piece.floor[j]);
        double y = ground + 0.08;
        Waters.Surface surface = Waters.surface(level, states, x, ground + 0.4, z);
        boolean floats = surface != null && surface.y() - 0.05 > y;
        if (floats) {
            y = surface.y() - 0.05;
        }
        double falls = piece.start - 7 * age * age;
        if (falls > y) {
            return new double[] {piece.x[0], falls, piece.z[0], 0, age};
        }
        return new double[] {x, y, z, floats ? 1 : 0, age};
    }

    private Piece make(BlockState state, boolean wood, float when, WaterState water, int bx, int by, int bz, int seed) {
        double length = Math.hypot(water.kx[0], water.kz[0]), dx = length < 1e-9 ? 1 : water.kx[0] / length, dz = length < 1e-9 ? 0 : water.kz[0] / length;
        double turn = ((seed >>> 12 & 255) / 255.0 - 0.5) * 0.9, c = Math.cos(turn), s = Math.sin(turn);
        double wx = dx * c - dz * s, wz = dx * s + dz * c;
        List<double[]> way = new ArrayList<>();
        double x = bx + 0.5, z = bz + 0.5, floor = floor(x, by + 0.6, z);
        floor = Double.isNaN(floor) ? by : floor;
        way.add(new double[] {x, z, floor});
        for (int i = 0; i < WAY; i++) {
            boolean moved = false;
            for (double side : new double[] {0, 0.7, -0.7, 1.4, -1.4}) { // around what is in its way
                double cs = Math.cos(side), ss = Math.sin(side), nx = x + (wx * cs - wz * ss) * STEP, nz = z + (wx * ss + wz * cs) * STEP, next = floor(nx, floor + 0.6, nz);
                if (!Double.isNaN(next)) {
                    x = nx;
                    z = nz;
                    floor = next;
                    way.add(new double[] {x, z, floor});
                    moved = true;
                    break;
                }
            }
            if (!moved) {
                break;
            }
        }
        double[] xs = new double[way.size()], zs = new double[way.size()], floors = new double[way.size()];
        for (int i = 0; i < xs.length; i++) {
            xs[i] = way.get(i)[0];
            zs[i] = way.get(i)[1];
            floors[i] = way.get(i)[2];
        }
        double high = water.get(blendermine.core.water.Water.Key.WAVE_HEIGHT), wave = 2 * Math.PI / Math.max(1e-3, blendermine.core.water.Water.phaseRate(
                water.get(blendermine.core.water.Water.Key.WAVE_LENGTH), water.get(blendermine.core.water.Water.Key.WAVE_SPEED)));
        Piece piece = new Piece(state, when, xs, zs, floors, Math.clamp(0.35 * high, 0.8, 4) * (0.7 + 0.6 * (seed >>> 20 & 255) / 255.0), Math.clamp(wave * 0.45, 2, 14), seed, wood, by + 0.5);
        return piece;
    }

    /** The ground that a piece may float over there: not much higher than where it was; NaN for a wall, or where nothing is known. */
    private double floor(double x, double y, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        Deluge.Result result = Waters.deluge(level, bx, bz);
        int column = result == null ? -1 : result.column(bx, bz);
        if (column < 0) {
            return Double.NaN;
        }
        if (result.sea[column]) {
            Flood.Tile tile = Waters.shores(level).at(level, bx, bz);
            int sea = tile == null ? Flood.NONE : tile.sea(Math.floorMod(bx, Flood.TILE), Math.floorMod(bz, Flood.TILE));
            return sea == Flood.NONE ? Double.NaN : sea + 0.5;
        }
        double best = Double.NaN;
        for (int i = result.first[column]; i < result.first[column + 1]; i++) {
            if (!result.rest[i] && result.floor[i] < y + 1.6 && result.ceiling[i] > result.floor[i] + 0.9 && result.ceiling[i] > y - 6 && (Double.isNaN(best) || result.floor[i] > best)) {
                best = result.floor[i];
            }
        }
        return best;
    }
}
