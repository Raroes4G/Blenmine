package blendermine.core.water;

import blendermine.core.scene.SceneModel;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * What an open object can hold: a bucket, a bath, the hull of a boat. Its inside is looked at in small cells; for a way it leans, the
 * water stays in those it cannot leave without going up. The same on the server, which knows how much water there is in it, and on the
 * clients, which draw it.
 */
public final class Vessel {
    /** Cells along its longest side. */
    private static final int FINE = 26;
    private static final int BINS = 160;

    private final int nx, ny, nz;
    private final double[] low = new double[3];
    private final double size;
    private final boolean[] wall;
    /** The triangles, in the axes of the object. */
    private final float[] corners;
    private Tilt last;

    private Vessel(SceneModel.Mesh mesh) {
        ByteBuffer data = mesh.data();
        corners = new float[mesh.corners() / 3 * 9];
        double[] high = {-1e30, -1e30, -1e30};
        Arrays.fill(low, 1e30);
        for (int i = 0; i < corners.length; i++) {
            corners[i] = data.getFloat(i / 3 * SceneModel.CORNER + i % 3 * 4);
            low[i % 3] = Math.min(low[i % 3], corners[i]);
            high[i % 3] = Math.max(high[i % 3], corners[i]);
        }
        size = Math.max(Math.max(high[0] - low[0], Math.max(high[1] - low[1], high[2] - low[2])) / FINE, 1e-6);
        int[] n = new int[3];
        for (int k = 0; k < 3; k++) {
            n[k] = (int) Math.ceil((high[k] - low[k]) / size) + 3; // open air all around
            low[k] -= size * 1.5;
        }
        nx = n[0];
        ny = n[1];
        nz = n[2];
        wall = new boolean[nx * ny * nz];
        for (int t = 0; t + 8 < corners.length; t += 9) {
            double longest = 0;
            for (int k = 0; k < 3; k++) {
                longest = Math.max(longest, Math.max(corners[t + k], Math.max(corners[t + 3 + k], corners[t + 6 + k])) - Math.min(corners[t + k], Math.min(corners[t + 3 + k], corners[t + 6 + k])));
            }
            int parts = Math.max(1, (int) Math.ceil(longest / size / 0.4));
            for (int i = 0; i <= parts; i++) {
                for (int j = 0; j <= parts - i; j++) {
                    double u = (double) i / parts, v = (double) j / parts, w = 1 - u - v;
                    int cell = cell(corners[t] * w + corners[t + 3] * u + corners[t + 6] * v, corners[t + 1] * w + corners[t + 4] * u + corners[t + 7] * v,
                            corners[t + 2] * w + corners[t + 5] * u + corners[t + 8] * v);
                    if (cell >= 0) {
                        wall[cell] = true;
                    }
                }
            }
        }
    }

    /** Null for a mesh with nothing in it, or too much. */
    public static Vessel of(SceneModel.Mesh mesh) {
        return mesh == null || mesh.corners() < 9 || mesh.corners() > 300_000 ? null : new Vessel(mesh);
    }

    private int cell(double x, double y, double z) {
        int cx = (int) Math.floor((x - low[0]) / size), cy = (int) Math.floor((y - low[1]) / size), cz = (int) Math.floor((z - low[2]) / size);
        return cx < 0 || cy < 0 || cz < 0 || cx >= nx || cy >= ny || cz >= nz ? -1 : (cz * ny + cy) * nx + cx;
    }

    /** What it holds when it leans in one way. */
    public final class Tilt {
        final double[] up;
        final boolean[] holds;
        /** How many cells hold water under each height. */
        private final double[] under = new double[BINS + 1];
        private final double least, step;
        /** Cells it can fill; and the height at which it overflows. */
        public final int cells;
        public final double rim;

