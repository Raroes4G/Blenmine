package blendermine.core.physics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A convex solid: its corners, its flat faces and its edges, around the origin of its own axes. Made of any points: what
 * is inside is dropped, and a round shape keeps a few dozen corners.
 */
public final class Hull {
    /** Corners a shape may have, more or less: each pair of shapes that touch compares them all. */
    private static final int MOST = 40;
    /** Nothing is thinner than this, in blocks: a plane would have no inside. */
    static final double THIN = 0.04;

    /** x, y, z of each corner. */
    final double[] corners;
    /** The corners of each face, counter-clockwise seen from outside. */
    final int[][] faces;
    /** Of each face: x, y, z. */
    final double[] normals;
    /** Of each edge: two corners, then the two faces it is between (-1 if there is only one). */
    final int[] edges;

    private Hull(double[] corners, int[][] faces, double[] normals, int[] edges) {
        this.corners = corners;
        this.faces = faces;
        this.normals = normals;
        this.edges = edges;
    }

    private static final Map<Integer, double[]> DIRECTIONS = new HashMap<>();

    /** Places all around, as evenly as it goes, and the 26 that a cube has. */
    private static double[] directions(int count) {
        return DIRECTIONS.computeIfAbsent(count, n -> {
            double[] out = new double[(n + 26) * 3];
            int o = 0;
            for (int i = 0; i < 27; i++) {
                int x = i % 3 - 1, y = i / 3 % 3 - 1, z = i / 9 - 1;
                if (x != 0 || y != 0 || z != 0) {
                    out[o++] = x;
                    out[o++] = y;
                    out[o++] = z;
                }
            }
            for (int i = 0; i < n; i++) {
                double h = 1 - (2 * i + 1.0) / n, r = Math.sqrt(1 - h * h), a = i * Math.PI * (3 - Math.sqrt(5));
                out[o++] = r * Math.cos(a);
                out[o++] = r * Math.sin(a);
                out[o++] = h;
            }
            return out;
        });
    }

    /** @param points x, y, z each; they may be many, and on top of each other */
    public static Hull of(double[] points) {
        double[] low = {1e30, 1e30, 1e30}, high = {-1e30, -1e30, -1e30};
        for (int i = 0; i < points.length; i++) {
            low[i % 3] = Math.min(low[i % 3], points[i]);
            high[i % 3] = Math.max(high[i % 3], points[i]);
        }
        double size = Math.max(high[0] - low[0], Math.max(high[1] - low[1], high[2] - low[2]));
        boolean thin = false;
        for (int k = 0; k < 3; k++) {
            if (high[k] - low[k] < THIN) { // both sides of it
                double[] thick = new double[points.length * 2];
                double middle = (low[k] + high[k]) / 2;
                for (int i = 0; i < points.length; i++) {
                    thick[i] = i % 3 == k ? middle - THIN / 2 : points[i];
                    thick[points.length + i] = i % 3 == k ? middle + THIN / 2 : points[i];
                }
                points = thick;
                low[k] = middle - THIN / 2;
                high[k] = middle + THIN / 2;
                thin = true;
            }
        }
        double near = Math.max(size, THIN) * 1e-3;
        double[] kept = distinct(points, near, 60);
        if (kept.length / 3 > MOST) {
            kept = extremes(points, near, thin ? 30 : 14);
        }
        Hull hull = build(kept, near);
        return hull != null ? hull : box(low[0], low[1], low[2], high[0], high[1], high[2]);
    }

    /** The farthest points each way. */
    private static double[] extremes(double[] points, double near, int count) {
        double[] around = directions(count), found = new double[around.length];
        for (int d = 0; d < around.length; d += 3) {
            double best = -1e30;
            for (int i = 0; i < points.length; i += 3) {
                double along = points[i] * around[d] + points[i + 1] * around[d + 1] + points[i + 2] * around[d + 2];
                if (along > best + near * 1e-3) {
                    best = along;
                    System.arraycopy(points, i, found, d, 3);
                }
            }
        }
        return distinct(found, near, Integer.MAX_VALUE);
    }

