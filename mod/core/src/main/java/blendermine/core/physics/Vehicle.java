package blendermine.core.physics;

import java.util.List;

/**
 * A body with wheels, that someone drives: each wheel is a ray to the ground, with a spring, and a tyre that holds as long as it is
 * not asked for too much; then it slides. Or a plane: its wings hold it once it is fast enough, and it turns where one looks.
 */
public final class Vehicle {
    /**
     * @param at     its middle, from the middle of the body at the start, in the axes of the world
     * @param radius in blocks
     */
    public record Wheel(double[] at, double radius, boolean steers, boolean drives) {}

    /**
     * What Blender says of it.
     *
     * @param speed  the fastest, in blocks per second
     * @param power  how fast it gets there: blocks per second, each second
     * @param grip   how well its tyres hold: 1 on a road, less to drift
     * @param travel how far the wheels go up and down, in blocks
     * @param steer  the most the wheels turn, in radians
     */
    public record Settings(boolean plane, double speed, double power, double grip, double travel, double steer) {}

    /** What the driver does: -1 to 1 each; where they look, in radians, as Minecraft counts (yaw to the west of south, pitch down). */
    public static final class Driver {
        public double ahead, side, yaw, pitch;
        public boolean brake, boost, there;
    }

    final Body body;
    private final Settings settings;
    private final List<Wheel> wheels;
    /** Its front and its right side, at the start. */
    private final double[] front, right;
    public final Driver driver = new Driver();
    boolean driven;
    /** Of each wheel: how far it is up from its place in Blender, how much it is turned to the side, how much it rolled. */
    public final double[] up, turn, rolled;
    private final double[] rolls, compressed;
    private double steering, throttle, upside;
    private boolean other;
    /** Wheels on the ground, and how much those slide: for the dust, the noise, the tests. */
    public int grounded;
    public double slides;

    /** @param front where it looks at the start, flat */
    public Vehicle(Body body, Settings settings, List<Wheel> wheels, double[] front) {
        this.body = body;
        this.settings = settings;
        this.wheels = wheels;
        this.front = front;
        right = new double[] {-front[2], 0, front[0]};
        up = new double[wheels.size()];
        turn = new double[wheels.size()];
        rolled = new double[wheels.size()];
        rolls = new double[wheels.size()];
        compressed = new double[wheels.size()];
    }

    double reach() {
        double most = 0;
        for (Wheel wheel : wheels) {
            most = Math.max(most, wheel.radius + settings.travel * 2);
        }
        return most;
    }