        private Tilt(double[] up) {
            this.up = up;
            int count = nx * ny * nz;
            double[] spill = new double[count];
            Arrays.fill(spill, Double.POSITIVE_INFINITY);
            PriorityQueue<double[]> queue = new PriorityQueue<>(java.util.Comparator.comparingDouble(a -> a[0]));
            for (int i = 0; i < count; i++) {
                int x = i % nx, y = i / nx % ny, z = i / nx / ny;
                if (x == 0 || y == 0 || z == 0 || x == nx - 1 || y == ny - 1 || z == nz - 1) {
                    spill[i] = height(x, y, z);
                    queue.add(new double[] {spill[i], i});
                }
            }
            int[] steps = {1, -1, nx, -nx, nx * ny, -nx * ny};
            while (!queue.isEmpty()) {
                double[] next = queue.poll();
                int i = (int) next[1];
                if (next[0] > spill[i]) {
                    continue;
                }
                int x = i % nx, y = i / nx % ny, z = i / nx / ny;
                for (int d = 0; d < 6; d++) {
                    if (d == 0 && x == nx - 1 || d == 1 && x == 0 || d == 2 && y == ny - 1 || d == 3 && y == 0 || d == 4 && z == nz - 1 || d == 5 && z == 0) {
                        continue;
                    }
                    int j = i + steps[d];
                    if (wall[j]) {
                        continue;
                    }
                    double through = Math.max(next[0], height(j % nx, j / nx % ny, j / nx / ny));
                    if (through < spill[j] - 1e-12) {
                        spill[j] = through;
                        queue.add(new double[] {through, j});
                    }
                }
            }
            holds = new boolean[count];
            double thick = (Math.abs(up[0]) + Math.abs(up[1]) + Math.abs(up[2])) * size, lowest = 1e30, highest = -1e30, rim = Double.NaN;
            int found = 0;
            for (int i = 0; i < count; i++) {
                double h = height(i % nx, i / nx % ny, i / nx / ny);
                if (!wall[i] && spill[i] < Double.POSITIVE_INFINITY && spill[i] > h + thick * 0.3) {
                    holds[i] = true;
                    found++;
                    if (h < lowest) {
                        lowest = h;
                        rim = spill[i];
                    }
                    highest = Math.max(highest, h);
                }
            }
            cells = found;
            least = lowest - thick / 2;
            step = Math.max((highest + thick / 2 - least) / BINS, 1e-9);
            for (int i = 0; i < count && found > 0; i++) {
                if (holds[i]) {
                    double from = (height(i % nx, i / nx % ny, i / nx / ny) - thick / 2 - least) / step, to = from + thick / step;
                    for (int b = Math.max(0, (int) from); b < BINS && b < to; b++) {
                        under[b + 1] += (Math.min(to, b + 1) - Math.max(from, b)) / (to - from);
                    }
                }
            }
            for (int b = 0; b < BINS; b++) {
                under[b + 1] += under[b];
            }
            this.rim = rim + thick / 2;
        }

        private double height(int x, int y, int z) {
            return up[0] * (low[0] + (x + 0.5) * size) + up[1] * (low[1] + (y + 0.5) * size) + up[2] * (low[2] + (z + 0.5) * size);
        }

        /** The height of the water when it fills so many cells; NaN when it is empty. */
        public double level(double filled) {
            if (cells == 0 || filled <= 0) {
                return Double.NaN;
            }
            int a = 0, b = BINS;
            while (b - a > 1) {
                int m = (a + b) / 2;
                if (under[m] < filled) {
                    a = m;
                } else {
                    b = m;
                }
            }
            double part = under[b] - under[a] < 1e-9 ? 1 : Math.clamp((filled - under[a]) / (under[b] - under[a]), 0, 1);
            return least + (a + part) * step;
        }

        /** The lowest place where there can be water. */
        public double bottom() {
            return least;
        }

        /** The middle of the water, in the axes of the object. */
        public double[] middle(double level) {
            double[] sum = new double[3];
            int count = 0;
            for (int i = 0; i < holds.length; i++) {
                int x = i % nx, y = i / nx % ny, z = i / nx / ny;
                if (holds[i] && height(x, y, z) <= level) {
                    sum[0] += low[0] + (x + 0.5) * size;
                    sum[1] += low[1] + (y + 0.5) * size;
                    sum[2] += low[2] + (z + 0.5) * size;
                    count++;
                }
            }
            return count == 0 ? null : new double[] {sum[0] / count, sum[1] / count, sum[2] / count};
        }
    }

    /**
     * @param m from the object to the world: 3 rows of 4. Heights are those of the world, less {@code m[7]}
     */
    public Tilt tilt(double[] m) {
        double[] up = {m[4], m[5], m[6]};
        Tilt known = last;
        if (known != null) {
            double dot = 0, a = 0, b = 0;
            for (int k = 0; k < 3; k++) {
                dot += up[k] * known.up[k];
                a += up[k] * up[k];
                b += known.up[k] * known.up[k];
            }
            if (Math.abs(a - b) < 1e-3 * a && dot > 0.9997 * Math.sqrt(a * b)) {
                return known;
            }
        }
        return last = new Tilt(up);
    }

    /** Of one cell in the world, in cubic blocks. */
    public double cell(double[] m) {
        return size * size * size * Math.abs(m[0] * (m[5] * m[10] - m[6] * m[9]) - m[1] * (m[4] * m[10] - m[6] * m[8]) + m[2] * (m[4] * m[9] - m[5] * m[8]));
    }

