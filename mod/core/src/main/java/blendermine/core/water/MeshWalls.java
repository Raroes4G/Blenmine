package blendermine.core.water;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * The meshes of a scene as walls for the water, from their triangles alone: whether one can walk through them, or see them
 * from this side, does not matter. A closed mesh lets nothing in, because no way between the middles of two blocks crosses
 * it without meeting a triangle; a hole narrower than half a block is taken for closed.
 */
public final class MeshWalls {
    private static final int N = Ground.N;
    /** Beside the line between the middles, four others around it. */
    private static final double ASIDE = 0.25;
    /** Parts of a block for {@link Patch}. */
    static final int FINE = 8;
    private static final double EPS = 1e-7;

    private final double x0, y0, z0;
    private final int height;
    /** For each block, 5 bits for each axis: the lines to the next one that meet a triangle. */
    private final short[] lines;
    /** Where the line to the block over this one meets a mesh. */
    private final Map<Integer, Float> floors = new HashMap<>();
    private double[] triangles = new double[9 * 256];
    private int count;

    public MeshWalls(Ground ground) {
        x0 = ground.x0;
        y0 = ground.y0;
        z0 = ground.z0;
        height = ground.height;
        lines = new short[N * N * height];
    }

    public boolean empty() {
        return count == 0;
    }

