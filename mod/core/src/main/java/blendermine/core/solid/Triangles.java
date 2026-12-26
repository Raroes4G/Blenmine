package blendermine.core.solid;

import java.util.Arrays;

/**
 * Triangles of the world near an entity, and how far a box goes before it meets them. Boxes are
 * {@code {x0, y0, z0, x1, y1, z1}}.
 *
 * <p>The measure is exact, whatever the slope of a triangle: it is cut by the sides of the column the box sweeps, and
 * what is left is ahead of the box or not.
 */
public final class Triangles {
    /** Resting against a surface is not being in it. */
    private static final double SKIN = 1e-5;
    private static final double CONTACT = 1e-4;
    /** Feet this deep in the ground (a surface that moved, rounding) stand on it. */
    private static final double SUNK = 0.3;
    /** The height of the normal of the steepest slope one walks on: 50 degrees. */
    private static final double WALKABLE = 0.64;

    private double[] corners = new double[9 * 16];
    private int count;
    /** Of what moves: from where a place of it is now to where it was a tick before (3 rows of 4); null for what is still. */
    private double[][] before = new double[16][];
    private double[] moving;
    /** And what it belongs to: the scene, "|", the object. */
    private String[] of = new String[16];
    private String owner;
    private final double[] a = new double[3 * 12], b = new double[3 * 12];

    void add(double ax, double ay, double az, double bx, double by, double bz, double cx, double cy, double cz) {
        if (count * 9 == corners.length) {
            corners = Arrays.copyOf(corners, corners.length * 2);
            before = Arrays.copyOf(before, before.length * 2);
            of = Arrays.copyOf(of, of.length * 2);
        }
        of[count] = owner;
        before[count] = moving;
        int o = count++ * 9;
        corners[o] = ax;
        corners[o + 1] = ay;
        corners[o + 2] = az;
        corners[o + 3] = bx;
        corners[o + 4] = by;
        corners[o + 5] = bz;
        corners[o + 6] = cx;
        corners[o + 7] = cy;
        corners[o + 8] = cz;
    }

    /** What is added from now on moves so, or is still (null). */
    void moving(double[] before, String owner) {
        moving = before;
        this.owner = owner;
    }

    /** The scene and the object of one that moves, as "scene|object"; or null. */
    public String owner(int triangle) {
        return of[triangle];
    }

    /** From where a place of this one is now to where it was a tick before, or null if it is still. */
    public double[] before(int triangle) {
        return before[triangle];
    }

    public int count() {
        return count;
    }

    /** One of them: x, y, z of each corner. */
    public double[] corners(int triangle) {
        return Arrays.copyOfRange(corners, triangle * 9, triangle * 9 + 9);
    }

    /** Keeps the part of a polygon where {@code sign * (coordinate - limit) >= 0}. Returns its number of corners. */
    private static int cut(double[] in, int size, double[] out, int axis, double limit, int sign) {
        int kept = 0;
        for (int i = 0; i < size; i++) {
            int p = i * 3, q = (i + 1) % size * 3;
            double dp = sign * (in[p + axis] - limit), dq = sign * (in[q + axis] - limit);
            if (dp >= 0) {
                System.arraycopy(in, p, out, kept++ * 3, 3);
            }
            if (dp >= 0 != dq >= 0) {
                double t = dp / (dp - dq);
                for (int k = 0; k < 3; k++) {
                    out[kept * 3 + k] = k == axis ? limit : in[p + k] + (in[q + k] - in[p + k]) * t;
                }
                kept++;
            }
        }
        return kept;
    }

    /** Cuts a triangle by the sides of a box, except those of an axis (or -1). What is left is in {@link #a}. */
    private int cut(int triangle, double[] box, int except) {
        System.arraycopy(corners, triangle * 9, a, 0, 9);
        int size = 3;
        for (int axis = 0; axis < 3 && size > 0; axis++) {
            if (axis == except) {
                continue;
            }
            double low = box[axis] + SKIN, high = box[axis + 3] - SKIN;
            if (low > high) {
                low = high = (box[axis] + box[axis + 3]) / 2;
            }
            size = cut(a, size, b, axis, low, 1);
            size = cut(b, size, a, axis, high, -1);
        }
        return size;
    }

    private boolean walkable(int triangle) {
        int o = triangle * 9;
        double ux = corners[o + 3] - corners[o], uy = corners[o + 4] - corners[o + 1], uz = corners[o + 5] - corners[o + 2];
        double vx = corners[o + 6] - corners[o], vy = corners[o + 7] - corners[o + 1], vz = corners[o + 8] - corners[o + 2];
        double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        return ny * ny > WALKABLE * WALKABLE * (nx * nx + ny * ny + nz * nz);
    }

