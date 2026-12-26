package blendermine.client.render;

import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.water.Ground;
import blendermine.core.water.Shore;
import blendermine.core.water.WaterState;
import blendermine.water.Waters;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * The water of one section: the very faces Minecraft makes, with what they need to move. Built by a thread for which the
 * water is not hidden (see {@link Raw}).
 */
public final class WaterMesh {
    /**
     * Position 3f, texture 2f, then 4 bytes each: tint and how open the water is, normal and how much it moves, light, kind and
     * how far the sea is; then 4f: what a flood does there (see {@link Deluge.Result#hold}), and 2f: between which heights it is seen.
     */
    static final int CORNER = 56;
    /** Kinds: water of the world that stands still, the same but not the sea whose waves go over it, a place that only a flood reaches, what one sees it through, water that flows. */
    static final int STILL = 0, POND = 16, HULL = 32, WALL = 64, LAND = 128, FLOWS = 255;
    /** A height that nothing has, for what is not there. */
    static final float NOWHERE = -1e5F;

    /** @param low the lowest and the highest a flood may be in it */
    public record Faces(byte[] data, float low, float high) {}

    /** A thread that gets the water as Minecraft draws it, even where a scene replaces it. */
    public static final class Raw extends Thread {
        public Raw(Runnable task, String name) {
            super(task, name);
            setDaemon(true);
            setPriority(MIN_PRIORITY);
        }
    }

    /** Where a scene changes the water: around {@code x, z}, within {@code radius}, or everywhere if that is 0. */
    public record Zone(String id, double x, double z, double radius) {
        boolean covers(double px, double pz) {
            return radius <= 0 || (px - x) * (px - x) + (pz - z) * (pz - z) < radius * radius;
        }

        /** Its waves end where it does. */
        double edge(double px, double pz) {
            return WaterState.edge(radius, Math.hypot(px - x, pz - z));
        }
    }

    /** The nearest zone that covers a place, or -1. */
    public static int whose(List<Zone> zones, double x, double z) {
        int best = -1;
        double near = Double.MAX_VALUE;
        for (int i = 0; i < zones.size(); i++) {
            Zone zone = zones.get(i);
            double distance = (x - zone.x) * (x - zone.x) + (z - zone.z) * (z - zone.z);
            if (distance < near && zone.covers(x, z)) {
                near = distance;
                best = i;
            }
        }
        return best;
    }

    /** Gathers the corners of a face, then hands it over. */
    private static final class Corners implements VertexConsumer {
        final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
        final int[] color = new int[4], light = new int[4];
        private final float[] before = new float[9];
        private int count;
        Runnable face;

        @Override
        public void addVertex(float px, float py, float pz, int argb, float pu, float pv, int overlay, int coords, float nx, float ny, float nz) {
            x[count] = px;
            y[count] = py;
            z[count] = pz;
            u[count] = pu;
            v[count] = pv;
            color[count] = argb;
            light[count] = coords;
            if (++count < 4) {
                return;
            }
            count = 0;
            // Minecraft draws the other side with a second face, in reverse: here one has both
            if (!Arrays.equals(before, new float[] {x[0], y[0], z[0], x[3], y[3], z[3], x[1], y[1], z[1]})) {
                face.run();
            }
            before[0] = x[0];
            before[1] = y[0];
            before[2] = z[0];
            before[3] = x[1];
            before[4] = y[1];
            before[5] = z[1];
            before[6] = x[3];
            before[7] = y[3];
            before[8] = z[3];
        }

        // Minecraft gives everything at once, above