    private static double[] distinct(double[] points, double near, int most) {
        double[] out = new double[Math.min(points.length, most > 1 << 20 ? points.length : (most + 1) * 3)];
        int count = 0;
        for (int i = 0; i < points.length && count <= most; i += 3) {
            boolean known = false;
            for (int j = 0; j < count * 3 && !known; j += 3) {
                known = Math.abs(points[i] - out[j]) < near && Math.abs(points[i + 1] - out[j + 1]) < near && Math.abs(points[i + 2] - out[j + 2]) < near;
            }
            if (!known) {
                if (count * 3 == out.length) {
                    break;
                }
                System.arraycopy(points, i, out, count++ * 3, 3);
            }
        }
        return java.util.Arrays.copyOf(out, count * 3);
    }

    public static Hull box(double x0, double y0, double z0, double x1, double y1, double z1) {
        double[] c = new double[24];
        for (int i = 0; i < 8; i++) {
            c[i * 3] = (i & 1) == 0 ? x0 : x1;
            c[i * 3 + 1] = (i & 2) == 0 ? y0 : y1;
            c[i * 3 + 2] = (i & 4) == 0 ? z0 : z1;
        }
        return new Hull(c, BOX_FACES, BOX_NORMALS, BOX_EDGES);
    }

    private static final int[][] BOX_FACES = {{0, 4, 6, 2}, {1, 3, 7, 5}, {0, 1, 5, 4}, {2, 6, 7, 3}, {0, 2, 3, 1}, {4, 5, 7, 6}};
    private static final double[] BOX_NORMALS = {-1, 0, 0, 1, 0, 0, 0, -1, 0, 0, 1, 0, 0, 0, -1, 0, 0, 1};
    private static final int[] BOX_EDGES = edges(BOX_FACES);