    /** How far the box goes along an axis, at most {@code distance}. What it is already in does not hold it. */
    public double sweep(int axis, double[] box, double distance) {
        if (Math.abs(distance) < 1e-7) {
            return 0;
        }
        for (int t = 0; t < count; t++) {
            int size = cut(t, box, axis);
            if (size == 0) {
                continue;
            }
            double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                low = Math.min(low, a[i * 3 + axis]);
                high = Math.max(high, a[i * 3 + axis]);
            }
            if (distance > 0) {
                double room = low - box[axis + 3];
                if (room >= -CONTACT) {
                    distance = Math.min(distance, Math.max(0, room));
                }
            } else {
                double room = high - box[axis];
                if (room <= CONTACT || axis == 1 && room <= SUNK && walkable(t)) {
                    distance = Math.max(distance, Math.min(0, room));
                }
            }
        }
        return distance;
    }

    /** Whether a surface goes through the box. */
    public boolean touches(double[] box) {
        for (int t = 0; t < count; t++) {
            if (cut(t, box, -1) > 0) {
                return true;
            }
        }
        return false;
    }

    /** The highest place of the box one can walk on, or NaN. */
    public double ground(double[] box) {
        double best = Double.NaN;
        for (int t = 0; t < count; t++) {
            if (walkable(t)) {
                int size = cut(t, box, -1);
                for (int i = 0; i < size; i++) {
                    if (!(a[i * 3 + 1] <= best)) {
                        best = a[i * 3 + 1];
                    }
                }
            }
        }
        return best;
    }

    /** How far along a segment its first triangle is, from 0 to 1, or infinity; the normal of that one goes in {@code normal}. */
    public double ray(double[] from, double[] to, boolean wallsOnly, double[] normal) {
        double best = Double.POSITIVE_INFINITY;
        double dx = to[0] - from[0], dy = to[1] - from[1], dz = to[2] - from[2];
        for (int t = 0; t < count; t++) {
            if (wallsOnly && walkable(t)) {
                continue;
            }
            int o = t * 9;
            double ux = corners[o + 3] - corners[o], uy = corners[o + 4] - corners[o + 1], uz = corners[o + 5] - corners[o + 2];
            double vx = corners[o + 6] - corners[o], vy = corners[o + 7] - corners[o + 1], vz = corners[o + 8] - corners[o + 2];
            double px = dy * vz - dz * vy, py = dz * vx - dx * vz, pz = dx * vy - dy * vx;
            double determinant = ux * px + uy * py + uz * pz;
            if (Math.abs(determinant) < 1e-12) {
                continue;
            }
            double sx = from[0] - corners[o], sy = from[1] - corners[o + 1], sz = from[2] - corners[o + 2];
            double a = (sx * px + sy * py + sz * pz) / determinant;
            double qx = sy * uz - sz * uy, qy = sz * ux - sx * uz, qz = sx * uy - sy * ux;
            double b = (dx * qx + dy * qy + dz * qz) / determinant;
            double along = (vx * qx + vy * qy + vz * qz) / determinant;
            if (a < -1e-9 || b < -1e-9 || a + b > 1 + 1e-9 || along < 0 || along > 1 || along >= best) {
                continue;
            }
            best = along;
            double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            double length = Math.sqrt(nx * nx + ny * ny + nz * nz) * (nx * dx + ny * dy + nz * dz > 0 ? -1 : 1); // toward where it comes from
            normal[0] = nx / length;
            normal[1] = ny / length;
            normal[2] = nz / length;
        }
        return best;
    }

    /** What a block-sized place is for a mob that walks. */
    public enum Cell {FREE, GROUND, BLOCKED}

    /**
     * Looks at the middle of the place, where a mob stands. The triangles must be those near {@code x..x+1}, {@code y..y+1},
     * {@code z..z+1}. A mob narrower than the block may go through a part of it: it is free if the mob fits somewhere in it.
     */
    Cell cell(int x, int y, int z, double width) {
        double[] middle = {x + 0.45, y - 0.005, z + 0.45, x + 0.55, y + 1.005, z + 0.55};
        double highest = Double.NEGATIVE_INFINITY;
        boolean top = false;
        for (int t = 0; t < count; t++) {
            if (!walkable(t)) {
                continue;
            }
            int size = cut(t, middle, -1);
            double high = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < size; i++) {
                high = Math.max(high, a[i * 3 + 1]);
            }
            if (size > 0 && high > highest) {
                highest = high;
                top = up(t);
            }
        }
        double height = highest - y;
        boolean ground = false;
        if (highest > Double.NEGATIVE_INFINITY) {
            if (top ? height >= 0.5 : height < 0.9) {
                return Cell.BLOCKED;
            }
            ground = top;
        }
        double half = Math.clamp(width / 2, 0.12, 0.3), low = y + (ground ? Math.min(0.9, height + 0.6) : 0.2);
        double[] places = {0.5, half + 0.02, 1 - half - 0.02};
        for (double px : places) {
            for (double pz : places) {
                double[] body = {x + px - half, low, z + pz - half, x + px + half, y + 0.95, z + pz + half};
                boolean free = true;
                for (int t = 0; t < count && free; t++) {
                    free = walkable(t) || cut(t, body, -1) == 0;
                }
                if (free) {
                    return ground ? Cell.GROUND : Cell.FREE;
                }
            }
        }
        return Cell.BLOCKED;
    }

    /** The outside is above. */
    private boolean up(int triangle) {
        int o = triangle * 9;
        return (corners[o + 5] - corners[o + 2]) * (corners[o + 6] - corners[o]) - (corners[o + 3] - corners[o]) * (corners[o + 8] - corners[o + 2]) > 0;
    }
}
