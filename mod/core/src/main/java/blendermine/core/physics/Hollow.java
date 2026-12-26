package blendermine.core.physics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Cuts a shape that has hollows (a bowl, a basket, a chair) in a few pieces that have none, for {@link Dynamics}. What is empty in
 * the hull of a piece is counted on a grid; the piece that has the most of it is cut in two, where that leaves the least.
 */
public final class Hollow {
    /** Pieces at most: each one costs as much as a body. */
    private static final int MOST = 28;
    /** Places looked at along the longest side. */
    private static final int GRID = 44;

    /** @param empty places in its hull where there is nothing; {@code low} and {@code high}: the box around them */
    private record Piece(double[] triangles, Hull hull, double empty, double[] low, double[] high) {}

    private final double[] origin = new double[3];
    private final int[] count = new int[3];
    private final double cell;
    /** Where the shape is full. */
    private final boolean[] full;

    private Hollow(double[] corners, double size) {
        double[] low = {1e30, 1e30, 1e30}, high = {-1e30, -1e30, -1e30};
        for (int i = 0; i < corners.length; i++) {
            low[i % 3] = Math.min(low[i % 3], corners[i]);
            high[i % 3] = Math.max(high[i % 3], corners[i]);
        }
        cell = Math.max(size, 1e-6) / GRID;
        for (int k = 0; k < 3; k++) {
            count[k] = Math.max(1, (int) Math.ceil((high[k] - low[k]) / cell));
            origin[k] = (low[k] + high[k]) / 2 - (count[k] - 1) / 2.0 * cell;
        }
        full = new boolean[count[0] * count[1] * count[2]];
        if (closed(corners, size)) {
            fill(corners);
        }
    }

    /** A place is inside when a line straight up from it crosses the surface an odd number of times. */
    private void fill(double[] t) {
        for (int x = 0; x < count[0]; x++) {
            for (int y = 0; y < count[1]; y++) {
                double px = origin[0] + (x + 0.0137) * cell, py = origin[1] + (y + 0.0071) * cell; // never on an edge
                for (int o = 0; o < t.length; o += 9) {
                    double d1 = (t[o + 3] - t[o]) * (py - t[o + 1]) - (t[o + 4] - t[o + 1]) * (px - t[o]), d2 = (t[o + 6] - t[o + 3]) * (py - t[o + 4]) - (t[o + 7] - t[o + 4]) * (px - t[o + 3]),
                            d3 = (t[o] - t[o + 6]) * (py - t[o + 7]) - (t[o + 1] - t[o + 7]) * (px - t[o + 6]);
                    if (!(d1 > 0 && d2 > 0 && d3 > 0 || d1 < 0 && d2 < 0 && d3 < 0)) {
                        continue;
                    }
                    double sum = d1 + d2 + d3, z = (d2 * t[o + 2] + d3 * t[o + 5] + d1 * t[o + 8]) / sum;
                    int below = Math.min(count[2], (int) Math.ceil((z - origin[2]) / cell));
                    for (int k = 0; k < below; k++) {
                        full[(x * count[1] + y) * count[2] + k] ^= true;
                    }
                }
            }
        }
    }

    /**
     * @param corners   x, y, z of the corners of all the triangles, three each, counter-clockwise seen from outside
     * @param size      of the whole shape, along its longest side
     */
    public static List<double[]> split(double[] corners, double size) {
        Hollow look = new Hollow(corners, size);
        double enough = Math.max(6, look.full.length / 700.0);
        List<Piece> pieces = new ArrayList<>();
        pieces.add(look.piece(corners));
        while (pieces.size() < MOST) {
            Piece worst = null;
            for (Piece piece : pieces) {
                worst = piece.empty > enough && (worst == null || piece.empty > worst.empty) ? piece : worst;
            }
            if (worst == null) {
                break;
            }
            Piece[] best = look.cut(worst);
            pieces.remove(worst);
            if (best == null) {
                pieces.add(new Piece(worst.triangles, worst.hull, 0, worst.low, worst.high)); // it stays as it is
                continue;
            }
            pieces.add(best[0]);
            pieces.add(best[1]);
        }
        List<double[]> out = new ArrayList<>();
        for (Piece piece : pieces) {
            out.add(piece.hull.corners.clone());
        }
        return out;
    }

    private Piece piece(double[] triangles) {
        Hull hull = Hull.of(triangles);
        double[] low = {1e30, 1e30, 1e30}, high = {-1e30, -1e30, -1e30}, c = hull.corners;
        for (int i = 0; i < c.length; i++) {
            low[i % 3] = Math.min(low[i % 3], c[i]);
            high[i % 3] = Math.max(high[i % 3], c[i]);
        }
        // as many places as it is large, and one in the middle of what is thin: that is not to hide what is empty
        int[] n = new int[3];
        double[] step = new double[3];
        double weight = 1, thin = 1e30;
        for (int k = 0; k < 3; k++) {
            double wide = Math.max(high[k] - low[k], 1e-9);
            n[k] = Math.max(1, (int) Math.round(wide / cell));
            step[k] = wide / n[k];
            weight *= step[k] / cell;
            thin = Math.min(thin, wide);
        }
        double margin = Math.min(cell * 0.6, thin * 0.2);
        double[] at = new double[hull.faces.length], from = {1e30, 1e30, 1e30}, to = {-1e30, -1e30, -1e30};
        for (int f = 0; f < at.length; f++) {
            int v = hull.faces[f][0] * 3;
            at[f] = c[v] * hull.normals[f * 3] + c[v + 1] * hull.normals[f * 3 + 1] + c[v + 2] * hull.normals[f * 3 + 2] - margin;
        }
        double empty = 0;
        for (int x = 0; x < n[0]; x++) {
            double px = low[0] + (x + 0.5) * step[0];
            for (int y = 0; y < n[1]; y++) {
                double py = low[1] + (y + 0.5) * step[1];
                for (int z = 0; z < n[2]; z++) {
                    double pz = low[2] + (z + 0.5) * step[2];
                    if (full[(index(px, 0) * count[1] + index(py, 1)) * count[2] + index(pz, 2)]) {
                        continue;
                    }
                    boolean inside = true;
                    for (int f = 0; f < at.length && inside; f++) {
                        inside = px * hull.normals[f * 3] + py * hull.normals[f * 3 + 1] + pz * hull.normals[f * 3 + 2] < at[f];
                    }
                    if (inside) {
                        empty += weight;
                        from[0] = Math.min(from[0], px);
                        from[1] = Math.min(from[1], py);
                        from[2] = Math.min(from[2], pz);
                        to[0] = Math.max(to[0], px);
                        to[1] = Math.max(to[1], py);
                        to[2] = Math.max(to[2], pz);
                    }
                }
            }
        }
        return new Piece(triangles, hull, empty, from, to);
    }

