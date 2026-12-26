package blendermine.client.render;

import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.water.Hulls;
import blendermine.core.water.WaterState;
import blendermine.water.Waters;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * What is closed among the objects of the scenes ({@link Hulls}), for the shaders of the water: an image of its cubes, where
 * no water is drawn; and, for eyes that are inside, the side of the water all around it, seen through its windows.
 */
public final class HullView {
    /** Of {@code water.glsl}. */
    private static final int MOST = 8, SIZE = 16 * (1 + MOST * 5), HIGHEST = 16384;
    /** Of the image, in cubes. */
    public static final int WIDTH = 1024;

    /** One for each hull that is drawn. */
    private final List<Hulls.Hull> hulls = new ArrayList<>();
    private final List<Hulls.Grid> shown = new ArrayList<>();
    private final int[] rows = new int[MOST];
    private ImageTexture image;
    private GpuBuffer uniform;
    /** The eyes are in it, and what they see from there. */
    private Hulls.Hull around;
    private WaterState water;
    private Hulls.Grid sides;
    private GpuBuffer buffer;
    private int quads;

    void clear() {
        hulls.clear();
        shown.clear();
        around = null;
        forget();
        if (image != null) {
            image.close();
            image = null;
        }
    }

    private void forget() {
        sides = null;
        if (buffer != null) {
            buffer.close();
            buffer = null;
        }
    }

    /** Outside of any pass. */
    void prepare(ClientLevel level, List<WaterState> states, Vec3 eyes, float partial) {
        hulls.clear();
        around = null;
        for (WaterState state : states) {
            if (state == null) {
                continue;
            }
            for (Hulls.Hull hull : Waters.hulls(level, state, partial)) {
                if (Waters.at(states.stream().filter(java.util.Objects::nonNull).toList(), hull.toWorld()[3], hull.toWorld()[11]) == state) {
                    hulls.add(hull);
                    if (hull.dry(eyes.x, eyes.y, eyes.z)) {
                        around = hull;
                        water = state;
                    }
                }
            }
        }
        hulls.sort(Comparator.comparingDouble(hull -> away(hull, eyes)));
        while (hulls.size() > MOST) {
            hulls.removeLast();
        }
        pack();
        uniform(eyes);
        if (around == null) {
            forget();
        } else if (sides != around.grid()) {
            sides(level, eyes);
        }
    }

    public static double away(Hulls.Hull hull, Vec3 eyes) {
        double sum = 0;
        double[] at = {eyes.x, eyes.y, eyes.z};
        for (int k = 0; k < 3; k++) {
            double d = Math.max(0, Math.max(hull.box()[k] - at[k], at[k] - hull.box()[k + 3]));
            sum += d * d;
        }
        return sum;
    }

    public static int layers(Hulls.Grid grid) {
        return Math.max(1, WIDTH / grid.nx);
    }

    /** The cubes, layer by layer. */
    private void pack() {
        List<Hulls.Grid> now = new ArrayList<>();
        int height = 0;
        for (int i = 0; i < hulls.size(); i++) {
            Hulls.Grid grid = hulls.get(i).grid();
            int more = grid.ny * ((grid.nz + layers(grid) - 1) / layers(grid));
            if (height + more > HIGHEST) {
                hulls.subList(i, hulls.size()).clear();
                break;
            }
            rows[i] = height;
            height += more;
            now.add(grid);
        }
        boolean same = image != null && now.size() == shown.size();
        for (int i = 0; same && i < now.size(); i++) {
            same = now.get(i) == shown.get(i);
        }
        if (same) {
            return;
        }
        shown.clear();
        shown.addAll(now);
        height = Math.max(64, Integer.highestOneBit(Math.max(1, height - 1)) * 2); // not another one for each door that moves
        ByteBuffer pixels = ByteBuffer.allocate(WIDTH * height * 4);
        for (int i = 0; i < now.size(); i++) {
            Hulls.Grid grid = now.get(i);
            int across = layers(grid);
            for (int z = 0, c = 0; z < grid.nz; z++) {
                for (int y = 0; y < grid.ny; y++) {
                    int at = ((rows[i] + z / across * grid.ny + y) * WIDTH + z % across * grid.nx) * 4;
                    for (int x = 0; x < grid.nx; x++, c++, at += 4) {
                        byte cube = grid.cubes[c];
                        pixels.put(at, cube == Hulls.Grid.IN ? (byte) 255 : cube == Hulls.Grid.WALL ? (byte) 127 : 0);
                    }
                }
            }
        }
        if (image == null) {
            image = new ImageTexture();
        }
        image.update(WIDTH, height, pixels);
    }

