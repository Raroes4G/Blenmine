package blendermine.core.portal;

import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The opening of a portal: a rectangle of the world, with a front. The same on both sides, from the mesh of the object: its largest
 * flat face.
 *
 * @param at     its middle
 * @param right  as seen by who stands in front of it, of length 1; then {@code up}, and {@code front}, towards who looks
 * @param wide   half of its width; {@code high}, of its height, in blocks
 */
public record Gate(double[] at, double[] right, double[] up, double[] front, double wide, double high) {

    /** The flat face of a mesh, in the axes of the object. */
    public record Face(double[] at, double[] up, double[] front, double wide, double high) {}

    /** The largest flat face, or null without any. */
    public static Face face(SceneModel.Mesh mesh, float[] rest) {
        ByteBuffer data = mesh.data();
        List<double[]> planes = new ArrayList<>(); // normal, offset, area
        for (int i = 0; i + 2 < mesh.corners(); i += 3) {
            double[] n = normal(data, i);
            double area = length(n);
            if (!(area > 1e-12)) {
                continue;
            }
            for (int k = 0; k < 3; k++) {
                n[k] /= area;
            }
            double offset = dot(n, point(data, i));
            double[] same = null;
            for (double[] one : planes) {
                same = same == null && one[0] * n[0] + one[1] * n[1] + one[2] * n[2] > 0.999 && Math.abs(one[3] - offset) < 0.02 ? one : same;
            }
            if (same == null) {
                if (planes.size() > 256) {
                    return null;
                }
                planes.add(new double[] {n[0], n[1], n[2], offset, area});
            } else {
                same[4] += area;
            }
        }
        double[] best = null;
        for (double[] one : planes) {
            best = best == null || one[4] > best[4] * 1.001 ? one : best;
        }
        if (best == null) {
            return null;
        }
        double[] front = {best[0], best[1], best[2]};
        // up is the side of the object that points the most to the sky, as Blender has it
        double[] up = null;
        double highest = -1;
        for (int axis = 0; axis < 3; axis++) {
            for (int sign = 1; sign >= -1; sign -= 2) {
                double[] a = new double[3];
                a[axis] = sign;
                double along = dot(a, front);
                for (int k = 0; k < 3; k++) {
                    a[k] -= front[k] * along;
                }
                double l = length(a);
                if (l < 0.3) {
                    continue;
                }
                for (int k = 0; k < 3; k++) {
                    a[k] /= l;
                }
                // of a hole in the ground, up is where Y goes
                double sky = rest[8] * a[0] + rest[9] * a[1] + rest[10] * a[2] + 1e-3 * (rest[4] * a[0] + rest[5] * a[1] + rest[6] * a[2]);
                if (sky > highest + 1e-6) {
                    highest = sky;
                    up = a;
                }
            }
        }
        if (up == null) {
            return null;
        }
        double[] right = cross(up, front);
        double lowR = 1e30, highR = -1e30, lowU = 1e30, highU = -1e30;
        for (int i = 0; i + 2 < mesh.corners(); i += 3) {
            double[] n = normal(data, i);
            double area = length(n);
            if (!(area > 1e-12) || dot(n, front) / area < 0.999 || Math.abs(dot(front, point(data, i)) - best[3]) > 0.02) {
                continue;
            }
            for (int c = 0; c < 3; c++) {
                double[] p = point(data, i + c);
                lowR = Math.min(lowR, dot(p, right));
                highR = Math.max(highR, dot(p, right));
                lowU = Math.min(lowU, dot(p, up));
                highU = Math.max(highU, dot(p, up));
            }
        }
        double[] at = new double[3];
        for (int k = 0; k < 3; k++) {
            at[k] = right[k] * (lowR + highR) / 2 + up[k] * (lowU + highU) / 2 + front[k] * best[3];
        }
        return new Face(at, up, front, (highR - lowR) / 2, (highU - lowU) / 2);
    }

    /** Where it is in the world: {@code blender} is the matrix of the object, row by row. Null if it is flattened. */
    public static Gate of(Face face, SceneEntry entry, float[] blender) {
        if (blender[15] == 0) {
            return null;
        }
        float[] m = SceneModel.toMinecraft(blender);
        double angle = Math.toRadians(-entry.yaw()), cos = Math.cos(angle) * entry.scale(), sin = Math.sin(angle) * entry.scale();
        double[] w = new double[12];
        for (int k = 0; k < 4; k++) {
            w[k] = cos * m[k] + sin * m[8 + k];
            w[4 + k] = entry.scale() * m[4 + k];
            w[8 + k] = -sin * m[k] + cos * m[8 + k];
        }
        w[3] += entry.x();
        w[7] += entry.y();
        w[11] += entry.z();
        double[] right = turned(w, cross(face.up, face.front)), up = turned(w, face.up);
        double wide = length(right), high = length(up);
        if (!(wide > 1e-6 && high > 1e-6)) {
            return null;
        }
        unit(right);
        unit(up);
        double along = dot(right, up);
        for (int k = 0; k < 3; k++) {
            up[k] -= right[k] * along;
        }
        unit(up);
        double[] front = cross(right, up), asked = turned(w, face.front), at = new double[3];
        if (dot(front, asked) < 0) { // a mirrored object
            for (int k = 0; k < 3; k++) {
                front[k] = -front[k];
                right[k] = -right[k];
            }
        }
        for (int k = 0; k < 3; k++) {
            at[k] = w[k * 4] * face.at[0] + w[k * 4 + 1] * face.at[1] + w[k * 4 + 2] * face.at[2] + w[k * 4 + 3];
        }
        return new Gate(at, right, up, front, face.wide * wide, face.high * high);
    }

