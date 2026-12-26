package blendermine.core.physics;

import java.util.ArrayList;
import java.util.List;

/** The physics of the objects, without Blender nor Minecraft: gradlew :core:physicsProbe */
public final class PhysicsProbe {
    private static int failures;

    private static void check(String what, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.println((ok ? "ok     " : "FAILED ") + what);
    }

    /** Flat blocks up to y = 0, one by one; and more. */
    private static final class Ground implements Dynamics.World {
        final List<double[]> triangles = new ArrayList<>();
        final List<double[]> blocks = new ArrayList<>();
        final List<double[][]> moving = new ArrayList<>();
        double water = Double.NaN;
        double hole = 1e9; // no ground beyond this x
        double[] pusher;

        @Override
        public void around(double[] box, Surroundings into) {
            for (int x = (int) Math.floor(box[0]); x <= Math.floor(box[3]); x++) {
                for (int z = (int) Math.floor(box[2]); z <= Math.floor(box[5]); z++) {
                    for (int y = (int) Math.floor(box[1]); y <= Math.min(-1, Math.floor(box[4])); y++) {
                        if (x < hole && y >= (Double.isNaN(water) ? -4 : -20)) {
                            into.box(x, y, z, x + 1, y + 1, z + 1, 0.7, 0);
                        }
                    }
                }
            }
            for (double[] b : blocks) {
                if (b[0] <= box[3] && b[3] >= box[0] && b[1] <= box[4] && b[4] >= box[1] && b[2] <= box[5] && b[5] >= box[2]) {
                    into.box(b[0], b[1], b[2], b[3], b[4], b[5], 0.7, 0);
                }
            }
            triangles.forEach(into::triangle);
            moving.forEach(one -> into.triangle(one[0], one[1], null));
            if (pusher != null) {
                into.creature(pusher[0] - 0.3, 0.15, pusher[1] - 0.3, pusher[0] + 0.3, 1.8, pusher[1] + 0.3, pusher[2], 0, 0, 1500);
            }
        }

        @Override
        public double water(double x, double y, double z, double[] flow) {
            flow[0] = flow[1] = flow[2] = 0;
            return y < water ? water : Double.NaN;
        }
    }

    private static Body cube(String name, double x, double y, double z, double half, double mass) {
        return new Body(name, Hull.box(-half, -half, -half, half, half, half), 0, mass, x, y, z, 0.5, 0, 0.04, 0.1, 1);
    }

    private static void run(Dynamics d, Dynamics.World world, int ticks) {
        for (int i = 0; i < ticks; i++) {
            d.tick(world);
        }
    }

    /** How far from level the sides of a cube are, in degrees. */
    private static double tilt(Body b) {
        double most = 0;
        for (int k = 0; k < 3; k++) {
            most = Math.max(most, Math.abs(b.rotation[3 + k]));
        }
        return Math.toDegrees(Math.acos(Math.min(1, most)));
    }

    private interface Path {
        /** x, y, z of its middle and its turn, after so many seconds. */
        double[] at(double t);
    }