    private void uniform(Vec3 eyes) {
        if (uniform == null) {
            uniform = RenderSystem.getDevice().createBuffer(() -> "Blender hulls", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, SIZE);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Std140Builder out = Std140Builder.onStack(stack, SIZE);
            out.putVec4(hulls.size(), 0, 0, 0);
            for (int i = 0; i < MOST; i++) {
                for (int row = 0; row < 3; row++) {
                    if (i >= hulls.size()) {
                        out.putVec4(0, 0, 0, -1);
                        continue;
                    }
                    double[] m = hulls.get(i).toLocal();
                    Hulls.Grid grid = hulls.get(i).grid();
                    double side = grid.side[row], at = m[row * 4] * eyes.x + m[row * 4 + 1] * eyes.y + m[row * 4 + 2] * eyes.z + m[row * 4 + 3] - grid.from[row];
                    out.putVec4((float) (m[row * 4] / side), (float) (m[row * 4 + 1] / side), (float) (m[row * 4 + 2] / side), (float) (at / side));
                }
            }
            for (int i = 0; i < MOST; i++) {
                Hulls.Hull hull = i < hulls.size() ? hulls.get(i) : null;
                out.putVec4(hull == null ? 0 : hull.grid().nx, hull == null ? 0 : hull.grid().ny, hull == null ? 0 : hull.grid().nz,
                        hull == null ? 1e6F : (float) Math.max(-1e6, hull.water() - eyes.y));
            }
            for (int i = 0; i < MOST; i++) {
                out.putVec4(0, i < hulls.size() ? rows[i] : 0, i < hulls.size() ? layers(hulls.get(i).grid()) : 1, 0);
            }
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(uniform.slice(), out.get());
        }
    }

    GpuBuffer uniform() {
        return uniform;
    }

    GpuTextureView image() {
        return image.view();
    }

    // ---------------------------------------------------------------- from inside