    private int index(double v, int axis) {
        return Math.clamp(Math.round((v - origin[axis]) / cell), 0, count[axis] - 1);
    }

    /** Along one of the axes: where the least is empty after it. */
    private Piece[] cut(Piece whole) {
        double[] low = {1e30, 1e30, 1e30}, high = {-1e30, -1e30, -1e30};
        for (int i = 0; i < whole.triangles.length; i++) {
            low[i % 3] = Math.min(low[i % 3], whole.triangles[i]);
            high[i % 3] = Math.max(high[i % 3], whole.triangles[i]);
        }
        double longest = Math.max(high[0] - low[0], Math.max(high[1] - low[1], high[2] - low[2]));
        Piece[] best = null;
        double least = 1e30; // the first cuts of a bowl gain nothing yet
        for (int axis = 0; axis < 3; axis++) {
            double wide = high[axis] - low[axis];
            if (wide < cell * 1.5) {
                continue;
            }
            for (double at : new double[] {whole.low[axis] - cell * 0.6, whole.high[axis] + cell * 0.6, low[axis] + wide / 2, low[axis] + wide / 3, low[axis] + wide * 2 / 3}) {
                if (at < low[axis] + cell * 0.2 || at > high[axis] - cell * 0.2) {
                    continue;
                }
                double[][] sides = halves(whole.triangles, axis, at);
                if (sides[0].length < 9 || sides[1].length < 9) {
                    continue;
                }
                Piece a = piece(sides[0]), b = piece(sides[1]);
                double score = a.empty + b.empty + 0.12 * Math.max(a.empty, b.empty) - 0.04 * whole.empty * wide / longest; // rather two halves than a crumb
                if (score < least) {
                    least = score;
                    best = new Piece[] {a, b};
                }
            }
        }
        return best;
    }

    private static double[][] halves(double[] t, int axis, double at) {
        double[][] out = {new double[t.length * 2 + 9], new double[t.length * 2 + 9]};
        int[] size = new int[2];
        double[] poly = new double[15];
        for (int o = 0; o < t.length; o += 9) {
            for (int side = 0; side < 2; side++) {
                double sign = side == 0 ? 1 : -1;
                int n = 0;
                for (int k = 0; k < 3; k++) {
                    int a = o + k * 3, b = o + (k + 1) % 3 * 3;
                    double da = (t[a + axis] - at) * sign, db = (t[b + axis] - at) * sign;
                    if (da <= 0) {
                        System.arraycopy(t, a, poly, n++ * 3, 3);
                    }
                    if (da < 0 && db > 0 || da > 0 && db < 0) {
                        double f = da / (da - db);
                        for (int c = 0; c < 3; c++) {
                            poly[n * 3 + c] = t[a + c] + (t[b + c] - t[a + c]) * f;
                        }
                        n++;
                    }
                }
                for (int k = 1; k + 1 < n; k++) {
                    if (out[side].length < size[side] + 9) {
                        out[side] = Arrays.copyOf(out[side], out[side].length * 2);
                    }
                    System.arraycopy(poly, 0, out[side], size[side], 3);
                    System.arraycopy(poly, k * 3, out[side], size[side] + 3, 6);
                    size[side] += 9;
                }
            }
        }
        return new double[][] {Arrays.copyOf(out[0], size[0]), Arrays.copyOf(out[1], size[1])};
    }

    /** Every edge has a triangle on each side: it has an inside. */
    private static boolean closed(double[] t, double size) {
        double grid = Math.max(size, 1e-6) * 1e-5;
        Map<String, Integer> places = new HashMap<>();
        int[] index = new int[t.length / 3];
        for (int i = 0; i < index.length; i++) {
            index[i] = places.computeIfAbsent(Math.round(t[i * 3] / grid) + "," + Math.round(t[i * 3 + 1] / grid) + "," + Math.round(t[i * 3 + 2] / grid), k -> places.size());
        }
        Map<Long, Integer> edges = new HashMap<>();
        for (int i = 0; i < index.length; i += 3) {
            for (int k = 0; k < 3; k++) {
                int a = index[i + k], b = index[i + (k + 1) % 3];
                if (a != b) {
                    edges.merge((long) Math.min(a, b) << 32 | Math.max(a, b), 1, Integer::sum);
                }
            }
        }
        long open = edges.values().stream().filter(v -> v % 2 != 0).count();
        return open * 50 <= edges.size();
    }
}