    /** A mesh, and 3 rows of 4 that place it in the world. */
    public void add(blendermine.core.scene.SceneModel.Mesh mesh, double[] m) {
        float[] t = Hulls.triangles(mesh, null, -1);
        for (int i = 0; i + 8 < t.length; i += 9) {
            double[] p = new double[9];
            for (int c = 0; c < 9; c += 3) {
                for (int k = 0; k < 3; k++) {
                    p[c + k] = Hulls.row(m, k, t[i + c], t[i + c + 1], t[i + c + 2]);
                }
            }
            add(p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8]);
        }
    }

    /** A triangle of the world. */
    public void add(double ax, double ay, double az, double bx, double by, double bz, double cx, double cy, double cz) {
        double[] t = {ax - x0, ay - y0, az - z0, bx - x0, by - y0, bz - z0, cx - x0, cy - y0, cz - z0};
        double[] size = {N, height, N};
        for (int k = 0; k < 3; k++) {
            if (Math.max(Math.max(t[k], t[k + 3]), t[k + 6]) < 0 || Math.min(Math.min(t[k], t[k + 3]), t[k + 6]) > size[k]) {
                return;
            }
        }
        if (count * 9 == triangles.length) {
            triangles = Arrays.copyOf(triangles, triangles.length * 2);
        }
        System.arraycopy(t, 0, triangles, count++ * 9, 9);
        for (int axis = 0; axis < 3; axis++) {
            int u = (axis + 1) % 3, v = (axis + 2) % 3;
            for (int line = 0; line < 5; line++) {
                double du = line == 0 ? 0 : (line & 1) == 0 ? ASIDE : -ASIDE, dv = line == 0 ? 0 : line > 2 ? ASIDE : -ASIDE;
                int bit = 1 << axis * 5 + line;
                cross(t, 0, axis, u, v, 0.5 + du, 0.5 + dv, 1, size[u], size[v], (iu, iv, at) -> {
                    int along = (int) Math.floor(at - 0.5);
                    if (along < 0 || along >= size[axis0(bit)]) {
                        return;
                    }
                    int x = axis0(bit) == 0 ? along : axis0(bit) == 1 ? iv : iu, y = axis0(bit) == 1 ? along : axis0(bit) == 2 ? iv : iu,
                            z = axis0(bit) == 2 ? along : axis0(bit) == 0 ? iv : iu;
                    int cell = (y * N + z) * N + x;
                    lines[cell] |= (short) bit;
                    if (bit == 1 << 5) {
                        floors.merge(cell, (float) at, Math::max);
                    }
                });
            }
        }
    }

    private static int axis0(int bit) {
        return bit < 1 << 5 ? 0 : bit < 1 << 10 ? 1 : 2;
    }

    interface Crossing {
        void at(int iu, int iv, double at);
    }

    /** The lines of a grid, along an axis, that a triangle crosses: those through {@code (iu * step + from)}. */
    static void cross(double[] t, int o, int axis, int u, int v, double fromU, double fromV, double step, double sizeU, double sizeV, Crossing found) {
        double au = t[o + u], av = t[o + v], bu = t[o + 3 + u] - au, bv = t[o + 3 + v] - av, cu = t[o + 6 + u] - au, cv = t[o + 6 + v] - av;
        double area = bu * cv - bv * cu;
        if (Math.abs(area) < 1e-12) {
            return; // seen from its edge
        }
        double lowU = au + Math.min(0, Math.min(bu, cu)), highU = au + Math.max(0, Math.max(bu, cu)), lowV = av + Math.min(0, Math.min(bv, cv)),
                highV = av + Math.max(0, Math.max(bv, cv));
        int u0 = Math.max(0, (int) Math.ceil((lowU - fromU) / step - EPS)), u1 = (int) Math.min(Math.ceil(sizeU / step) - 1, Math.floor((highU - fromU) / step + EPS));
        int v0 = Math.max(0, (int) Math.ceil((lowV - fromV) / step - EPS)), v1 = (int) Math.min(Math.ceil(sizeV / step) - 1, Math.floor((highV - fromV) / step + EPS));
        for (int iv = v0; iv <= v1; iv++) {
            for (int iu = u0; iu <= u1; iu++) {
                double pu = iu * step + fromU - au, pv = iv * step + fromV - av;
                double s = (pu * cv - pv * cu) / area, r = (bu * pv - bv * pu) / area;
                if (s >= -EPS && r >= -EPS && s + r <= 1 + EPS) { // the edges count for both: no line goes between two triangles
                    found.at(iu, iv, t[o + axis] + s * (t[o + 3 + axis] - t[o + axis]) + r * (t[o + 6 + axis] - t[o + axis]));
                }
            }
        }
    }

    /** Between the middle of a block and the one of the next along an axis. */
    boolean between(int cell, int axis) {
        int five = lines[cell] >> axis * 5 & 31;
        return (five & 1) != 0 || five == 30;
    }

    /**
     * What water has to be over to go from a block to the next along x or z, when a mesh is in the way under their middles:
     * the top of the mesh, to a quarter of a block; or NaN.
     */
    double sill(int cell, int axis, int y) {
        int lower = axis == 0 ? 1 << 1 | 1 << 3 : 1 << 1 | 1 << 2, upper = axis == 0 ? 1 << 2 | 1 << 4 : 1 << 3 | 1 << 4;
        if ((lines[cell] >> axis * 5 & lower) == lower) {
            return y + 0.5 - ASIDE;
        }
        int under = y == 0 ? 0 : lines[cell - N * N] >> axis * 5;
        return (under & upper) != 0 ? y - 0.5 + ASIDE : (under & 1) != 0 ? y - 0.5 : Double.NaN;
    }

    boolean any(int cell) {
        return lines[cell] != 0;
    }

    /** The height of the mesh between a block and the one over it, or NaN. */
    float floor(int cell) {
        Float floor = floors.get(cell);
        return floor == null ? Float.NaN : floor;
    }

    /**
     * A piece of level surface held by meshes, finer than blocks: it ends at the mesh rather than at the edge of a block.
     * Its parts are counted from the corner of the block {@code x, z}; {@code wide} and {@code deep} are in blocks.
     */
    final class Patch {
        final int x, z, wide, deep;
        private final boolean[] east, south, in;
        private final float[] ground;

        Patch(int x, int z, int wide, int deep, double y) {
            this.x = x;
            this.z = z;
            this.wide = wide;
            this.deep = deep;
            int w = wide * FINE, d = deep * FINE;
            east = new boolean[w * d];
            south = new boolean[w * d];
            in = new boolean[w * d];
            ground = new float[w * d];
            Arrays.fill(ground, Float.NEGATIVE_INFINITY);
            double step = 1.0 / FINE;
            for (int i = 0; i < count; i++) {
                int o = i * 9;
                double low = Math.min(triangles[o + 1], Math.min(triangles[o + 4], triangles[o + 7])), high = Math.max(triangles[o + 1], Math.max(triangles[o + 4], triangles[o + 7]));
                if (low > y || Math.max(triangles[o], Math.max(triangles[o + 3], triangles[o + 6])) < x || Math.min(triangles[o], Math.min(triangles[o + 3], triangles[o + 6])) > x + wide
                        || Math.max(triangles[o + 2], Math.max(triangles[o + 5], triangles[o + 8])) < z
                        || Math.min(triangles[o + 2], Math.min(triangles[o + 5], triangles[o + 8])) > z + deep) {
                    continue;
                }
                double[] t = new double[9];
                for (int k = 0; k < 9; k += 3) {
                    t[k] = triangles[o + k] - x;
                    t[k + 1] = triangles[o + k + 1];
                    t[k + 2] = triangles[o + k + 2] - z;
                }
                cross(t, 0, 1, 0, 2, step / 2, step / 2, step, wide, deep, (iu, iv, at) -> {
                    int cell = iv * w + iu;
                    if (at <= y + 0.02 && at > ground[cell]) {
                        ground[cell] = (float) at;
                    }
                });
                if (high >= y) {
                    cut(t, y, w, d);
                }
            }
        }

        /** Where a triangle goes through the surface, one does not pass. */
        private void cut(double[] t, double y, int w, int d) {
            double[] p = new double[4];
            int n = 0;
            for (int k = 0; k < 3 && n < 4; k++) {
                int a = k * 3, b = (k + 1) % 3 * 3;
                double ya = t[a + 1] - y, yb = t[b + 1] - y;
                if (ya < 0 != yb < 0) {
                    double s = ya / (ya - yb);
                    p[n++] = (t[a] + (t[b] - t[a]) * s) * FINE;
                    p[n++] = (t[a + 2] + (t[b + 2] - t[a + 2]) * s) * FINE;
                }
            }
            if (n < 4) {
                return;
            }
            for (int way = 0; way < 2; way++) { // the lines through the middles of the parts, along x, then along z
                double a0 = p[way], b0 = p[1 - way], a1 = p[2 + way], b1 = p[3 - way];
                if (b0 > b1) {
                    double s = a0;
                    a0 = a1;
                    a1 = s;
                    s = b0;
                    b0 = b1;
                    b1 = s;
                }
                int lines = way == 0 ? d : w, along = way == 0 ? w : d;
                for (int line = Math.max(0, (int) Math.ceil(b0 - 0.5 - 1e-6)); line < lines && line + 0.5 <= b1 + 1e-6; line++) {
                    double at = b1 - b0 < 1e-9 ? a0 : a0 + (a1 - a0) * Math.clamp((line + 0.5 - b0) / (b1 - b0), 0, 1);
                    int cell = (int) Math.floor(at - 0.5);
                    if (cell >= 0 && cell < along) {
                        (way == 0 ? east : south)[way == 0 ? line * w + cell : cell * w + line] = true;
                    }
                }
            }
        }

        interface Allowed {
            boolean at(int x, int z);
        }

        /** From the middles of these blocks, as far as the meshes and {@code allowed} let it go. */
        void spread(int[] blocks, Allowed allowed) {
            int w = wide * FINE, d = deep * FINE;
            int[] queue = new int[w * d];
            int head = 0, tail = 0;
            for (int i = 0; i < blocks.length; i += 2) {
                int cell = ((blocks[i + 1] - z) * FINE + FINE / 2) * w + (blocks[i] - x) * FINE + FINE / 2;
                if (!in[cell]) {
                    in[cell] = true;
                    queue[tail++] = cell;
                }
            }
            while (head < tail) {
                int cell = queue[head++], cx = cell % w, cz = cell / w;
                for (int way = 0; way < 4; way++) {
                    int nx = cx + (way == 0 ? 1 : way == 1 ? -1 : 0), nz = cz + (way == 2 ? 1 : way == 3 ? -1 : 0), next = nz * w + nx;
                    if (nx < 0 || nz < 0 || nx >= w || nz >= d || in[next] || (way == 0 ? east[cell] : way == 1 ? east[next] : way == 2 ? south[cell] : south[next])
                            || !allowed.at(x + nx / FINE, z + nz / FINE)) {
                        continue;
                    }
                    in[next] = true;
                    queue[tail++] = next;
                }
            }
        }

        /** The parts of a block that are in it, row by row along x. */
        long of(int bx, int bz) {
            long mask = 0;
            if (bx < x || bz < z || bx >= x + wide || bz >= z + deep) {
                return 0;
            }
            for (int i = 0; i < FINE * FINE; i++) {
                if (in[((bz - z) * FINE + i / FINE) * wide * FINE + (bx - x) * FINE + i % FINE]) {
                    mask |= 1L << i;
                }
            }
            return mask;
        }

        /** The ground under each part, in the order of the mask. */
        float[] ground(int bx, int bz) {
            float[] out = new float[FINE * FINE];
            for (int i = 0; i < out.length; i++) {
                out[i] = ground[((bz - z) * FINE + i / FINE) * wide * FINE + (bx - x) * FINE + i % FINE];
            }
            return out;
        }
    }
}
