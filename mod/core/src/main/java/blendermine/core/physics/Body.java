package blendermine.core.physics;

import java.util.Arrays;
import java.util.List;

/** Something that falls, rolls and is pushed. Its axes are those of the world where it started; its origin is its middle. */
public final class Body {
    public final String name;
    /** Its convex parts; none for a ball. */
    final List<Hull> hulls;
    final double radius, reach, volume;
    public final double mass;
    final double inverseMass;
    /** Of the inertia, in its own axes, inverted: 9 numbers. */
    private final double[] inverseInertia;
    final double friction, bounce, linearDamping, angularDamping;
    /** Groups of Blender: they touch each other if they have one in common. */
    final int groups;

    /** Where its middle is, how it turned (x, y, z, w), and its speeds, in blocks and radians per second. */
    public final double[] at = new double[3], turn = {0, 0, 0, 1}, speed = new double[3], spin = new double[3];
    /** Where it started: the place is that of its middle. */
    public final double[] home = new double[3];

    // of this step
    final double[] rotation = new double[9], inertia = new double[9], box = new double[6];
    final Posed[] parts;
    /** How far around it something of it looks for the ground: the wheels of a vehicle. */
    double feels;
    /** Ticks it has been still for. */
    int still;
    public boolean asleep;
    /** How fast what it lies on goes (x, z, and its turn), if it lies on something; how much that has just changed; steps since it touched it. */
    double[] ride = new double[3], jolt;
    int touched;
    /** It lies on something that moves by itself: what ("scene|object"), if it is known. */
    boolean aboard;
    String carrier;
    int island;
    /** Of one that holds water: from 0 to 1, how much air it keeps under the water (in cubic blocks), and where its water is. */
    double full, hollow;
    double[] water;
    /** The strongest blow of this tick, in newton seconds. */
    public double blow;
    boolean moved = true;
    /** A piece of something broken: explosions throw some far, and others less. */
    boolean shard;
    /** What it lies on: blocks and meshes around, found once per tick, and the box they were looked for in. */
    Surroundings around;
    double[] aroundBox;
    /** Of what was around it when it fell asleep. */
    long checked;