    /** A place chosen by its coordinates: standing on it, facing this way (degrees of Minecraft). */
    public static Gate standing(double x, double y, double z, double yaw, double wide, double high) {
        double a = Math.toRadians(yaw);
        double[] front = {-Math.sin(a), 0, Math.cos(a)}, up = {0, 1, 0};
        return new Gate(new double[] {x, y + high, z}, cross(up, front), up, front, wide, high);
    }

    /** How far in front of it a place is; below 0 behind. */
    public double before(double x, double y, double z) {
        return (x - at[0]) * front[0] + (y - at[1]) * front[1] + (z - at[2]) * front[2];
    }

    /** Whether what goes from one place to the other goes through the opening: 1 from the front, -1 from the back, 0 not. */
    public int crossed(double[] from, double[] to, double margin) {
        double a = before(from[0], from[1], from[2]), b = before(to[0], to[1], to[2]);
        if (a > 0 == b > 0 || Math.abs(a - b) < 1e-9) {
            return 0;
        }
        double t = a / (a - b), r = 0, u = 0;
        for (int k = 0; k < 3; k++) {
            double p = from[k] + (to[k] - from[k]) * t - at[k];
            r += p * right[k];
            u += p * up[k];
        }
        return Math.abs(r) > wide + margin || Math.abs(u) > high + margin ? 0 : a > 0 ? 1 : -1;
    }

    /** From a place near this one to the same place near the other: who enters by the front comes out by the front of the other. */
    public double[] through(Gate exit, double[] p) {
        double[] v = turn(exit, new double[] {p[0] - at[0], p[1] - at[1], p[2] - at[2]});
        return new double[] {exit.at[0] + v[0], exit.at[1] + v[1], exit.at[2] + v[2]};
    }

    /** A direction. */
    public double[] turn(Gate exit, double[] v) {
        double r = -dot(v, right), u = dot(v, up), f = -dot(v, front);
        double[] out = new double[3];
        for (int k = 0; k < 3; k++) {
            out[k] = exit.right[k] * r + exit.up[k] * u + exit.front[k] * f;
        }
        return out;
    }

    public JsonArray toJson() {
        JsonArray out = new JsonArray();
        for (double[] v : new double[][] {at, up, front, {wide, high}}) {
            for (double one : v) {
                out.add(Math.round(one * 1e5) / 1e5);
            }
        }
        return out;
    }

    public static Gate of(JsonArray json) {
        double[] v = new double[11];
        for (int i = 0; i < 11; i++) {
            v[i] = json.get(i).getAsDouble();
        }
        double[] up = {v[3], v[4], v[5]}, front = {v[6], v[7], v[8]};
        unit(up);
        unit(front);
        return new Gate(new double[] {v[0], v[1], v[2]}, cross(up, front), up, front, v[9], v[10]);
    }

    // ----------------------------------------------------------------

    private static double[] point(ByteBuffer data, int corner) {
        int o = corner * SceneModel.CORNER;
        return new double[] {data.getFloat(o), data.getFloat(o + 4), data.getFloat(o + 8)};
    }

    /** As long as the area of the triangle, twice. */
    private static double[] normal(ByteBuffer data, int first) {
        double[] a = point(data, first), b = point(data, first + 1), c = point(data, first + 2);
        return cross(new double[] {b[0] - a[0], b[1] - a[1], b[2] - a[2]}, new double[] {c[0] - a[0], c[1] - a[1], c[2] - a[2]});
    }

    private static double[] turned(double[] m, double[] v) {
        return new double[] {m[0] * v[0] + m[1] * v[1] + m[2] * v[2], m[4] * v[0] + m[5] * v[1] + m[6] * v[2], m[8] * v[0] + m[9] * v[1] + m[10] * v[2]};
    }

    static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    static double length(double[] v) {
        return Math.sqrt(dot(v, v));
    }

    private static void unit(double[] v) {
        double l = Math.max(1e-12, length(v));
        for (int k = 0; k < 3; k++) {
            v[k] /= l;
        }
    }

    static double[] cross(double[] a, double[] b) {
        return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
}