    /** A triangle, seen from both sides. */
    static Hull triangle(double[] t) {
        double ux = t[3] - t[0], uy = t[4] - t[1], uz = t[5] - t[2], vx = t[6] - t[0], vy = t[7] - t[1], vz = t[8] - t[2];
        double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, length = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(length > 1e-10)) {
            return null;
        }
        nx /= length;
        ny /= length;
        nz /= length;
        return new Hull(t, TRIANGLE_FACES, new double[] {nx, ny, nz, -nx, -ny, -nz}, TRIANGLE_EDGES);
    }

    private static final int[][] TRIANGLE_FACES = {{0, 1, 2}, {0, 2, 1}};
    private static final int[] TRIANGLE_EDGES = {0, 1, 0, 1, 1, 2, 0, 1, 2, 0, 0, 1};

    /** Every plane through three points that has all the others on one side is a face. */
    private static Hull build(double[] p, double near) {
        int count = p.length / 3;
        if (count < 4) {
            return null;
        }
        List<int[]> faces = new ArrayList<>();
        List<double[]> planes = new ArrayList<>();
        int[] on = new int[count];
        for (int a = 0; a < count; a++) {
            for (int b = a + 1; b < count; b++) {
                double ux = p[b * 3] - p[a * 3], uy = p[b * 3 + 1] - p[a * 3 + 1], uz = p[b * 3 + 2] - p[a * 3 + 2];
                double ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
                next:
                for (int c = b + 1; c < count; c++) {
                    double vx = p[c * 3] - p[a * 3], vy = p[c * 3 + 1] - p[a * 3 + 1], vz = p[c * 3 + 2] - p[a * 3 + 2];
                    double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, length = Math.sqrt(nx * nx + ny * ny + nz * nz);
                    if (length < near * 4 * Math.max(ul, Math.sqrt(vx * vx + vy * vy + vz * vz))) {
                        continue; // on a line
                    }
                    nx /= length;
                    ny /= length;
                    nz /= length;
                    double at = nx * p[a * 3] + ny * p[a * 3 + 1] + nz * p[a * 3 + 2];
                    boolean over = false, under = false;
                    int flat = 0;
                    for (int i = 0; i < count; i++) {
                        double d = nx * p[i * 3] + ny * p[i * 3 + 1] + nz * p[i * 3 + 2] - at;
                        if (d > near) {
                            over = true;
                        } else if (d < -near) {
                            under = true;
                        } else {
                            on[flat++] = i;
                        }
                        if (over && under) {
                            continue next;
                        }
                    }
                    if (!over && !under) {
                        return null; // all in one plane
                    }
                    if (over) {
                        nx = -nx;
                        ny = -ny;
                        nz = -nz;
                    }
                    int same = -1;
                    for (int i = 0; i < planes.size() && same < 0; i++) {
                        double[] other = planes.get(i);
                        same = other[0] * nx + other[1] * ny + other[2] * nz > 0.9998 ? i : -1;
                    }
                    if (same >= 0 && faces.get(same).length >= flat) {
                        continue;
                    }
                    int[] loop = loop(p, on, flat, nx, ny, nz, near);
                    if (loop == null) {
                        continue;
                    }
                    if (same >= 0) {
                        faces.set(same, loop);
                        planes.set(same, new double[] {nx, ny, nz});
                    } else {
                        faces.add(loop);
                        planes.add(new double[] {nx, ny, nz});
                    }
                }
            }
        }
        if (faces.size() < 4) {
            return null;
        }
        int[][] all = faces.toArray(int[][]::new);
        double[] normals = new double[planes.size() * 3];
        for (int i = 0; i < planes.size(); i++) {
            System.arraycopy(planes.get(i), 0, normals, i * 3, 3);
        }
        return new Hull(p, all, normals, edges(all));
    }

    /** The corners of a face, in the order one meets them, without those in the middle of a side. */
    private static int[] loop(double[] p, int[] on, int flat, double nx, double ny, double nz, double near) {
        double cx = 0, cy = 0, cz = 0;
        for (int i = 0; i < flat; i++) {
            cx += p[on[i] * 3] / flat;
            cy += p[on[i] * 3 + 1] / flat;
            cz += p[on[i] * 3 + 2] / flat;
        }
        double ax = Math.abs(nx) > 0.7 ? 0 : 1, ay = 1 - ax;
        double ux = ay * nz, uy = -ax * nz, uz = ax * ny - ay * nx, length = Math.sqrt(ux * ux + uy * uy + uz * uz);
        ux /= length;
        uy /= length;
        uz /= length;
        double vx = ny * uz - nz * uy, vy = nz * ux - nx * uz, vz = nx * uy - ny * ux;
        Integer[] order = new Integer[flat];
        double[] angle = new double[p.length / 3];
        for (int i = 0; i < flat; i++) {
            int v = on[i];
            order[i] = v;
            double x = p[v * 3] - cx, y = p[v * 3 + 1] - cy, z = p[v * 3 + 2] - cz;
            angle[v] = Math.atan2(x * vx + y * vy + z * vz, x * ux + y * uy + z * uz);
        }
        java.util.Arrays.sort(order, java.util.Comparator.comparingDouble(v -> angle[v]));
        List<Integer> ring = new ArrayList<>(List.of(order));
        for (int i = 0; i < ring.size() && ring.size() > 3; ) {
            int a = ring.get((i + ring.size() - 1) % ring.size()), b = ring.get(i), c = ring.get((i + 1) % ring.size());
            double sx = p[c * 3] - p[a * 3], sy = p[c * 3 + 1] - p[a * 3 + 1], sz = p[c * 3 + 2] - p[a * 3 + 2], sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
            double tx = p[b * 3] - p[a * 3], ty = p[b * 3 + 1] - p[a * 3 + 1], tz = p[b * 3 + 2] - p[a * 3 + 2];
            double out = (sy * tz - sz * ty) * nx + (sz * tx - sx * tz) * ny + (sx * ty - sy * tx) * nz; // to the right of a side: outside
            if (-out <= near * sl) {
                ring.remove(i);
            } else {
                i++;
            }
        }
        return ring.size() < 3 ? null : ring.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int[] edges(int[][] faces) {
        Map<Long, int[]> found = new java.util.LinkedHashMap<>();
        for (int f = 0; f < faces.length; f++) {
            for (int i = 0; i < faces[f].length; i++) {
                int a = faces[f][i], b = faces[f][(i + 1) % faces[f].length];
                int[] edge = found.computeIfAbsent((long) Math.min(a, b) << 32 | Math.max(a, b), k -> new int[] {a, b, -1, -1});
                edge[edge[2] < 0 ? 2 : 3] = f;
            }
        }
        int[] out = new int[found.size() * 4];
        int o = 0;
        for (int[] edge : found.values()) {
            System.arraycopy(edge, 0, out, o, 4);
            o += 4;
        }
        return out;
    }

    /** Volume, its middle (x, y, z), then the inertia of a mass of one around that middle: xx, yy, zz, xy, xz, yz. */
    double[] solid() {
        double volume = 0, mx = 0, my = 0, mz = 0, xx = 0, yy = 0, zz = 0, xy = 0, xz = 0, yz = 0;
        for (int[] face : faces) {
            for (int i = 1; i + 1 < face.length; i++) {
                int a = face[0] * 3, b = face[i] * 3, c = face[i + 1] * 3;
                double[] p = corners;
                double d = p[a] * (p[b + 1] * p[c + 2] - p[b + 2] * p[c + 1]) + p[a + 1] * (p[b + 2] * p[c] - p[b] * p[c + 2])
                        + p[a + 2] * (p[b] * p[c + 1] - p[b + 1] * p[c]);
                volume += d / 6;
                double sx = p[a] + p[b] + p[c], sy = p[a + 1] + p[b + 1] + p[c + 1], sz = p[a + 2] + p[b + 2] + p[c + 2];
                mx += d * sx / 24;
                my += d * sy / 24;
                mz += d * sz / 24;
                xx += d * (sx * sx + p[a] * p[a] + p[b] * p[b] + p[c] * p[c]) / 120;
                yy += d * (sy * sy + p[a + 1] * p[a + 1] + p[b + 1] * p[b + 1] + p[c + 1] * p[c + 1]) / 120;
                zz += d * (sz * sz + p[a + 2] * p[a + 2] + p[b + 2] * p[b + 2] + p[c + 2] * p[c + 2]) / 120;
                xy += d * (sx * sy + p[a] * p[a + 1] + p[b] * p[b + 1] + p[c] * p[c + 1]) / 120;
                xz += d * (sx * sz + p[a] * p[a + 2] + p[b] * p[b + 2] + p[c] * p[c + 2]) / 120;
                yz += d * (sy * sz + p[a + 1] * p[a + 2] + p[b + 1] * p[b + 2] + p[c + 1] * p[c + 2]) / 120;
            }
        }
        if (!(volume > 1e-12)) {
            return new double[] {1e-6, 0, 0, 0, 1, 1, 1, 0, 0, 0};
        }
        double x = mx / volume, y = my / volume, z = mz / volume;
        xx = xx / volume - x * x;
        yy = yy / volume - y * y;
        zz = zz / volume - z * z;
        return new double[] {volume, x, y, z, yy + zz, xx + zz, xx + yy, -(xy / volume - x * y), -(xz / volume - x * z), -(yz / volume - y * z)};
    }

    Hull moved(double x, double y, double z) {
        double[] c = corners.clone();
        for (int i = 0; i < c.length; i += 3) {
            c[i] += x;
            c[i + 1] += y;
            c[i + 2] += z;
        }
        return new Hull(c, faces, normals, edges);
    }

    public int size() {
        return corners.length / 3;
    }
}