    private double[] turned(double[] v) {
        double[] r = body.rotation;
        return new double[] {r[0] * v[0] + r[1] * v[1] + r[2] * v[2], r[3] * v[0] + r[4] * v[1] + r[5] * v[2], r[6] * v[0] + r[7] * v[1] + r[8] * v[2]};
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

    private double[] speedAt(double[] r) {
        double[] s = body.speed, w = body.spin;
        return new double[] {s[0] + w[1] * r[2] - w[2] * r[1], s[1] + w[2] * r[0] - w[0] * r[2], s[2] + w[0] * r[1] - w[1] * r[0]};
    }

    /** Before the contacts are solved: what the ground and the air do to it during this step. */
    void step(double h, double gravity) {
        driven = driver.there && (driver.ahead != 0 || driver.side != 0 || driver.brake || settings.plane);
        double[] ahead = turned(front), side = turned(right), over = turned(new double[] {0, 1, 0});
        double fast = dot(body.speed, ahead);
        // the faster, the less the wheels turn
        double wanted = driver.there ? driver.side * settings.steer / (1 + Math.max(0, Math.abs(fast) - 6) * 0.05) : 0;
        steering += Math.clamp(wanted - steering, -3.2 * h, 3.2 * h);
        int count = wheels.size();
        double mass = body.mass / Math.max(1, count), sag = settings.travel * 0.45, stiff = mass * gravity / Math.max(sag, 0.02), damp = 2 * 0.55 * Math.sqrt(stiff * mass);
        grounded = 0;
        slides = 0;
        int driving = 0;
        for (Wheel wheel : wheels) {
            driving += wheel.drives ? 1 : 0;
        }
        other = !other; // the first wheel must not always be the same one, or it would pull to a side
        for (int n = 0; n < count; n++) {
            int i = other ? n : count - 1 - n;
            Wheel wheel = wheels.get(i);
            double[] at = turned(wheel.at);
            // from the highest it goes, straight down
            double[] from = {body.at[0] + at[0] + over[0] * settings.travel, body.at[1] + at[1] + over[1] * settings.travel, body.at[2] + at[2] + over[2] * settings.travel};
            double[] normal = new double[3];
            double far = ground(from, over, settings.travel * 2 + wheel.radius, normal), low = settings.travel * 2, went = Math.min(far - wheel.radius, low);
            turn[i] = wheel.steers ? steering : 0;
            double ease = Math.min(1, h * 25);
            if (far >= low + wheel.radius || normal[1] < 0.2 && dot(normal, over) < 0.3) { // in the air: it hangs, and goes on turning
                up[i] += (settings.travel - low - up[i]) * ease;
                rolls[i] *= 1 - 0.3 * h;
                if (wheel.drives && driver.there && driver.ahead != 0) {
                    rolls[i] += (Math.signum(driver.ahead) * settings.speed / wheel.radius - rolls[i]) * Math.min(1, 2 * h);
                }
                rolled[i] += rolls[i] * h;
                compressed[i] = 0;
                continue;
            }
            grounded++;
            up[i] += (settings.travel - Math.max(went, 0) - up[i]) * ease;
            double[] r = {from[0] - over[0] * far - body.at[0], from[1] - over[1] * far - body.at[1], from[2] - over[2] * far - body.at[2]}, v = speedAt(r);
            // the spring: at its place in Blender, it holds its share of the weight
            double squeeze = low - went - (settings.travel - sag), load = Math.max(0, stiff * squeeze - damp * dot(v, normal));
            if (went < 0) {
                load += stiff * -went * 6; // to the end of its spring
            }
            load = Math.min(load, body.mass * gravity * 6);
            body.push(normal[0] * load * h, normal[1] * load * h, normal[2] * load * h, r[0], r[1], r[2], 1);
            // the tyre
            double c = Math.cos(turn[i]), s = Math.sin(turn[i]);
            double[] way = {ahead[0] * c + side[0] * s, ahead[1] * c + side[1] * s, ahead[2] * c + side[2] * s};
            double off = dot(way, normal);
            way = unit(new double[] {way[0] - normal[0] * off, way[1] - normal[1] * off, way[2] - normal[2] * off});
            double[] across = cross(way, normal);
            v = speedAt(r);
            double along = dot(v, way), slip = dot(v, across), holds = settings.grip * load * h;
            boolean back = wheel.at[0] * front[0] + wheel.at[2] * front[2] < 0;
            if (driver.there && driver.brake && back) {
                holds *= 0.35; // the hand brake: the back slides
            }
            // tyres act a little higher than the ground: it leans, and does not roll over
            double[] high = {r[0] + over[0] * -dot(r, over) * 0.75, r[1] + over[1] * -dot(r, over) * 0.75, r[2] + over[2] * -dot(r, over) * 0.75};
            double sideways = -slip / Math.max(body.effective(high[0], high[1], high[2], across[0], across[1], across[2]), 1e-12) / Math.max(1, count) * 1.6, drive = 0;
            double top = settings.speed * (driver.boost ? 1.25 : 1);
            if (driver.there && driver.ahead != 0 && !settings.plane) {
                boolean same = along * driver.ahead > -0.5;
                double most = driver.ahead > 0 ? top : top * 0.4;
                if (!same) {
                    drive = driver.ahead * body.mass / count * 14 * h; // the brake
                } else if (wheel.drives && Math.abs(along) < most) {
                    drive = driver.ahead * body.mass / Math.max(1, driving) * settings.power * h * (1 - Math.pow(Math.abs(along) / most, 3));
                }
            } else {
                drive = -Math.signum(along) * Math.min(Math.abs(along) * body.mass / count, body.mass / count * (driver.there ? settings.plane ? 0.3 : 2 : 9) * h);
            }
            if (driver.there && driver.brake) {
                drive = -Math.signum(along) * Math.min(Math.abs(along) * body.mass / count, body.mass / count * (back ? 9 : 3) * h);
            }
            double asked = Math.hypot(sideways, drive);
            if (asked > holds) {
                slides = Math.max(slides, Math.min(1, (asked - holds) / Math.max(asked, 1e-9)) * Math.min(1, Math.abs(slip) / 2));
                sideways *= holds / asked;
                drive *= holds / asked;
            }
            body.push(across[0] * sideways + way[0] * drive, across[1] * sideways + way[1] * drive, across[2] * sideways + way[2] * drive, high[0], high[1], high[2], 1);
            rolls[i] = driver.there && driver.brake && back ? 0 : along / wheel.radius;
            rolled[i] += rolls[i] * h;
        }
        // the air
        double drag = settings.plane ? 0.05 : 0.02;
        for (int k = 0; k < 3; k++) {
            body.speed[k] *= 1 - drag * h * Math.min(3, Math.abs(fast) / 10);
        }
        if (settings.plane) {
            fly(h, gravity, ahead, over, side);
        } else if (driver.there && over[1] < 0.35 && Math.sqrt(dot(body.speed, body.speed)) < 1.5) {
            upside += h; // on its back: it is put on its wheels again
            if (upside > 1) {
                righted(over, h, 7);
                body.speed[1] += gravity * h * 1.2;
            }
        } else {
            upside = 0;
        }
    }

    private void righted(double[] over, double h, double much) {
        double[] axis = cross(over, new double[] {0, 1, 0});
        if (dot(axis, axis) < 1e-4 && over[1] < 0) {
            axis = turned(front);
        }
        for (int k = 0; k < 3; k++) {
            body.spin[k] += (unit(axis)[k] * 2.5 - body.spin[k]) * Math.min(1, much * h);
        }
    }

    private void fly(double h, double gravity, double[] ahead, double[] over, double[] side) {
        double fast = dot(body.speed, ahead), stall = settings.speed * 0.4;
        throttle = driver.there ? Math.clamp(throttle + driver.ahead * 0.7 * h, 0, 1) : Math.max(0, throttle - 0.4 * h);
        double thrust = throttle * settings.power * (driver.boost ? 1.4 : 1) * Math.max(0, 1 - fast / (settings.speed * (driver.boost ? 1.3 : 1)));
        for (int k = 0; k < 3; k++) {
            body.speed[k] += ahead[k] * thrust * h;
        }
        double carried = Math.clamp(fast / Math.max(stall, 1), 0, 1);
        carried *= carried;
        // the wings: they hold it up, and it goes where it points
        double lift = gravity * Math.min(1, carried) * h;
        body.speed[1] += lift * Math.max(0, 0.35 + 0.65 * over[1]);
        double slipSide = dot(body.speed, side), slipUp = dot(body.speed, over), hold = Math.min(1, carried * 2.2 * h);
        for (int k = 0; k < 3; k++) {
            body.speed[k] -= side[k] * slipSide * hold + over[k] * slipUp * hold;
        }
        if (ahead[1] < 0 || carried > 0.5) { // down a slope it is faster, up it is slower
            for (int k = 0; k < 3; k++) {
                body.speed[k] -= ahead[k] * ahead[1] * gravity * 0.5 * h;
            }
        }
        if (!driver.there) {
            return;
        }
        // it turns to where one looks, and leans in its turns
        double cp = Math.cos(driver.pitch);
        double[] look = {-Math.sin(driver.yaw) * cp, -Math.sin(driver.pitch), Math.cos(driver.yaw) * cp};
        if (grounded > 0 && carried < 0.8) {
            look[1] = Math.max(0, Math.min(look[1], 0.35)) * carried;
            look = unit(look);
        }
        double agile = grounded > 0 && carried < 0.3 ? Math.min(1, Math.abs(fast) / 4) * 0.6 : Math.max(carried, 0.15);
        double[] to = cross(ahead, look);
        double turning = Math.clamp(dot(look, side), -1, 1), bank = grounded > 0 ? 0 : Math.clamp(turning * 1.4 + driver.side * 0.6, -1.1, 1.1);
        double[] level = unit(cross(side, ahead)), flat = unit(new double[] {-ahead[2], 0, ahead[0]}), upright = unit(cross(flat, ahead));
        double[] wantedUp = {upright[0] * Math.cos(bank) + flat[0] * Math.sin(bank), upright[1] * Math.cos(bank) + flat[1] * Math.sin(bank), upright[2] * Math.cos(bank) + flat[2] * Math.sin(bank)};
        double roll = dot(cross(level, wantedUp), ahead);
        double[] spin = new double[3];
        for (int k = 0; k < 3; k++) {
            spin[k] = (to[k] - ahead[k] * dot(to, ahead)) * 2.4 * agile + ahead[k] * roll * 3 * (grounded > 0 ? 0 : 1);
        }
        double follow = Math.min(1, 6 * agile * h);
        for (int k = 0; k < 3; k++) {
            body.spin[k] += (spin[k] - body.spin[k]) * follow;
        }
    }

    /** How far the ground is, down from a place; {@code most} if it is farther. */
    private double ground(double[] from, double[] over, double most, double[] normal) {
        double best = most;
        normal[1] = 1;
        if (body.around == null) {
            return best;
        }
        double[] d = {-over[0], -over[1], -over[2]};
        for (Surroundings.Wall wall : body.around.walls) {
            double[] low = {wall.x0(), wall.y0(), wall.z0()}, high = {wall.x1(), wall.y1(), wall.z1()};
            double in = -1e30, out = 1e30;
            int axis = -1;
            for (int k = 0; k < 3 && in <= out; k++) {
                if (Math.abs(d[k]) < 1e-9) {
                    if (from[k] < low[k] || from[k] > high[k]) {
                        in = 1e30;
                    }
                    continue;
                }
                double a = (low[k] - from[k]) / d[k], b = (high[k] - from[k]) / d[k];
                if (Math.min(a, b) > in) {
                    in = Math.min(a, b);
                    axis = k;
                }
                out = Math.min(out, Math.max(a, b));
            }
            if (in <= out && in >= 0 && in < best && axis >= 0) {
                best = in;
                normal[0] = normal[1] = normal[2] = 0;
                normal[axis] = -Math.signum(d[axis]);
            }
        }
        for (Surroundings.Face face : body.around.faces) {
            double[] t = face.solid().corners, n = face.solid().normals;
            double along = d[0] * n[0] + d[1] * n[1] + d[2] * n[2];
            if (Math.abs(along) < 1e-6) {
                continue;
            }
            double at = ((t[0] - from[0]) * n[0] + (t[1] - from[1]) * n[1] + (t[2] - from[2]) * n[2]) / along;
            if (at < 0 || at >= best) {
                continue;
            }
            double[] p = {from[0] + d[0] * at, from[1] + d[1] * at, from[2] + d[2] * at};
            boolean inside = true;
            for (int k = 0; k < 9 && inside; k += 3) {
                int j = (k + 3) % 9;
                double[] e = {t[j] - t[k], t[j + 1] - t[k + 1], t[j + 2] - t[k + 2]}, q = {p[0] - t[k], p[1] - t[k + 1], p[2] - t[k + 2]};
                inside = dot(cross(e, q), new double[] {n[0], n[1], n[2]}) >= -1e-9;
            }
            if (inside) {
                best = at;
                double sign = along < 0 ? 1 : -1;
                normal[0] = n[0] * sign;
                normal[1] = n[1] * sign;
                normal[2] = n[2] * sign;
            }
        }
        return best;
    }
}
