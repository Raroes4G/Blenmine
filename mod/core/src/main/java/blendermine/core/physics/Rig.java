package blendermine.core.physics;

/**
 * What holds two bodies together along and around three axes, each free, held between two limits, pulled by a spring or driven by a
 * motor: sliders, pistons, springs, motors, hinges with stops, and the generic constraints of Blender. It is solved with the
 * contacts, one direction after the other.
 */
public final class Rig {
    /**
     * What happens along (0, 1, 2) or around (3, 4, 5) an axis, in blocks or radians.
     *
     * @param low       the least it may move; more than {@code high} when it is free
     * @param stiffness of its spring, or 0; {@code damping} in the same way
     * @param motor     how fast it is driven, or NaN; with {@code most} newton seconds at each step of Blender (1/60 s) at most
     */
    public record Way(double low, double high, double stiffness, double damping, double motor, double most) {
        public static final Way FREE = new Way(1, -1, 0, 0, Double.NaN, 0), HELD = new Way(0, 0, 0, 0, Double.NaN, 0);
    }

    private static final class Row {
        final double[] axis = new double[3];
        boolean turns, used;
        double least, most, wanted, soft, mass, push;
    }

    /** The first may be null: held by the world. The second moves on it. */
    final Body a, b;
    final Way[] ways;
    final double breaks;
    final int bond;
    private final double[] onA, onB, axesA, axesB, ra = new double[3], rb = new double[3];
    /** For each way: what holds it, its other limit, its spring, its motor. */
    private final Row[] rows = new Row[24];
    private boolean active;
    private int shift;

    /** @param axes the three directions of the constraint, one after the other, as it stands at the start */
    Rig(Body a, Body b, double[] onA, double[] onB, double[] axes, Way[] ways, double breaks, int bond) {
        this.a = a;
        this.b = b;
        this.onA = onA;
        this.onB = onB;
        this.axesA = axes;
        this.axesB = axes;
        this.ways = ways;
        this.breaks = breaks;
        this.bond = bond;
        // the angle of the middle one cannot go past a quarter of a turn: it is the one that moves the least
        double least = 1e30;
        for (int s = 0; s < 3; s++) {
            Way way = ways[3 + (s + 1) % 3];
            double wide = way.low > way.high ? 100 : Math.max(Math.abs(way.low), Math.abs(way.high)) + (way.high - way.low);
            if (wide < least) {
                least = wide;
                shift = s;
            }
        }
        for (int i = 0; i < rows.length; i++) {
            rows[i] = new Row();
        }
    }

    boolean drives() {
        for (Way way : ways) {
            if (!Double.isNaN(way.motor) && way.motor != 0) {
                return true;
            }
        }
        return false;
    }

    private static double[] turned(Body body, double[] v, int o) {
        if (body == null) {
            return new double[] {v[o], v[o + 1], v[o + 2]};
        }
        double[] r = body.rotation;
        return new double[] {r[0] * v[o] + r[1] * v[o + 1] + r[2] * v[o + 2], r[3] * v[o] + r[4] * v[o + 1] + r[5] * v[o + 2], r[6] * v[o] + r[7] * v[o + 1] + r[8] * v[o + 2]};
    }

    private static double dot(double[] u, double[] v) {
        return u[0] * v[0] + u[1] * v[1] + u[2] * v[2];
    }