        @Override
        public VertexConsumer addVertex(float px, float py, float pz) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int argb) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float pu, float pv) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int a, int b) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int a, int b) {
            return this;
        }

        @Override
        public VertexConsumer setUv3(float a, float b) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float a, float b, float c) {
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }
    }

    /** For {@code edges}: too far to know what the waves do. The sea has them all the same. */
    static final int BEYOND = 1 << 8;

    private final FluidRenderer renderer;
    private boolean beyond;
    private final Corners faces = new Corners();
    /** Of the block being drawn. */
    private BlockPos pos;
    private boolean top, flowing;
    private Zone zone;
    private ByteArrayOutputStream out;
    private final ByteBuffer corner = ByteBuffer.allocate(CORNER * 4).order(ByteOrder.nativeOrder());
    private final float[] open = new float[17 * 17], fall = new float[17 * 17];
    private int openHeight;
    private Shore.Blocks blocks;
    private Flood.Tile tile;
    private Deluge.Result deluge;

    public WaterMesh(FluidStateModelSet models) {
        renderer = new FluidRenderer(models);
        faces.face = this::face;
    }

    /**
     * The corners of the faces in each zone; null where there are none.
     *
     * @param tile   how far the sea is, or null where its waves stay
     * @param deluge what they do there, or null
     * @param edges  see {@link #flood}
     */
    public Faces[] build(BlockAndTintGetter region, long section, List<Zone> zones, Flood.Tile tile, Deluge.Result deluge, int edges) {
        this.tile = tile;
        this.deluge = deluge;
        beyond = (edges & BEYOND) != 0;
        ByteArrayOutputStream[] outs = new ByteArrayOutputStream[zones.size()];
        BlockPos from = SectionPos.of(section).origin();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(), above = new BlockPos.MutableBlockPos();
        openHeight = Integer.MIN_VALUE;
        for (int i = 0; i < 4096; i++) {
            BlockState state = region.getBlockState(at.set(from.getX() + (i & 15), from.getY() + (i >> 8), from.getZ() + (i >> 4 & 15)));
            FluidState fluid = state.getFluidState();
            int which = fluid.is(FluidTags.WATER) ? whose(zones, at.getX() + 0.5, at.getZ() + 0.5) : -1;
            if (which < 0) {
                continue;
            }
            pos = at;
            zone = zones.get(which);
            top = !region.getFluidState(above.setWithOffset(at, 0, 1, 0)).is(FluidTags.WATER);
            flowing = !fluid.isSource();
            if (outs[which] == null) {
                outs[which] = new ByteArrayOutputStream();
            }
            out = outs[which];
            if (top && openHeight != at.getY()) {
                openHeight = at.getY();
                Arrays.fill(open, -1);
                Arrays.fill(fall, -1);
                blocks = Waters.blocks(region, openHeight);
            }
            renderer.tesselate(region, at, layer -> faces, state, fluid);
        }
        float[] low = new float[zones.size()], high = new float[zones.size()];
        Arrays.fill(low, Float.MAX_VALUE);
        Arrays.fill(high, -Float.MAX_VALUE);
        flood(region, from, zones, tile, deluge, edges, quad -> {
            if (outs[quad.zone] == null) {
                outs[quad.zone] = new ByteArrayOutputStream();
            }
            Zone own = zones.get(quad.zone);
            int argb = BiomeColors.getAverageWaterColor(region, at.set(from.getX() + (int) quad.x[0], from.getY(), from.getZ() + (int) quad.z[0]));
            corner.clear();
            for (int i = 0; i < 4; i++) {
                corner.putFloat(quad.x[i]).putFloat(quad.wall ? quad.y[i] : quad.sea).putFloat(quad.z[i]).putFloat(0).putFloat(0);
                corner.put((byte) (argb >> 16)).put((byte) (argb >> 8)).put((byte) argb).put((byte) 0);
                corner.put((byte) (quad.nx * 127)).put((byte) (quad.ny * 127)).put((byte) (quad.nz * 127))
                        .put((byte) Math.round(own.edge(from.getX() + quad.x[i], from.getZ() + quad.z[i]) * 127));
                corner.put((byte) quad.lamps).put((byte) quad.sky).put((byte) (quad.wall ? WALL : LAND)).put((byte) quad.far[i]);
                for (int k = 0; k < 4; k++) {
                    corner.putFloat(quad.hold[i * 4 + k]);
                }
                corner.putFloat(quad.wall ? quad.sea : quad.floor).putFloat(quad.wall ? 0 : quad.ceiling);
            }
            low[quad.zone] = Math.min(low[quad.zone], from.getY() + quad.floor);
            high[quad.zone] = Math.max(high[quad.zone], from.getY() + Math.max(quad.floor, quad.hold[0]));
            outs[quad.zone].write(corner.array(), 0, CORNER * 4);
        });
        Faces[] found = new Faces[outs.length];
        for (int i = 0; i < outs.length; i++) {
            found[i] = outs[i] == null || outs[i].size() == 0 ? null : new Faces(outs[i].toByteArray(), low[i], high[i]);
        }
        return found;
    }

    /** A piece of the surface of a flood, or of a wall through which it is seen; counted from the section. */
    public static final class Quad {
        public int zone;
        public boolean wall;
        public final float[] x = new float[4], y = new float[4], z = new float[4];
        /** How far the sea is at each corner, in half blocks. */
        public final int[] far = new int[4];
        /** See {@link Deluge.Result#hold}, at each corner. */
        public final float[] hold = new float[16];
        public float floor, ceiling, nx, ny, nz;
        /** The still surface of the sea, or {@link #NOWHERE}. */
        public float sea;
        /** Light, from 0 to 240. */
        public int lamps, sky;
    }

    public interface Found {
        void quad(Quad quad);
    }

    /** The highest a wave may be over the sea, in blocks, for the sides of the water. */
    private static final int HIGHEST = 80;

    /**
     * What a flood may bring in a section: where it comes, the water follows the waves, or stays.
     *
     * @param edges ways, as bits ({@link Deluge#EAST}...), to a square where what the waves do is not known yet: the water ends
     *              there, and one sees its side
     */
    public static void flood(BlockAndTintGetter region, BlockPos from, List<Zone> zones, Flood.Tile tile, Deluge.Result deluge, int edges, Found found) {
        if (deluge == null || deluge.empty() || tile == null) {
            return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Quad quad = new Quad();
        int ox = Math.floorMod(from.getX(), Flood.TILE), oz = Math.floorMod(from.getZ(), Flood.TILE);
        for (int i = 0; i < 256; i++) {
            int x = i & 15, z = i >> 4, column = deluge.column(from.getX() + x, from.getZ() + z), sea = tile.sea(ox + x, oz + z);
            int ends = edges == 0 ? 0 : edges & ((x == 15 ? 1 << Deluge.EAST : 0) | (x == 0 ? 1 << Deluge.WEST : 0) | (z == 15 ? 1 << Deluge.SOUTH : 0) | (z == 0 ? 1 << Deluge.NORTH : 0));
            if (ends != 0 && deluge.sea[column] && sea >> 4 == from.getY() >> 4) {
                quad.zone = whose(zones, from.getX() + x + 0.5, from.getZ() + z + 0.5);
                quad.sea = sea - from.getY() + (float) Waters.STILL;
                quad.floor = quad.sea - 0.1F;
                light(region, pos.set(from.getX() + x, sea + 1, from.getZ() + z), quad);
                for (int way = 0; way < 4 && quad.zone >= 0; way++) {
                    if ((ends >> way & 1) != 0) {
                        side(quad, deluge, -1, tile, ox, oz, x, z, way, quad.floor, quad.sea + HIGHEST, from.getY());
                        found.quad(quad);
                    }
                }
            }
            for (int place = deluge.first[column]; place < deluge.first[column + 1]; place++) {
                float stays = deluge.hold[place * 20];
                float anchor = stays != Deluge.NONE ? stays : sea;
                if (anchor == Flood.NONE || (int) Math.floor(anchor) >> 4 != from.getY() >> 4) {
                    continue;
                }
                quad.zone = whose(zones, from.getX() + x + 0.5, from.getZ() + z + 0.5);
                if (quad.zone < 0) {
                    continue;
                }
                quad.wall = false;
                quad.nx = quad.nz = 0;
                quad.ny = 1;
                quad.sea = sea == Flood.NONE ? NOWHERE : sea - from.getY() + (float) Waters.STILL;
                quad.ceiling = deluge.ceiling[place] - from.getY();
                light(region, pos.set(from.getX() + x, (int) Math.floor(Math.max(deluge.floor[place], Math.min(anchor, deluge.ceiling[place] - 1)) + 0.2), from.getZ() + z), quad);
                long part = deluge.part[place];
                for (int way = 0; way < 4 && ends != 0; way++) {
                    if ((ends >> way & 1) != 0) {
                        quad.floor = deluge.floor[place] - from.getY();
                        side(quad, deluge, place, tile, ox, oz, x, z, way, quad.floor, Math.min(quad.ceiling, Math.max(quad.floor, anchor - from.getY()) + HIGHEST), from.getY());
                        found.quad(quad);
                    }
                }
                quad.wall = false;
                quad.nx = quad.nz = 0;
                quad.ny = 1;
                if (part == 0) {
                    quad.floor = deluge.floor[place] - from.getY();
                    level(quad, deluge, place, tile, ox, oz, x, z, x + 1, z + 1, from.getY(), true);
                    found.quad(quad);
                    continue;
                }
                for (int k = 0; k < 64; k++) {
                    if ((part >> k & 1) == 0) {
                        continue;
                    }
                    int end = k;
                    while (end % 8 < 7 && (part >> end + 1 & 1) != 0 && Math.abs(deluge.under[place][end + 1] - deluge.under[place][k]) < 0.03F) {
                        end++;
                    }
                    quad.floor = deluge.under[place][k] - from.getY();
                    level(quad, deluge, place, tile, ox, oz, x + k % 8 / 8F, z + k / 8 / 8F, x + (end % 8 + 1) / 8F, z + (k / 8 + 1) / 8F, from.getY(), false);
                    found.quad(quad);
                    k = end;
                }
            }
        }
        for (int i : deluge.walls(from.getX() >> 4, from.getY() >> 4, from.getZ() >> 4)) {
            int place = deluge.walls[i], way = deluge.walls[i + 1], y = deluge.walls[i + 2] - from.getY(), column = deluge.columns[place];
            int x = deluge.x0 + column % Ground.CORE - from.getX(), z = deluge.z0 + column / Ground.CORE - from.getZ(), sea = tile.sea(ox + x, oz + z);
            quad.zone = whose(zones, from.getX() + x + 0.5, from.getZ() + z + 0.5);
            if (quad.zone < 0) {
                continue;
            }
            quad.sea = sea == Flood.NONE ? NOWHERE : sea - from.getY() + (float) Waters.STILL;
            quad.floor = deluge.floor[place] - from.getY();
            light(region, pos.set(from.getX() + x, from.getY() + y, from.getZ() + z), quad);
            side(quad, deluge, place, tile, ox, oz, x, z, way, y, y + 1, from.getY());
            found.quad(quad);
        }
    }

    /** A side of a block, a little inside, through which one sees the water; for a place, or for the sea if that is -1. */
    private static void side(Quad quad, Deluge.Result deluge, int place, Flood.Tile tile, int ox, int oz, int x, int z, int way, float y0, float y1, int down) {
        quad.wall = true;
        quad.nx = way == Deluge.EAST ? 1 : way == Deluge.WEST ? -1 : 0;
        quad.ny = way == Deluge.UP ? 1 : way == Deluge.DOWN ? -1 : 0;
        quad.nz = way == Deluge.SOUTH ? 1 : way == Deluge.NORTH ? -1 : 0;
        if (place >= 0) {
            level(quad, deluge, place, tile, ox, oz, x, z, x + 1, z + 1, down, true);
        }
        for (int c = 0; c < 4; c++) {
            int u = c >> 1, v = c == 1 || c == 2 ? 1 : 0, corner;
            if (quad.ny != 0) {
                quad.y[c] = y0 + (quad.ny > 0 ? 0.997F : 0.003F);
                continue;
            }
            quad.x[c] = quad.nx != 0 ? x + (quad.nx > 0 ? 0.997F : 0.003F) : x + u;
            quad.z[c] = quad.nz != 0 ? z + (quad.nz > 0 ? 0.997F : 0.003F) : z + u;
            quad.y[c] = v == 0 ? y0 : y1;
            corner = corner(quad.nx != 0 ? quad.nx > 0 ? 1 : 0 : u, quad.nz != 0 ? quad.nz > 0 ? 1 : 0 : u);
            if (place >= 0) {
                hold(quad, c, deluge, place, corner, down);
            } else {
                quad.hold[c * 4] = NOWHERE; // nothing but the waves
                quad.hold[c * 4 + 1] = -NOWHERE;
                quad.hold[c * 4 + 2] = quad.hold[c * 4 + 3] = 0;
            }
            quad.far[c] = tile.far(ox + x + (corner >> 1), oz + z + (corner == 1 || corner == 2 ? 1 : 0));
        }
    }

    /** The corners of a block, in the order of the faces: -x -z, -x +z, +x +z, +x -z. */
    private static int corner(int dx, int dz) {
        return dx == 0 ? dz : 3 - dz;
    }

    private static void hold(Quad quad, int to, Deluge.Result deluge, int place, int corner, int down) {
        int h = (place * 5 + corner + 1) * 4;
        quad.hold[to * 4] = deluge.hold[h] == Deluge.NONE ? NOWHERE : deluge.hold[h] - down;
        quad.hold[to * 4 + 1] = deluge.hold[h + 1] - down;
        quad.hold[to * 4 + 2] = deluge.hold[h + 2];
        quad.hold[to * 4 + 3] = deluge.hold[h + 3];
    }

    private static void level(Quad quad, Deluge.Result deluge, int place, Flood.Tile tile, int ox, int oz, float x0, float z0, float x1, float z1, int down, boolean whole) {
        for (int c = 0; c < 4; c++) {
            quad.x[c] = c < 2 ? x0 : x1;
            quad.z[c] = c == 1 || c == 2 ? z1 : z0;
            hold(quad, c, deluge, place, whole ? c : -1, down);
            double far = whole ? 0 : tile.distance(ox + quad.x[c], oz + quad.z[c]);
            quad.far[c] = whole ? tile.far(ox + (int) quad.x[c], oz + (int) quad.z[c]) : far < 0 ? Flood.NEVER : (int) Math.round(far * 2);
        }
    }

    private static void light(BlockAndTintGetter region, BlockPos pos, Quad quad) {
        quad.sky = 16 * region.getBrightness(LightLayer.SKY, pos);
        quad.lamps = 16 * region.getBrightness(LightLayer.BLOCK, pos);
    }

    /** How open the water is at a corner of the surface, counted from the section. */
    private float open(int x, int z) {
        int i = z * 17 + x;
        if (open[i] < 0) {
            open[i] = Shore.corner(blocks, (pos.getX() & ~15) + x, (pos.getZ() & ~15) + z);
        }
        return open[i];
    }

    /** How far the surface may go down there. */
    private float fall(int x, int z) {
        int i = z * 17 + x;
        if (fall[i] < 0) {
            fall[i] = Shore.fall(blocks, (pos.getX() & ~15) + x, (pos.getZ() & ~15) + z);
        }
        return fall[i];
    }

    private void face() {
        Corners f = faces;
        float ux = f.x[1] - f.x[0], uy = f.y[1] - f.y[0], uz = f.z[1] - f.z[0], vx = f.x[2] - f.x[0], vy = f.y[2] - f.y[0], vz = f.z[2] - f.z[0];
        float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (length < 1e-9F) {
            return; // a side without height
        }
        float bottom = (pos.getY() & 15) + 0.01F;
        corner.clear();
        for (int i = 0; i < 4; i++) {
            boolean moves = top && f.y[i] > bottom;
            float wide = moves && !flowing ? open(Math.clamp(Math.round(f.x[i]), 0, 16), Math.clamp(Math.round(f.z[i]), 0, 16)) : 0;
            double follow = moves ? zone.edge((pos.getX() & ~15) + f.x[i], (pos.getZ() & ~15) + f.z[i]) : 0;
            int cx = Math.clamp(Math.round(f.x[i]), 0, 16), cz = Math.clamp(Math.round(f.z[i]), 0, 16);
            int tx = Math.floorMod(pos.getX() & ~15, Flood.TILE), tz = Math.floorMod(pos.getZ() & ~15, Flood.TILE);
            // as long as nobody knows what the waves do there, they stay in the water: they would go over it and leave its shores dry
            boolean sea = moves && tile != null && (deluge == null ? beyond : deluge.sea[deluge.column(pos.getX(), pos.getZ())]) && tile.sea(tx + (pos.getX() & 15), tz + (pos.getZ() & 15)) == pos.getY();
            boolean pond = moves && !sea && tile != null && deluge != null && deluge.over(pos.getX(), pos.getY(), pos.getZ());
            int argb = f.color[i], coords = f.light[i];
            corner.putFloat(f.x[i]).putFloat(f.y[i]).putFloat(f.z[i]).putFloat(f.u[i]).putFloat(f.v[i]);
            corner.put((byte) (argb >> 16)).put((byte) (argb >> 8)).put((byte) argb).put((byte) Math.round(wide * 255));
            corner.put((byte) Math.round(nx / length * 127)).put((byte) Math.round(ny / length * 127)).put((byte) Math.round(nz / length * 127))
                    .put((byte) Math.round(follow * 127));
            corner.put((byte) Math.min(255, coords & 0xFFFF)).put((byte) Math.min(255, coords >>> 16)).put((byte) (flowing ? FLOWS : pond ? POND : STILL))
                    .put((byte) (sea || pond ? tile.far(tx + cx, tz + cz) : Flood.NEVER));
            corner.putFloat(0).putFloat(0).putFloat(0).putFloat(0).putFloat(moves ? fall(cx, cz) : 0).putFloat(sea ? 0 : 1);
        }
        out.write(corner.array(), 0, CORNER * 4);
    }
}