    /** The faces of the cubes between its walls and what is around it, in the axes of the object: just behind its windows. */
    private void sides(ClientLevel level, Vec3 eyes) {
        forget();
        Hulls.Grid grid = sides = around.grid();
        int argb = BiomeColors.getAverageWaterColor(level, BlockPos.containing(eyes));
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        ByteBuffer corner = ByteBuffer.allocate(WaterMesh.CORNER).order(ByteOrder.nativeOrder());
        quads = 0;
        for (int axis = 0; axis < 3; axis++) {
            int u = axis == 0 ? 1 : 0, v = axis == 2 ? 1 : 2; // pieces are long along u
            int[] n = {grid.nx, grid.ny, grid.nz}, at = new int[3];
            for (int way = -1; way <= 1; way += 2) {
                for (int a = 0; a < n[axis]; a++) {
                    for (int b = 0; b < n[v]; b++) {
                        int begin = -1;
                        for (int c = 0; c <= n[u]; c++) {
                            at[axis] = a;
                            at[v] = b;
                            at[u] = c;
                            boolean here = c < n[u] && grid.at(at[0], at[1], at[2]) != Hulls.Grid.OUT;
                            at[axis] = a + way;
                            boolean side = here && grid.at(at[0], at[1], at[2]) == Hulls.Grid.OUT;
                            if (side && begin < 0) {
                                begin = c;
                            } else if (!side && begin >= 0) {
                                for (int k = 0; k < 4; k++) {
                                    double[] p = new double[3];
                                    p[axis] = a + (way > 0 ? 1 : 0);
                                    p[u] = k < 2 ? begin : c;
                                    p[v] = b + (k == 1 || k == 2 ? 1 : 0);
                                    corner.clear();
                                    for (int i = 0; i < 3; i++) {
                                        corner.putFloat((float) (grid.from[i] + p[i] * grid.side[i]));
                                    }
                                    corner.putFloat(0).putFloat(0);
                                    corner.put((byte) (argb >> 16)).put((byte) (argb >> 8)).put((byte) argb).put((byte) 0);
                                    for (int i = 0; i < 3; i++) { // towards the inside
                                        corner.put((byte) (i == axis ? -way * 127 : 0));
                                    }
                                    corner.put((byte) 127);
                                    corner.put((byte) 0).put((byte) 240).put((byte) WaterMesh.HULL).put((byte) 0);
                                    corner.putFloat(0).putFloat(0).putFloat(0).putFloat(0).putFloat(0).putFloat(0);
                                    all.write(corner.array(), 0, WaterMesh.CORNER);
                                }
                                quads++;
                                begin = -1;
                            }
                        }
                    }
                }
            }
        }
        if (quads == 0) {
            return;
        }
        byte[] bytes = all.toByteArray();
        ByteBuffer direct = MemoryUtil.memAlloc(bytes.length);
        try {
            direct.put(bytes).flip();
            buffer = RenderSystem.getDevice().createBuffer(() -> "Blender hull", GpuBuffer.USAGE_VERTEX, direct);
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    /** @param place    from the axes of the object to a place around the eyes
     *  @param water    how far the sea is there (of 127.5 blocks), its still surface and the one that stays, from the eyes */
    record Inside(GpuBuffer buffer, int quads, WaterState state, Matrix4f place, Vector4f water) {}

    /** What is drawn for eyes inside of something closed, or null. */
    Inside inside(ClientLevel level, Vec3 eyes) {
        if (around == null || buffer == null) {
            return null;
        }
        double[] m = around.toWorld();
        Matrix4f place = new Matrix4f((float) m[0], (float) m[4], (float) m[8], 0, (float) m[1], (float) m[5], (float) m[9], 0, (float) m[2], (float) m[6], (float) m[10], 0,
                (float) (m[3] - eyes.x), (float) (m[7] - eyes.y), (float) (m[11] - eyes.z), 1);
        return new Inside(buffer, quads, water, place, outside(level, water, around, eyes.y));
    }

    /**
     * The water around something closed: how far the sea is (of 127.5 blocks), its still surface and the one that stays, counted
     * from a height; far below for none.
     */
    public static Vector4f outside(ClientLevel level, WaterState water, Hulls.Hull hull, double from0) {
        double[] box = hull.box();
        double x = (box[0] + box[3]) / 2, z = (box[2] + box[5]) / 2;
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z), tx = Math.floorMod(bx, Flood.TILE), tz = Math.floorMod(bz, Flood.TILE);
        Flood.Tile tile = Waters.shores(level).known(bx, bz);
        float far = 1, still = WaterMesh.NOWHERE, stays = WaterMesh.NOWHERE;
        if (tile != null && tile.sea(tx, tz) != Flood.NONE && tile.distance(tx + 0.5, tz + 0.5) >= 0) {
            far = (float) (tile.distance(tx + 0.5, tz + 0.5) / 127.5);
            still = (float) (tile.sea(tx, tz) + Waters.STILL - from0);
        }
        Deluge.Result deluge = Waters.deluge(level, bx, bz);
        int here = deluge == null ? -1 : deluge.at(bx, (box[1] + box[4]) / 2, bz);
        if (here >= 0) {
            stays = deluge.hold[here * 20] == Deluge.NONE ? WaterMesh.NOWHERE : (float) (deluge.hold[here * 20] - from0);
            float from = deluge.hold[here * 20 + 1] + deluge.hold[here * 20 + 3] * (float) (water.clock - deluge.hold[here * 20 + 2]);
            if (from < deluge.floor[here]) {
                still = stays = WaterMesh.NOWHERE; // not yet
            }
        } else if (deluge != null && !deluge.sea[deluge.column(bx, bz)]) {
            still = WaterMesh.NOWHERE;
        }
        if (still == WaterMesh.NOWHERE && stays == WaterMesh.NOWHERE) { // the water of the world
            Waters.Surface surface = Waters.surface(level, List.of(water), x, box[1] + 0.05, z);
            still = surface == null ? still : (float) (surface.y() - from0);
            far = 1;
        }
        return new Vector4f(far, still, stays, 0);
    }
}