    /** A crate on it, one and a half block from its middle, stays where it is on it. */
    private static void platform(String what, Path path, int ticks) {
        Ground ground = new Ground();
        Dynamics d = new Dynamics();
        double[] start = path.at(0);
        Body crate = cube("crate", start[0] + 1.5, start[1] + 0.5, start[2], 0.4, 20);
        d.add(crate);
        Body above = cube("above", start[0] + 1.5, start[1] + 1.2, start[2], 0.3, 10);
        d.add(above);
        double worst = 0, high = 0;
        for (int tick = 1; tick <= ticks; tick++) {
            double[] was = path.at((tick - 1) / 20.0), is = path.at(tick / 20.0);
            double turn = is[3] - was[3], c = Math.cos(turn), s = Math.sin(turn);
            // from where a place is now to where it was
            double[] before = {c, 0, -s, was[0] - c * is[0] + s * is[2], 0, 1, 0, was[1] - is[1], s, 0, c, was[2] - s * is[0] - c * is[2]};
            boolean moves = turn != 0 || is[0] != was[0] || is[1] != was[1];
            ground.moving.clear();
            double x0 = is[0] - 3, x1 = is[0] + 3, z0 = is[2] - 3, z1 = is[2] + 3, y = is[1];
            ground.moving.add(new double[][] {{x0, y, z0, x0, y, z1, x1, y, z1}, moves ? before : null});
            ground.moving.add(new double[][] {{x0, y, z0, x1, y, z1, x1, y, z0}, moves ? before : null});
            if (moves) {
                d.wakeNear(new double[] {x0, y, z0, x1, y, z1}, 0.1);
            }
            d.tick(ground);
            if (tick > 10) {
                double cos = Math.cos(is[3]), sin = Math.sin(is[3]);
                worst = Math.max(worst, Math.hypot(crate.at[0] - (is[0] + 1.5 * cos), crate.at[2] - (is[2] - 1.5 * sin)));
                worst = Math.max(worst, Math.hypot(above.at[0] - (is[0] + 1.5 * cos), above.at[2] - (is[2] - 1.5 * sin)));
                high = Math.max(high, Math.max(Math.abs(crate.at[1] - y - 0.4), Math.abs(above.at[1] - y - 1.1)));
            }
        }
        check(what + String.format(java.util.Locale.ROOT, " takes a crate along: %.3f beside, %.3f over", worst, high), worst < 0.15 && high < 0.06);
    }

    /** A bowl with a side of 5 centimetres: half a ball, or a barrel. */
    private static double[] bowl(int around, int rings, double radius, double thick) {
        List<double[]> quads = new ArrayList<>();
        for (int side = 0; side < 2; side++) {
            double r = side == 0 ? radius : radius - thick;
            for (int j = 0; j < rings; j++) {
                for (int i = 0; i < around; i++) {
                    double[][] p = new double[4][];
                    for (int k = 0; k < 4; k++) {
                        double tilt = Math.PI / 2 * (j + (k >> 1)) / rings, a = 2 * Math.PI * (i + (k == 1 || k == 2 ? 1 : 0)) / around;
                        p[k] = new double[] {r * Math.sin(tilt) * Math.cos(a), radius - r * Math.cos(tilt), r * Math.sin(tilt) * Math.sin(a)};
                    }
                    int[] order = side == 0 ? new int[] {0, 1, 2, 0, 2, 3} : new int[] {0, 2, 1, 0, 3, 2};
                    for (int k : order) {
                        quads.add(p[k]);
                    }
                }
            }
        }
        for (int i = 0; i < around; i++) { // its edge
            double a = 2 * Math.PI * i / around, b = 2 * Math.PI * (i + 1) / around, in = radius - thick;
            double[] p = {radius * Math.cos(a), radius, radius * Math.sin(a)}, q = {radius * Math.cos(b), radius, radius * Math.sin(b)}, u = {in * Math.cos(a), radius, in * Math.sin(a)},
                    v = {in * Math.cos(b), radius, in * Math.sin(b)};
            quads.addAll(List.of(p, u, v, p, v, q));
        }
        double[] out = new double[quads.size() * 3];
        for (int i = 0; i < quads.size(); i++) {
            System.arraycopy(quads.get(i), 0, out, i * 3, 3);
        }
        return out;
    }