    private static double[] cross(double[] u, double[] v) {
        return new double[] {u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
    }

    private static double[] unit(double[] v) {
        double l = Math.sqrt(dot(v, v));
        return l < 1e-9 ? v : new double[] {v[0] / l, v[1] / l, v[2] / l};
    }

    /** How far it moved along and turned around each axis since the start. */
    double[] state() {
        double[][] u = {turned(a, axesA, 0), turned(a, axesA, 3), turned(a, axesA, 6)}, v = {turned(b, axesB, 0), turned(b, axesB, 3), turned(b, axesB, 6)};
        double[] pa = a == null ? onA : turned(a, onA, 0), pb = turned(b, onB, 0), d = new double[3], out = new double[6];
        for (int k = 0; k < 3; k++) {
            d[k] = b.at[k] + pb[k] - (a == null ? 0 : a.at[k]) - pa[k];
        }
        for (int k = 0; k < 3; k++) {
            out[k] = dot(d, u[k]);
        }
        // the turn of the second in the axes of the first, as angles around X, Y, Z
        int x = shift, y = (shift + 1) % 3, z = (shift + 2) % 3;
        out[3 + y] = Math.asin(Math.clamp(dot(u[x], v[z]), -1, 1));
        out[3 + x] = Math.atan2(-dot(u[y], v[z]), dot(u[z], v[z]));
        out[3 + z] = Math.atan2(-dot(u[x], v[y]), dot(u[x], v[x]));
        return out;
    }

    /** @param h how long a step is */
    void prepare(double h) {
        active = !(b.asleep && (a == null || a.asleep));
        if (!active) {
            return;
        }
        if (b.asleep) {
            b.wake();
        }
        if (a != null && a.asleep) {
            a.wake();
        }
        double[] state = state(), pa = a == null ? onA : turned(a, onA, 0), pb = turned(b, onB, 0);
        double[] x = turned(b, axesB, shift * 3), z = turned(a, axesA, (shift + 2) % 3 * 3), y = unit(cross(z, x));
        double[][] around = new double[3][];
        around[shift] = unit(cross(y, z));
        around[(shift + 1) % 3] = y;
        around[(shift + 2) % 3] = unit(cross(x, y));
        for (int k = 0; k < 3; k++) {
            rb[k] = pb[k];
            // the first is pushed where the second is, so that nothing turns by itself
            ra[k] = a == null ? 0 : b.at[k] + pb[k] - a.at[k];
        }
        for (int i = 0; i < 6; i++) {
            Way way = ways[i];
            double[] axis = i < 3 ? turned(a, axesA, i * 3) : around[i - 3];
            for (int k = 0; k < 4; k++) {
                Row row = rows[i * 4 + k];
                System.arraycopy(axis, 0, row.axis, 0, 3);
                row.turns = i >= 3;
                row.used = false;
                row.soft = 0;
            }
            Row held = rows[i * 4], other = rows[i * 4 + 1], spring = rows[i * 4 + 2], motor = rows[i * 4 + 3];
            double at = state[i], far = i < 3 ? 8 : 12;
            if (way.low <= way.high) {
                if (way.high - way.low < 1e-6) {
                    held.used = true;
                    held.least = -1e30;
                    held.most = 1e30;
                    held.wanted = Math.clamp((way.low - at) * 0.25 / h, -far, far);
                } else {
                    // it may go as far as its limit in this step, and no farther
                    held.used = at - way.low < 0.5;
                    held.least = 0;
                    held.most = 1e30;
                    held.wanted = at > way.low ? (way.low - at) / h : Math.min((way.low - at) * 0.25 / h, far);
                    other.used = way.high - at < 0.5;
                    other.least = -1e30;
                    other.most = 0;
                    other.wanted = at < way.high ? (way.high - at) / h : Math.max((way.high - at) * 0.25 / h, -far);
                }
            }
            if (way.stiffness > 0) {
                double k = way.stiffness, c = way.damping;
                spring.used = true;
                spring.least = -1e30;
                spring.most = 1e30;
                spring.soft = 1 / (h * (c + h * k));
                spring.wanted = -at * h * k * spring.soft;
            }
            if (!Double.isNaN(way.motor)) {
                motor.used = true;
                motor.most = way.most;
                motor.least = -way.most;
                motor.wanted = way.motor;
            }
            for (int k = 0; k < 4; k++) {
                Row row = rows[i * 4 + k];
                if (!row.used) {
                    row.push = 0;
                    continue;
                }
                double inverse = effective(b, rb, row) + (a == null ? 0 : effective(a, ra, row));
                row.mass = 1 / Math.max(inverse + row.soft, 1e-12);
                apply(row, row.push);
            }
        }
    }

    private static double effective(Body body, double[] r, Row row) {
        double[] n = row.axis;
        if (!row.turns) {
            return body.effective(r[0], r[1], r[2], n[0], n[1], n[2]);
        }
        double[] i = body.inertia;
        return n[0] * (i[0] * n[0] + i[1] * n[1] + i[2] * n[2]) + n[1] * (i[3] * n[0] + i[4] * n[1] + i[5] * n[2]) + n[2] * (i[6] * n[0] + i[7] * n[1] + i[8] * n[2]);
    }

    private void apply(Row row, double push) {
        apply(b, rb, row, push);
        if (a != null) {
            apply(a, ra, row, -push);
        }
    }

    private static void apply(Body body, double[] r, Row row, double push) {
        double x = row.axis[0] * push, y = row.axis[1] * push, z = row.axis[2] * push;
        if (!row.turns) {
            body.push(x, y, z, r[0], r[1], r[2], 1);
            return;
        }
        double[] i = body.inertia;
        body.spin[0] += i[0] * x + i[1] * y + i[2] * z;
        body.spin[1] += i[3] * x + i[4] * y + i[5] * z;
        body.spin[2] += i[6] * x + i[7] * y + i[8] * z;
    }

    private static double speed(Body body, double[] r, Row row) {
        double[] n = row.axis, s = body.speed, w = body.spin;
        if (row.turns) {
            return dot(n, w);
        }
        return n[0] * (s[0] + w[1] * r[2] - w[2] * r[1]) + n[1] * (s[1] + w[2] * r[0] - w[0] * r[2]) + n[2] * (s[2] + w[0] * r[1] - w[1] * r[0]);
    }

    /** @param pull what is out of its place comes back; otherwise only its speed is stopped */
    void solve(boolean pull) {
        if (!active) {
            return;
        }
        for (Row row : rows) {
            if (!row.used) {
                continue;
            }
            double wanted = pull || row.soft > 0 || row.least == -row.most || Math.signum(row.wanted) == (row.least == 0 ? -1 : 1) ? row.wanted : 0;
            double now = speed(b, rb, row) - (a == null ? 0 : speed(a, ra, row));
            double push = Math.clamp(row.push + (wanted - now - row.soft * row.push) * row.mass, row.least, row.most), d = push - row.push;
            row.push = push;
            apply(row, d);
        }
    }

    /** With what force it holds. */
    double force(double h) {
        double sum = 0;
        for (int i = 0; i < rows.length; i++) {
            if (active && rows[i].used && !rows[i].turns && i % 4 < 2) {
                sum += rows[i].push * rows[i].push;
            }
        }
        return Math.sqrt(sum) / h;
    }
}