    /**
     * The surface of the water at a height of the world: strips along x, each {@code x0, x1, z, x0, x1, z} of its two sides, exactly from
     * wall to wall.
     *
     * @param m    from the object to the world, and {@code back} from the world to it
     * @param hole also over the places that hold no water: the whole opening
     */
    public List<double[]> surface(Tilt tilt, double[] m, double[] back, double y, boolean hole) {
        double lowX = 1e30, highX = -1e30, lowZ = 1e30, highZ = -1e30;
        List<double[]> cuts = new ArrayList<>(); // x, z of both ends
        double[] p = new double[9];
        for (int t = 0; t + 8 < corners.length; t += 9) {
            for (int c = 0; c < 3; c++) {
                double cx = corners[t + c * 3], cy = corners[t + c * 3 + 1], cz = corners[t + c * 3 + 2];
                p[c * 3] = m[0] * cx + m[1] * cy + m[2] * cz + m[3];
                p[c * 3 + 1] = m[4] * cx + m[5] * cy + m[6] * cz + m[7];
                p[c * 3 + 2] = m[8] * cx + m[9] * cy + m[10] * cz + m[11];
            }
            double[] cut = new double[4];
            int n = 0;
            for (int c = 0; c < 3 && n < 2; c++) {
                int d = (c + 1) % 3;
                double a = p[c * 3 + 1] - y, b = p[d * 3 + 1] - y;
                if (a > 0 != b > 0) {
                    double s = a / (a - b);
                    cut[n * 2] = p[c * 3] + (p[d * 3] - p[c * 3]) * s;
                    cut[n * 2 + 1] = p[c * 3 + 2] + (p[d * 3 + 2] - p[c * 3 + 2]) * s;
                    n++;
                }
            }
            if (n == 2) {
                cuts.add(cut);
                lowX = Math.min(lowX, Math.min(cut[0], cut[2]));
                highX = Math.max(highX, Math.max(cut[0], cut[2]));
                lowZ = Math.min(lowZ, Math.min(cut[1], cut[3]));
                highZ = Math.max(highZ, Math.max(cut[1], cut[3]));
            }
        }
        List<double[]> out = new ArrayList<>();
        if (cuts.isEmpty() || highZ - lowZ < 1e-6) {
            return out;
        }
        int rows = 28;
        List<List<double[]>> spans = new ArrayList<>();
        double[] zs = new double[rows + 1];
        for (int r = 0; r <= rows; r++) {
            double z = lowZ + (highZ - lowZ) * Math.clamp((double) r / rows, 0.002, 0.998);
            zs[r] = z;
            List<Double> xs = new ArrayList<>();
            for (double[] c : cuts) {
                if (c[1] > z != c[3] > z) {
                    xs.add(c[0] + (c[2] - c[0]) * (z - c[1]) / (c[3] - c[1]));
                }
            }
            xs.sort(null);
            List<double[]> row = new ArrayList<>();
            for (int i = 0; i + 1 < xs.size(); i++) {
                double a = xs.get(i), b = xs.get(i + 1);
                if (b - a < 1e-4) {
                    continue;
                }
                int in = 0;
                for (int s = 1; s <= 5; s++) { // some of it at least is in the hollow
                    double x = a + (b - a) * s / 6, h = y - 0.25 * size * Math.sqrt(tilt.up[0] * tilt.up[0] + tilt.up[1] * tilt.up[1] + tilt.up[2] * tilt.up[2]);
                    int cell = cell(back[0] * x + back[1] * h + back[2] * z + back[3], back[4] * x + back[5] * h + back[6] * z + back[7], back[8] * x + back[9] * h + back[10] * z + back[11]);
                    in += cell >= 0 && (tilt.holds[cell] || hole && !wall[cell] && near(tilt, cell)) ? 1 : 0;
                }
                if (in >= 1) {
                    if (!row.isEmpty() && row.getLast()[1] >= a - 1e-6) {
                        row.getLast()[1] = b;
                    } else {
                        row.add(new double[] {a, b});
                    }
                }
            }
            spans.add(row);
        }
        for (int r = 0; r < rows; r++) {
            List<double[]> a = spans.get(r), b = spans.get(r + 1);
            if (a.size() == b.size()) {
                for (int i = 0; i < a.size(); i++) {
                    out.add(new double[] {a.get(i)[0], a.get(i)[1], zs[r], b.get(i)[0], b.get(i)[1], zs[r + 1]});
                }
            } else {
                double half = (zs[r] + zs[r + 1]) / 2;
                a.forEach(s -> out.add(new double[] {s[0], s[1], zs[a == spans.getFirst() ? 0 : spans.indexOf(a)], s[0], s[1], half}));
                b.forEach(s -> out.add(new double[] {s[0], s[1], half, s[0], s[1], zs[spans.indexOf(b)]}));
            }
        }
        return out;
    }

    /** One that holds water is just under. */
    private boolean near(Tilt tilt, int cell) {
        int axis = Math.abs(tilt.up[0]) > Math.abs(tilt.up[1]) ? Math.abs(tilt.up[0]) > Math.abs(tilt.up[2]) ? 0 : 2 : Math.abs(tilt.up[1]) > Math.abs(tilt.up[2]) ? 1 : 2;
        int step = (axis == 0 ? 1 : axis == 1 ? nx : nx * ny) * (tilt.up[axis] > 0 ? -1 : 1);
        for (int i = 1, at = cell + step; i <= 3 && at >= 0 && at < tilt.holds.length; i++, at += step) {
            if (tilt.holds[at]) {
                return true;
            }
        }
        return false;
    }
}
