package blendermine.core.physics;

/** A convex solid where it is in the world. */
final class Posed {
    final Hull hull;
    final double[] corners, normals, middle = new double[3], box = new double[6];
    /** Of the hull, in its own axes. */
    private final double[] center = new double[3];

    Posed(Hull hull) {
        this.hull = hull;
        for (int i = 0; i < hull.corners.length; i++) {
            center[i % 3] += hull.corners[i] * 3 / hull.corners.length;
        }
        corners = new double[hull.corners.length];
        normals = new double[hull.normals.length];
    }

    /** One that is in the world already, and stays there. */
    static Posed still(Hull hull) {
        return new Posed(hull, hull.corners, hull.normals);
    }

    private Posed(Hull hull, double[] corners, double[] normals) {
        this.hull = hull;
        this.corners = corners;
        this.normals = normals;
        for (int k = 0; k < 3; k++) {
            box[k] = 1e30;
            box[k + 3] = -1e30;
        }
        for (int i = 0; i < corners.length; i++) {
            middle[i % 3] += corners[i] * 3 / corners.length;
            box[i % 3] = Math.min(box[i % 3], corners[i]);
            box[i % 3 + 3] = Math.max(box[i % 3 + 3], corners[i]);
        }
    }

    void place(double[] r, double[] at) {
        for (int k = 0; k < 3; k++) {
            middle[k] = at[k] + r[k * 3] * center[0] + r[k * 3 + 1] * center[1] + r[k * 3 + 2] * center[2];
            box[k] = 1e30;
            box[k + 3] = -1e30;
        }
        for (int i = 0; i < corners.length; i += 3) {
            double x = hull.corners[i], y = hull.corners[i + 1], z = hull.corners[i + 2];
            for (int k = 0; k < 3; k++) {
                double v = r[k * 3] * x + r[k * 3 + 1] * y + r[k * 3 + 2] * z + at[k];
                corners[i + k] = v;
                box[k] = Math.min(box[k], v);
                box[k + 3] = Math.max(box[k + 3], v);
            }
        }
        for (int i = 0; i < normals.length; i += 3) {
            double x = hull.normals[i], y = hull.normals[i + 1], z = hull.normals[i + 2];
            for (int k = 0; k < 3; k++) {
                normals[i + k] = r[k * 3] * x + r[k * 3 + 1] * y + r[k * 3 + 2] * z;
            }
        }
    }

    /** How far it goes along a direction, at least. */
    double least(double nx, double ny, double nz) {
        double best = 1e30;
        for (int i = 0; i < corners.length; i += 3) {
            best = Math.min(best, corners[i] * nx + corners[i + 1] * ny + corners[i + 2] * nz);
        }
        return best;
    }
}
