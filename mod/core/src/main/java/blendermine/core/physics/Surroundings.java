package blendermine.core.physics;

import java.util.ArrayList;
import java.util.List;

/** What does not move around a body: boxes (blocks), triangles (meshes), and the boxes of creatures, that push. */
public final class Surroundings {
    record Wall(Posed solid, double x0, double y0, double z0, double x1, double y1, double z1, double friction, double bounce) {}

    /** A creature, that goes at (vx, vy, vz) blocks per second and pushes with that much force. */
    record Pusher(Posed solid, double x0, double y0, double z0, double x1, double y1, double z1, double vx, double vy, double vz, double force) {}

    /** @param side 1: only its outside is solid when it is part of a closed mesh; the side the body is on decides */
    record Face(Posed solid, double[] before, String owner) {}

    final List<Wall> walls = new ArrayList<>();
    final List<Face> faces = new ArrayList<>();
    final List<Pusher> pushers = new ArrayList<>();
    /** Changes when they do. */
    long mark;

    // boxes that are next to each other, before they are put together
    private final List<double[]> boxes = new ArrayList<>();

    /** A block, or a part of one. Those that touch are put together: nothing trips on the line between two blocks. */
    public void box(double x0, double y0, double z0, double x1, double y1, double z1, double friction, double bounce) {
        boxes.add(new double[] {x0, y0, z0, x1, y1, z1, friction, bounce});
    }

    public void triangle(double[] corners) {
        triangle(corners, null, null);
    }

    /**
     * @param before from where a place of it is now to where it was a tick before (3 rows of 4), or null if it does not move
     * @param owner  what it belongs to, or null
     */
    public void triangle(double[] corners, double[] before, String owner) {
        Hull hull = Hull.triangle(corners);
        if (hull != null) {
            faces.add(new Face(Posed.still(hull), before, owner));
            for (double c : corners) {
                mark = mark * 31 + Double.doubleToLongBits(c);
            }
        }
    }

    public void creature(double x0, double y0, double z0, double x1, double y1, double z1, double vx, double vy, double vz, double force) {
        pushers.add(new Pusher(Posed.still(Hull.box(x0, y0, z0, x1, y1, z1)), x0, y0, z0, x1, y1, z1, vx, vy, vz, force));
    }

    void done() {
        for (int axis : new int[] {0, 2, 1}) {
            merge(axis);
        }
        for (double[] b : boxes) {
            walls.add(new Wall(Posed.still(Hull.box(b[0], b[1], b[2], b[3], b[4], b[5])), b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7]));
            for (double c : b) {
                mark = mark * 31 + Double.doubleToLongBits(c);
            }
        }
        boxes.clear();
    }

    private void merge(int axis) {
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        boxes.sort((a, b) -> {
            for (int k : new int[] {u, v, u + 3, v + 3, axis}) {
                int c = Double.compare(a[k], b[k]);
                if (c != 0) {
                    return c;
                }
            }
            return 0;
        });
        for (int i = 0; i + 1 < boxes.size(); ) {
            double[] a = boxes.get(i), b = boxes.get(i + 1);
            if (a[u] == b[u] && a[v] == b[v] && a[u + 3] == b[u + 3] && a[v + 3] == b[v + 3] && Math.abs(a[axis + 3] - b[axis]) < 1e-6 && a[6] == b[6] && a[7] == b[7]) {
                a[axis + 3] = b[axis + 3];
                boxes.remove(i + 1);
            } else {
                i++;
            }
        }
    }
}