    private static void hollows() {
        double[] cube = new double[0];
        long start = System.nanoTime();
        List<double[]> parts = Hollow.split(bowl(24, 6, 1, 0.08), 2);
        System.out.printf("a bowl in %d parts, %.0f ms%n", parts.size(), (System.nanoTime() - start) / 1e6);
        check("a bowl is cut in several parts", parts.size() >= 8 && parts.size() <= 28);
        double[] ball = new double[] {0, 0, 0, 1, 0, 0, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 0, 1};
        check("what has no hollow stays whole", Hollow.split(boxOf(0, 0, 0, 1, 1, 1), 1).size() == 1);
        double kept = parts.stream().mapToDouble(p -> Hull.of(p).solid()[0]).sum();
        System.out.printf("together they are %.2f large, the bowl itself 0.46%n", kept);
        check("they leave its hollow empty", kept < 0.85);
        double[] round = bowl(24, 6, 1, 0.999);
        check("half a ball stays whole", Hollow.split(round, 2).size() <= 2);
        parts = Hollow.split(bowl(24, 6, 1, 0.08), 2);
        List<Hull> hulls = parts.stream().map(Hull::of).toList();
        Dynamics d = new Dynamics();
        Ground ground = new Ground();
        Body bowl = new Body("bowl", hulls, 0, 20, 0, 0.4, 0, 0.6, 0, 0.04, 0.1, 1);
        d.add(bowl);
        List<Body> balls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Body one = new Body("in" + i, (Hull) null, 0.17, 1, 0.25 * Math.cos(i * 2), 2 + i * 0.5, 0.25 * Math.sin(i * 2), 0.5, 0, 0.04, 0.1, 1);
            balls.add(one);
            d.add(one);
        }
        run(d, ground, 160);
        double lowest = 9, farthest = 0;
        for (Body one : balls) {
            lowest = Math.min(lowest, one.at[1] - bowl.box[1]);
            farthest = Math.max(farthest, Math.hypot(one.at[0] - bowl.at[0], one.at[2] - bowl.at[2]));
        }
        System.out.printf("balls in the bowl: the lowest at %.2f over its foot, the farthest at %.2f from its middle; tilt %.1f, box %.2f to %.2f%n", lowest, farthest, tilt(bowl), bowl.box[1], bowl.box[4]);
        check("the balls stay in the bowl", lowest > 0.15 && farthest < 0.85 && bowl.box[1] > -0.05);
        check("and it rocks on its round foot, no more", tilt(bowl) < 35);
        bowl.hit(bowl.at[0], bowl.at[1] + 0.2, bowl.at[2], 60, 0, 0);
        run(d, ground, 10);
        check("it takes them along", balls.stream().allMatch(one -> Math.hypot(one.at[0] - bowl.at[0], one.at[2] - bowl.at[2]) < 1) && bowl.at[0] > 0.2);
    }

    private static double[] boxOf(double x0, double y0, double z0, double x1, double y1, double z1) {
        Hull box = Hull.box(x0, y0, z0, x1, y1, z1);
        List<Double> out = new ArrayList<>();
        for (int[] face : box.faces) {
            for (int i = 1; i + 1 < face.length; i++) {
                for (int c : new int[] {face[0], face[i], face[i + 1]}) {
                    for (int k = 0; k < 3; k++) {
                        out.add(box.corners[c * 3 + k]);
                    }
                }
            }
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static final double[] AXES = {1, 0, 0, 0, 1, 0, 0, 0, 1};

    private static Rig.Way[] ways(Object... changes) {
        Rig.Way[] ways = new Rig.Way[6];
        java.util.Arrays.fill(ways, Rig.Way.HELD);
        for (int i = 0; i < changes.length; i += 2) {
            ways[(Integer) changes[i]] = (Rig.Way) changes[i + 1];
        }
        return ways;
    }

    private static void rigs() {
        // a slider along X, between two stops, pushed
        Dynamics d = new Dynamics();
        Ground ground = new Ground();
        Body slider = cube("slider", 0, 5, 0, 0.4, 10);
        d.add(slider);
        d.rig(null, slider, new double[] {0, 5, 0}, AXES, ways(0, new Rig.Way(-1, 2, 0, 0, Double.NaN, 0)), 1e30, true);
        slider.speed[0] = 4;
        double off = 0, far = 0;
        for (int i = 0; i < 80; i++) {
            d.tick(ground);
            off = Math.max(off, Math.abs(slider.at[1] - 5) + Math.abs(slider.at[2]) + Math.toRadians(tilt(slider)));
            far = Math.max(far, slider.at[0]);
        }
        System.out.printf("slider: as far as %.2f (2), off by %.3f%n", far, off);
        check("a slider goes along its axis, to its stop, and holds", far > 1.9 && far < 2.1 && off < 0.05);
        // a weight on a spring
        d = new Dynamics();
        Body weight = cube("weight", 0, 5, 0, 0.3, 4);
        d.add(weight);
        d.rig(null, weight, new double[] {0, 5, 0}, AXES, ways(1, new Rig.Way(1, -1, 100, 6, Double.NaN, 0)), 1e30, true);
        double low = 9;
        for (int i = 0; i < 200; i++) {
            d.tick(ground);
            low = Math.min(low, weight.at[1]);
        }
        System.out.printf("weight on a spring: down to %.2f, at rest %.3f (4.608)%n", low, weight.at[1]);
        check("a spring stretches as it has to, and bounces", Math.abs(weight.at[1] - (5 - 4 * 9.81 / 100)) < 0.03 && low < 4.55);
        // a motor turns a wheel on a hinge
        d = new Dynamics();
        Body wheel = cube("wheel", 0, 5, 0, 0.5, 5);
        d.add(wheel);
        d.rig(null, wheel, new double[] {0, 5, 0}, AXES, ways(3, new Rig.Way(1, -1, 0, 0, 3, 5)), 1e30, true);
        run(d, ground, 60);
        System.out.printf("wheel: %.2f radians a second (3), at %.3f%n", wheel.spin[0], wheel.at[1]);
        check("a motor turns it at its speed", Math.abs(wheel.spin[0] - 3) < 0.05 && Math.abs(wheel.at[1] - 5) < 0.02);
        // a door that opens a quarter
        d = new Dynamics();
        Body door = new Body("door", Hull.box(0, -1, -0.05, 1, 1, 0.05), 0, 20, 0, 5, 0, 0.5, 0, 0.04, 0.1, 1);
        d.add(door);
        d.rig(null, door, new double[] {0, 5, 0}, AXES, ways(4, new Rig.Way(0, Math.PI / 2, 0, 0, Double.NaN, 0)), 1e30, true);
        door.hit(1, 5, 0, 0, 0, -60);
        double[] most = new double[2];
        for (int i = 0; i < 80; i++) {
            d.tick(ground);
            double angle = Math.atan2(door.rotation[2], door.rotation[0]);
            most[0] = Math.max(most[0], angle);
            most[1] = Math.min(most[1], angle);
        }
        System.out.printf("door: from %.2f to %.2f (0 to 1.57)%n", most[1], most[0]);
        check("a hinge with stops opens as far as they say", most[0] > 1.4 && most[0] < 1.68 && most[1] > -0.08);
        // two bodies, one hangs from the other by a slider
        d = new Dynamics();
        Body over = cube("over", 0, 5, 0, 0.4, 50), under = cube("under", 0, 4, 0, 0.3, 5);
        d.add(over);
        d.add(under);
        d.rig(null, over, new double[] {0, 5, 0}, AXES, ways(), 1e30, true);
        d.rig(over, under, new double[] {0, 4.5, 0}, AXES, ways(1, new Rig.Way(-1, 0, 0, 0, Double.NaN, 0)), 1e30, true);
        run(d, ground, 60);
        System.out.printf("hanging: %.3f (3), held: %.3f (5)%n", under.at[1], over.at[1]);
        check("one hangs from the other", Math.abs(under.at[1] - 3) < 0.05 && Math.abs(over.at[1] - 5) < 0.03);
        // too weak
        d = new Dynamics();
        Body heavy = cube("heavy", 0, 5, 0, 0.5, 100);
        d.add(heavy);
        d.rig(null, heavy, new double[] {0, 5, 0}, AXES, ways(), 500, true);
        run(d, ground, 60);
        check("and it breaks if it is too weak", heavy.at[1] < 1);
    }

    private static Vehicle car(Dynamics d, boolean plane, double grip) {
        Body body = new Body("car", Hull.box(-0.9, -0.3, -2, 0.9, 0.4, 2), 0, plane ? 400 : 900, 0, 1.1, 0, 0.5, 0, 0.02, 0.1, 1);
        d.add(body);
        List<Vehicle.Wheel> wheels = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            wheels.add(new Vehicle.Wheel(new double[] {i % 2 == 0 ? -0.8 : 0.8, -0.6, i < 2 ? 1.4 : -1.4}, 0.45, i < 2, i >= 2));
        }
        Vehicle vehicle = new Vehicle(body, new Vehicle.Settings(plane, plane ? 30 : 20, 9, grip, 0.3, 0.6), wheels, new double[] {0, 0, 1});
        d.add(vehicle);
        return vehicle;
    }

    private static void vehicles() {
        Ground ground = new Ground();
        ground.hole = 1e9;
        Dynamics d = new Dynamics();
        Vehicle car = car(d, false, 1.1);
        run(d, ground, 60);
        System.out.printf("car at rest: %.3f high (0.95 is its place), tilt %.2f, %d wheels on the ground%n", car.body.at[1], tilt(car.body), car.grounded);
        check("a car stands on its wheels", Math.abs(car.body.at[1] - 1.05) < 0.15 && tilt(car.body) < 1 && car.grounded == 4);
        car.driver.there = true;
        car.driver.ahead = 1;
        car.body.wake();
        run(d, ground, 60);
        double fast = car.body.speed[2];
        System.out.printf("after 3 s: %.1f blocks a second, at %.2f %.1f; wheels rolled %.1f%n", fast, car.body.at[0], car.body.at[2], car.rolled[0]);
        check("it goes ahead", fast > 11 && Math.abs(car.body.at[0]) < 0.3 && car.rolled[0] > 20);
        car.driver.side = 1;
        run(d, ground, 30);
        System.out.printf("turning right: at %.1f %.1f, tilt %.1f%n", car.body.at[0], car.body.at[2], tilt(car.body));
        check("it turns to the right, and does not roll over", car.body.at[0] < -2 && tilt(car.body) < 15);
        car.driver.side = 0;
        car.driver.ahead = -1;
        run(d, ground, 60);
        double back = car.body.speed[0] * car.body.rotation[2] + car.body.speed[2] * car.body.rotation[8];
        check("it brakes, then goes back", back < -1);
        car.driver.ahead = 0;
        run(d, ground, 100);
        check("and stops", Math.sqrt(car.body.speed[0] * car.body.speed[0] + car.body.speed[2] * car.body.speed[2]) < 0.1);
        // the hand brake in a turn
        double[] slides = new double[2];
        for (int i = 0; i < 2; i++) {
            d = new Dynamics();
            Vehicle one = car(d, false, 1.1);
            run(d, ground, 20);
            one.driver.there = true;
            one.driver.ahead = 1;
            one.body.wake();
            run(d, ground, 60);
            one.driver.side = 1;
            one.driver.brake = i == 1;
            for (int t = 0; t < 14; t++) {
                d.tick(ground);
                double[] s = one.body.speed, r = one.body.rotation;
                double side = s[0] * r[0] + s[2] * r[6], v = Math.hypot(s[0], s[2]);
                slides[i] = Math.max(slides[i], Math.toDegrees(Math.asin(Math.min(1, Math.abs(side) / Math.max(v, 1)))));
            }
        }
        System.out.printf("it slides by %.0f degrees, %.0f with the hand brake%n", slides[0], slides[1]);
        check("the hand brake makes it drift", slides[1] > slides[0] + 8);
        // a step of half a block, and a slope of triangles
        d = new Dynamics();
        ground = new Ground();
        ground.blocks.add(new double[] {-10, 0, 12, 10, 0.5, 40});
        Vehicle climbs = car(d, false, 1.1);
        climbs.driver.there = true;
        climbs.driver.ahead = 1;
        run(d, ground, 60);
        System.out.printf("over half a block: at %.1f, %.2f high%n", climbs.body.at[2], climbs.body.at[1]);
        check("it climbs a slab", climbs.body.at[2] > 14 && climbs.body.at[1] > 1.2);
        // a plane
        d = new Dynamics();
        ground = new Ground();
        Vehicle plane = car(d, true, 1);
        plane.driver.there = true;
        plane.driver.ahead = 1;
        plane.driver.pitch = Math.toRadians(-20);
        run(d, ground, 160);
        double high = plane.body.at[1];
        System.out.printf("plane after 8 s: %.1f high, %.1f far, %.1f blocks a second%n", high, plane.body.at[2], plane.body.speed[2]);
        check("a plane takes off", high > 8);
        plane.driver.pitch = 0;
        plane.driver.yaw = Math.PI / 2; // west
        run(d, ground, 120);
        System.out.printf("then %.1f high, going %.1f %.1f %.1f, tilt %.1f%n", plane.body.at[1], plane.body.speed[0], plane.body.speed[1], plane.body.speed[2], tilt(plane.body));
        check("it goes where one looks", plane.body.speed[0] < -12 && Math.abs(plane.body.speed[2]) < 5 && Math.abs(plane.body.at[1] - high) < 25);
    }

    public static void main(String[] args) {
        // shapes
        Hull box = Hull.of(new double[] {0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0, 0, 0, 1, 1, 0, 1, 0, 1, 1, 1, 1, 1, 0.5, 0.5, 0.5, 0.5, 0, 0.5});
        check("a cube has 8 corners in its faces, 6 faces, 12 edges", box.faces.length == 6 && box.edges.length == 48);
        double[] solid = box.solid();
        check("its volume, middle and inertia", Math.abs(solid[0] - 1) < 1e-9 && Math.abs(solid[1] - 0.5) < 1e-9 && Math.abs(solid[4] - 1 / 6.0) < 1e-9);
        double[] round = new double[3 * 2000];
        for (int i = 0; i < 2000; i++) {
            double h = 1 - 2 * (i + 0.5) / 2000, r = Math.sqrt(1 - h * h), a = i * 2.39996;
            round[i * 3] = r * Math.cos(a);
            round[i * 3 + 1] = r * Math.sin(a);
            round[i * 3 + 2] = h;
        }
        long start = System.nanoTime();
        Hull ball = Hull.of(round);
        System.out.printf("a round mesh: %d corners, %d faces, volume %.2f (4.19), %.0f ms%n", ball.size(), ball.faces.length, ball.solid()[0], (System.nanoTime() - start) / 1e6);
        check("a round mesh keeps its shape", ball.solid()[0] > 3.3 && ball.solid()[0] < 4.2);
        Hull flat = Hull.of(new double[] {0, 0, 0, 1, 0, 0, 0, 0, 1, 1, 0, 1});
        check("a plane has a thickness", flat.faces.length == 6);

        // a cube falls, tilted, and lies flat
        Ground ground = new Ground();
        Dynamics d = new Dynamics();
        Body cube = cube("cube", 0.3, 4, 0.2, 0.5, 10);
        cube.turn[0] = 0.3;
        cube.turn[2] = 0.2;
        cube.turn[3] = Math.sqrt(1 - 0.13);
        cube.place();
        d.add(cube);
        run(d, ground, 200);
        System.out.printf("cube at %.3f %.3f %.3f, tilt %.2f, asleep %b%n", cube.at[0], cube.at[1], cube.at[2], tilt(cube), cube.asleep);
        check("a cube lands flat on the blocks, and sleeps", Math.abs(cube.at[1] - 0.5) < 0.02 && tilt(cube) < 1 && cube.asleep);

        // a tower of ten stays up
        d = new Dynamics();
        for (int i = 0; i < 10; i++) {
            d.add(cube("c" + i, 0.5, 0.5 + i * 1.001, 0.5, 0.5, 10));
        }
        run(d, ground, 200);
        Body top = d.bodies().get(9);
        System.out.printf("top of the tower at %.3f %.3f %.3f, asleep %b%n", top.at[0], top.at[1], top.at[2], top.asleep);
        check("a tower of ten cubes stays up", Math.abs(top.at[1] - 9.5) < 0.2 && Math.abs(top.at[0] - 0.5) < 0.1 && top.asleep);
        // the block under it goes
        d.explode(0.5, 0, -1.2, 4);
        run(d, ground, 200);
        check("an explosion knocks it down", top.at[1] < 5);
        check("and nothing is under the ground", d.bodies().stream().allMatch(b -> b.at[1] > 0.3));

        // a ball rolls down a slope of triangles, over their lines
        d = new Dynamics();
        ground = new Ground();
        for (int i = 0; i < 8; i++) {
            double x0 = i, x1 = i + 1, y0 = 4 - i * 0.5, y1 = 4 - (i + 1) * 0.5;
            ground.triangles.add(new double[] {x0, y0, -1, x0, y0, 1, x1, y1, -1});
            ground.triangles.add(new double[] {x1, y1, -1, x0, y0, 1, x1, y1, 1});
        }
        Body rolls = new Body("ball", (Hull) null, 0.4, 5, 0.5, 4.4, 0, 0.5, 0, 0.04, 0.1, 1);
        d.add(rolls);
        double highest = -10, previous = 1e9;
        boolean bumps = false;
        for (int i = 0; i < 40; i++) {
            d.tick(ground);
            bumps |= i > 8 && rolls.at[0] < 7.5 && rolls.at[1] > previous + 0.01;
            previous = rolls.at[1];
        }
        System.out.printf("ball at %.2f %.2f %.2f, speed %.2f, spin %.2f%n", rolls.at[0], rolls.at[1], rolls.at[2], rolls.speed[0], rolls.spin[2]);
        check("a ball rolls down a mesh, without bumps", rolls.at[0] > 4 && !bumps && rolls.spin[2] < -3 && Math.abs(rolls.at[2]) < 0.1);
        d = new Dynamics();
        Body slides = cube("box", 1.5, 3.9, 0, 0.3, 5);
        d.add(slides);
        run(d, ground, 60);
        check("a box with friction 0.5 holds on a slope of 27 degrees", slides.at[0] < 3 && slides.at[1] > 2.5);

        // a bounce
        d = new Dynamics();
        ground = new Ground();
        Body bounces = new Body("bounce", (Hull) null, 0.25, 1, 0, 5.25, 0, 0.5, 0.8, 0, 0, 1);
        d.add(bounces);
        double best = 0;
        boolean fell = false;
        for (int i = 0; i < 60; i++) {
            d.tick(ground);
            fell |= bounces.at[1] < 0.6;
            best = fell && bounces.speed[1] > 0 ? Math.max(best, bounces.at[1]) : best;
        }
        System.out.printf("it comes back at %.2f%n", best);
        check("a ball bounces to 0.64 of its height", best > 2.5 && best < 4.2);

        // a wooden cube on water, one of iron under it
        d = new Dynamics();
        ground = new Ground();
        ground.hole = -1000;
        ground.water = 10;
        Body wood = cube("wood", 0, 11, 0, 0.5, 500), iron = cube("iron", 5, 11, 0, 0.5, 7000);
        d.add(wood);
        d.add(iron);
        run(d, ground, 160);
        System.out.printf("wood %.2f, iron %.2f%n", wood.at[1], iron.at[1]);
        check("wood floats half way in the water, iron sinks", Math.abs(wood.at[1] - 10) < 0.15 && iron.at[1] < 5);

        // a swing, and a hinge that breaks
        d = new Dynamics();
        ground = new Ground();
        Body swing = cube("swing", 2, 8, 0, 0.25, 5);
        d.add(swing);
        d.join(swing, null, List.of(new double[] {0, 8, 0}), Double.POSITIVE_INFINITY, true);
        double left = 0, error = 0;
        for (int i = 0; i < 120; i++) {
            d.tick(ground);
            left = Math.min(left, swing.at[0]);
            double[] p = swing.carried(0, 8, 0);
            error = Math.max(error, Math.abs(Math.hypot(p[0], p[1] - 8)));
        }
        System.out.printf("swing: farthest %.2f, the joint opens by %.3f%n", left, error);
        check("a joint holds: it swings", left < -1.2 && error < 0.08);
        d = new Dynamics();
        Body weak = cube("weak", 2, 8, 0, 0.25, 5);
        d.add(weak);
        d.join(weak, null, List.of(new double[] {2, 8, 0}), 20, true);
        run(d, ground, 40);
        check("one that is too weak breaks", weak.at[1] < 7);

        // a player pushes a crate, not a tank
        for (double mass : new double[] {60, 3000}) {
            d = new Dynamics();
            ground = new Ground();
            Body crate = cube("crate", 1, 0.5, 0, 0.5, mass);
            d.add(crate);
            double px = 0.1;
            for (int i = 0; i < 60; i++) {
                ground.pusher = new double[] {px, 0, 4.3};
                d.tick(ground);
                px = Math.min(px + 4.3 / 20, crate.box[0] - 0.3 + 0.08);
            }
            System.out.printf("pushed for 3 s, %.0f kg: at %.2f%n", mass, crate.at[0]);
            check(mass < 100 ? "a crate is pushed" : "three tons are not", mass < 100 ? crate.at[0] > 6 && crate.at[1] > 0.4 : crate.at[0] < 1.3);
        }

        // what an animation or a script moves takes along what lies on it
        platform("a platform that slides", t -> new double[] {2 * t, 1, 0, 0}, 60);
        platform("one that goes back and forth", t -> new double[] {3 * Math.sin(t), 1, 0, 0}, 160);
        platform("a fast one", t -> new double[] {4 - 4 * Math.cos(Math.PI * Math.min(t % 5, 1.25) / 1.25), 1, 0, 0}, 40);
        platform("a very fast one", t -> new double[] {6 - 6 * Math.cos(Math.PI * t / 1.25), 1, 0, 0}, 80);
        platform("a lift that goes up", t -> new double[] {0, 1 + 2 * t, 0, 0}, 80);
        platform("a lift that goes down", t -> new double[] {0, 12 - 2 * t, 0, 0}, 80);
        platform("a table that turns", t -> new double[] {0, 1, 0, t}, 120);
        platform("one that waits, then goes", t -> new double[] {Math.max(0, t - 3) * 1.5, 1, 0, 0}, 120);

        hollows();
        rigs();
        vehicles();

        // many
        d = new Dynamics();
        ground = new Ground();
        java.util.Random random = new java.util.Random(5);
        for (int i = 0; i < 200; i++) {
            d.add(i % 3 == 0 ? new Body("b" + i, (Hull) null, 0.3, 5, random.nextDouble() * 4, 2 + i * 0.12, random.nextDouble() * 4, 0.5, 0.2, 0.04, 0.1, 1)
                    : i % 3 == 1 ? cube("b" + i, random.nextDouble() * 4, 2 + i * 0.12, random.nextDouble() * 4, 0.3, 5)
                    : new Body("b" + i, ball.moved(0, 0, 0), 0, 5, random.nextDouble() * 4, 2 + i * 0.12, random.nextDouble() * 4, 0.5, 0, 0.04, 0.1, 1));
        }
        long worst = 0;
        start = System.nanoTime();
        int slept = 0;
        for (int i = 0; i < 500; i++) {
            long t = System.nanoTime();
            d.tick(ground);
            worst = i > 40 ? Math.max(worst, System.nanoTime() - t) : 0;
            slept = d.bodies().stream().allMatch(b -> b.asleep) && slept == 0 ? i : slept;
        }
        System.out.printf("200 bodies: %.1f ms a tick, %.0f at worst; asleep %d, all after %d ticks%n", (System.nanoTime() - start) / 1e6 / 500, worst / 1e6,
                d.bodies().stream().filter(b -> b.asleep).count(), slept);
        check("200 bodies in a heap: none lost", d.bodies().stream().allMatch(b -> b.at[1] > 0.1 && Math.abs(b.at[0]) < 60 && Math.abs(b.at[2]) < 60));
        check("in less than 25 ms a tick", (System.nanoTime() - start) / 1e6 / 500 < 25);
        System.out.println(failures == 0 ? "PASSED" : "FAILED (" + failures + ")");
        System.exit(failures == 0 ? 0 : 1);
    }
}