    /** It has not left the box. */
    boolean aroundHolds() {
        for (int k = 0; k < 3; k++) {
            if (box[k] < aroundBox[k] + 0.05 || box[k + 3] > aroundBox[k + 3] - 0.05) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param hull     in the axes of the world, around {@code (x, y, z)}: any origin will do, it is moved to its middle
     * @param radius   of a ball, whose hull is null
     */
    public Body(String name, Hull hull, double radius, double mass, double x, double y, double z, double friction, double bounce, double linearDamping,
                double angularDamping, int groups) {
        this(name, hull == null ? List.of() : List.of(hull), radius, mass, x, y, z, friction, bounce, linearDamping, angularDamping, groups);
    }

    /** @param hulls its parts, that hold together: what has a hollow is made of several */
    public Body(String name, List<Hull> hulls, double radius, double mass, double x, double y, double z, double friction, double bounce, double linearDamping,
                double angularDamping, int groups) {
        this.name = name;
        this.mass = Math.max(mass, 1e-3);
        this.friction = Math.clamp(friction, 0, 4);
        this.bounce = Math.clamp(bounce, 0, 1);
        this.linearDamping = Math.max(0, linearDamping);
        this.angularDamping = Math.max(0, angularDamping);
        this.groups = groups;
        inverseMass = 1 / this.mass;
        this.radius = radius;
        double[] inertia = new double[9];
        if (hulls.isEmpty()) {
            this.hulls = List.of();
            reach = radius;
            volume = 4 / 3.0 * Math.PI * radius * radius * radius;
            inertia[0] = inertia[4] = inertia[8] = 0.4 * this.mass * radius * radius;
            home[0] = x;
            home[1] = y;
            home[2] = z;
        } else {
            double[] solid = together(hulls);
            volume = solid[0];
            this.hulls = hulls.stream().map(hull -> hull.moved(-solid[1], -solid[2], -solid[3])).toList();
            home[0] = x + solid[1];
            home[1] = y + solid[2];
            home[2] = z + solid[3];
            double most = 0;
            for (Hull hull : this.hulls) {
                double[] c = hull.corners;
                for (int i = 0; i < c.length; i += 3) {
                    most = Math.max(most, c[i] * c[i] + c[i + 1] * c[i + 1] + c[i + 2] * c[i + 2]);
                }
            }
            reach = Math.sqrt(most);
            double least = most * 0.02; // a needle would spin without end
            inertia[0] = Math.max(solid[4], least) * this.mass;
            inertia[4] = Math.max(solid[5], least) * this.mass;
            inertia[8] = Math.max(solid[6], least) * this.mass;
            inertia[1] = inertia[3] = solid[7] * this.mass;
            inertia[2] = inertia[6] = solid[8] * this.mass;
            inertia[5] = inertia[7] = solid[9] * this.mass;
        }
        double[] inverse = invert(inertia);
        inverseInertia = inverse != null ? inverse : new double[] {1 / inertia[0], 0, 0, 0, 1 / inertia[4], 0, 0, 0, 1 / inertia[8]};
        parts = this.hulls.stream().map(Posed::new).toArray(Posed[]::new);
        reset();
    }

    /** As {@link Hull#solid}, of all of them. */
    private static double[] together(List<Hull> hulls) {
        if (hulls.size() == 1) {
            return hulls.getFirst().solid();
        }
        double[] out = new double[10];
        List<double[]> all = hulls.stream().map(Hull::solid).toList();
        for (double[] one : all) {
            out[0] += one[0];
            for (int k = 1; k < 4; k++) {
                out[k] += one[k] * one[0];
            }
        }
        for (int k = 1; k < 4; k++) {
            out[k] /= out[0];
        }
        for (double[] one : all) {
            double part = one[0] / out[0], x = one[1] - out[1], y = one[2] - out[2], z = one[3] - out[3];
            out[4] += part * (one[4] + y * y + z * z);
            out[5] += part * (one[5] + x * x + z * z);
            out[6] += part * (one[6] + x * x + y * y);
            out[7] += part * (one[7] - x * y);
            out[8] += part * (one[8] - x * z);
            out[9] += part * (one[9] - y * z);
        }
        return out;
    }

    public void reset() {
        System.arraycopy(home, 0, at, 0, 3);
        Arrays.fill(turn, 0);
        turn[3] = 1;
        Arrays.fill(speed, 0);
        Arrays.fill(spin, 0);
        wake();
        moved = true;
        place();
    }

    public void wake() {
        asleep = false;
        still = 0;
    }

    static double[] invert(double[] m) {
        double a = m[4] * m[8] - m[5] * m[7], b = m[5] * m[6] - m[3] * m[8], c = m[3] * m[7] - m[4] * m[6], d = m[0] * a + m[1] * b + m[2] * c;
        if (!(Math.abs(d) > 1e-300)) {
            return null;
        }
        return new double[] {a / d, (m[2] * m[7] - m[1] * m[8]) / d, (m[1] * m[5] - m[2] * m[4]) / d, b / d, (m[0] * m[8] - m[2] * m[6]) / d,
                (m[2] * m[3] - m[0] * m[5]) / d, c / d, (m[1] * m[6] - m[0] * m[7]) / d, (m[0] * m[4] - m[1] * m[3]) / d};
    }

    static void matrix(double[] q, double[] out) {
        double x = q[0], y = q[1], z = q[2], w = q[3];
        out[0] = 1 - 2 * (y * y + z * z);
        out[1] = 2 * (x * y - z * w);
        out[2] = 2 * (x * z + y * w);
        out[3] = 2 * (x * y + z * w);
        out[4] = 1 - 2 * (x * x + z * z);
        out[5] = 2 * (y * z - x * w);
        out[6] = 2 * (x * z - y * w);
        out[7] = 2 * (y * z + x * w);
        out[8] = 1 - 2 * (x * x + y * y);
    }

    /** After it moved. */
    void place() {
        matrix(turn, rotation);
        double[] r = rotation, i = inverseInertia;
        for (int row = 0; row < 3; row++) {
            double a = r[row * 3] * i[0] + r[row * 3 + 1] * i[3] + r[row * 3 + 2] * i[6], b = r[row * 3] * i[1] + r[row * 3 + 1] * i[4] + r[row * 3 + 2] * i[7],
                    c = r[row * 3] * i[2] + r[row * 3 + 1] * i[5] + r[row * 3 + 2] * i[8];
            for (int k = 0; k < 3; k++) {
                inertia[row * 3 + k] = a * r[k * 3] + b * r[k * 3 + 1] + c * r[k * 3 + 2];
            }
        }
        if (parts.length > 0) {
            for (Posed part : parts) {
                part.place(rotation, at);
            }
            for (int k = 0; k < 3; k++) {
                box[k] = 1e30;
                box[k + 3] = -1e30;
                for (Posed part : parts) {
                    box[k] = Math.min(box[k], part.box[k]);
                    box[k + 3] = Math.max(box[k + 3], part.box[k + 3]);
                }
            }
        } else {
            for (int k = 0; k < 3; k++) {
                box[k] = at[k] - radius;
                box[k + 3] = at[k] + radius;
            }
        }
    }

    void push(double x, double y, double z, double rx, double ry, double rz, double sign) {
        speed[0] += x * inverseMass * sign;
        speed[1] += y * inverseMass * sign;
        speed[2] += z * inverseMass * sign;
        double tx = (ry * z - rz * y) * sign, ty = (rz * x - rx * z) * sign, tz = (rx * y - ry * x) * sign;
        spin[0] += inertia[0] * tx + inertia[1] * ty + inertia[2] * tz;
        spin[1] += inertia[3] * tx + inertia[4] * ty + inertia[5] * tz;
        spin[2] += inertia[6] * tx + inertia[7] * ty + inertia[8] * tz;
    }

    /** A blow somewhere in the world, in newton seconds. */
    public void hit(double px, double py, double pz, double x, double y, double z) {
        wake();
        push(x, y, z, px - at[0], py - at[1], pz - at[2], 1);
    }

    /** One over the mass that a push along (nx, ny, nz) at r feels. */
    double effective(double rx, double ry, double rz, double nx, double ny, double nz) {
        double tx = ry * nz - rz * ny, ty = rz * nx - rx * nz, tz = rx * ny - ry * nx;
        return inverseMass + tx * (inertia[0] * tx + inertia[1] * ty + inertia[2] * tz) + ty * (inertia[3] * tx + inertia[4] * ty + inertia[5] * tz)
                + tz * (inertia[6] * tx + inertia[7] * ty + inertia[8] * tz);
    }

    void integrate(double h) {
        for (int k = 0; k < 3; k++) {
            at[k] += speed[k] * h;
        }
        double x = turn[0], y = turn[1], z = turn[2], w = turn[3], a = spin[0] * h / 2, b = spin[1] * h / 2, c = spin[2] * h / 2;
        turn[0] += a * w + b * z - c * y;
        turn[1] += b * w + c * x - a * z;
        turn[2] += c * w + a * y - b * x;
        turn[3] += -a * x - b * y - c * z;
        double length = Math.sqrt(turn[0] * turn[0] + turn[1] * turn[1] + turn[2] * turn[2] + turn[3] * turn[3]);
        for (int k = 0; k < 4; k++) {
            turn[k] /= length;
        }
    }

    /** Where a place of the world, that was on it at the start, is now. */
    public double[] carried(double x, double y, double z) {
        double[] r = rotation;
        x -= home[0];
        y -= home[1];
        z -= home[2];
        return new double[] {r[0] * x + r[1] * y + r[2] * z + at[0], r[3] * x + r[4] * y + r[5] * z + at[1], r[6] * x + r[7] * y + r[8] * z + at[2]};
    }

    /** The box around it: x0, y0, z0, x1, y1, z1. */
    public double[] bounds() {
        return box.clone();
    }
}
