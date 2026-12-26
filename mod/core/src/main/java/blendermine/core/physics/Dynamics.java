package blendermine.core.physics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bodies that fall, roll and push each other among things that do not move: a step for each tick of the game, in smaller
 * ones. Contacts are held by impulses, found one after the other several times; what is still sleeps, and costs nothing.
 *
 * <p>Everything is in the axes of the world: metres (blocks), seconds, kilograms, Y up.
 */
public final class Dynamics {
    /** The game around the bodies. */
    public interface World {
        /** Adds the blocks, meshes and creatures that touch a box (x0, y0, z0, x1, y1, z1). */
        void around(double[] box, Surroundings into);

        /** The height of the water at a place, or NaN out of it; the way it flows goes in {@code flow}, blocks per second. */
        double water(double x, double y, double z, double[] flow);
    }

    private static final int STEPS = 3, ITERATIONS = 8;
    private static final double TICK = 1 / 20.0, H = TICK / STEPS;
    /** Things sink into each other this much without being pushed out: they do not shake. */
    private static final double SLOP = 0.004;
    /** How fast what is inside something comes out, in blocks per second. */
    private static final double OUT = 3;
    /** Of the spring that pushes things out of each other: a quarter of the steps a second, and well damped. */
    private static final double PULSE = 2 * Math.PI * 0.25 / H, DAMPED = 2 * 10 + H * PULSE, SPRING = PULSE / DAMPED, RELEASE = 1 / (1 + H * PULSE * DAMPED);
    private static final double BOUNCES = 1, FASTEST = 60;
    private static final double SLOW = 0.06, SLOW_TURN = 0.12;
    private static final int SLEEPY = 14;
    private static final double WATER = 1000;

    /** Two bodies, or a body and something still (b is null). */
    private static final class Contact {
        Body a, b;
        double nx, ny, nz, friction, bounce;
        double vx, vy, vz, force; // of a creature: how fast it goes, and the most it pushes in a step; force < 0: no limit
        int count;
        final double[] p = new double[4 * 3], apart = new double[4], mass = new double[4], ux = new double[4], uy = new double[4], push = new double[4], sideX = new double[4],
                sideY = new double[4], before = new double[4];
        final double[] t = new double[6];
        double pushed; // by a creature
        String owner;
        double[] goes, from; // of a surface that moves: how fast each point does, and where it was (see Surroundings.Face); or null
    }

    /** A place that two bodies share: hinges have two of them, glued objects three. */
    private static final class Joint {
        final Body a, b;
        final double[] onA, onB;
        final double breaks;
        final int bond;
        final double[] push = new double[3];
        double[] m;
        final double[] ra = new double[3], rb = new double[3], apart = new double[3];

        Joint(Body a, Body b, double[] onA, double[] onB, double breaks, int bond) {
            this.a = a;
            this.b = b;
            this.onA = onA;
            this.onB = onB;
            this.breaks = breaks;
            this.bond = bond;
        }
    }

    private final List<Body> bodies = new ArrayList<>();
    private final List<Joint> joints = new ArrayList<>();
    private final List<Rig> rigs = new ArrayList<>();
    private final List<Vehicle> vehicles = new ArrayList<>();
    private final java.util.Set<Long> strangers = new java.util.HashSet<>();
    private List<Contact> contacts = new ArrayList<>();
    private final Map<Object, List<Contact>> known = new HashMap<>();
    private final Narrow narrow = new Narrow();
    private double gravity = 9.81;
    private int bonds;

    public void gravity(double down) {
        gravity = down;
    }

    public List<Body> bodies() {
        return bodies;
    }

    public void add(Body body) {
        bodies.add(body);
    }

    public void remove(Body body) {
        for (Joint joint : joints) {
            if (joint.a == body && joint.b != null) {
                joint.b.wake();
            } else if (joint.b == body) {
                joint.a.wake();
            }
        }
        joints.removeIf(joint -> joint.a == body || joint.b == body);
        for (Rig rig : rigs) {
            if (rig.a == body) {
                rig.b.wake();
            } else if (rig.b == body && rig.a != null) {
                rig.a.wake();
            }
        }
        rigs.removeIf(rig -> rig.a == body || rig.b == body);
        vehicles.removeIf(vehicle -> vehicle.body == body);
        bodies.remove(body);
        wakeNear(body.box, 0.1);
    }

    private static double[] own(Body body, double[] world) {
        return new double[] {world[0] - body.home[0], world[1] - body.home[1], world[2] - body.home[2]};
    }

    /**
     * Holds two bodies together at some places of the world, as they stand at the start.
     *
     * @param b      or null: held to the world
     * @param breaks the force that breaks it, in newtons, or infinity
     * @param touch  whether the two may touch each other
     */
    public void join(Body a, Body b, List<double[]> places, double breaks, boolean touch) {
        int bond = ++bonds;
        for (double[] place : places) {
            joints.add(new Joint(a, b, own(a, place), b == null ? place.clone() : own(b, place), breaks, bond));
        }
        if (!touch && b != null) {
            strangers.add(pair(a, b));
        }
    }

    /**
     * Holds the second on the first (or on the world, if that is null), as {@code ways} say for each axis.
     *
     * @param place where, in the world; {@code axes}: three directions, one after the other
     */
    public Rig rig(Body a, Body b, double[] place, double[] axes, Rig.Way[] ways, double breaks, boolean touch) {
        Rig rig = new Rig(a, b, a == null ? place.clone() : own(a, place), own(b, place), axes, ways, breaks, ++bonds);
        rigs.add(rig);
        if (!touch && a != null) {
            strangers.add(pair(a, b));
        }
        return rig;
    }

    public void add(Vehicle vehicle) {
        vehicles.add(vehicle);
        vehicle.body.feels = vehicle.reach();
    }

    private static long pair(Body a, Body b) {
        int x = System.identityHashCode(a), y = System.identityHashCode(b);
        return (long) Math.min(x, y) << 32 | Math.max(x, y) & 0xFFFFFFFFL;
    }

    /** Something changed there: what sleeps nearby looks again. */
    public void wakeNear(double[] box, double margin) {
        for (Body body : bodies) {
            if (body.asleep && overlap(body.box, box, margin)) {
                body.wake();
            }
        }
    }

    private static boolean overlap(double[] a, double[] b, double margin) {
        return a[0] <= b[3] + margin && b[0] <= a[3] + margin && a[1] <= b[4] + margin && b[1] <= a[4] + margin && a[2] <= b[5] + margin && b[2] <= a[5] + margin;
    }

    private final java.util.Random random = new java.util.Random();

    /** Pushes everything away from a place, as an explosion of this strength (TNT is 4). */
    public void explode(double x, double y, double z, double power) {
        double reach = power * 2;
        for (Body body : bodies) {
            double dx = body.at[0] - x, dy = body.at[1] - y, dz = body.at[2] - z, d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d > reach + body.reach) {
                continue;
            }
            double much = 1 - Math.max(0, d - body.reach * 0.5) / (reach + body.reach);
            // small things fly as creatures do, large ones hardly move
            double speed = Math.min(much * power * 4.5 * Math.min(1, Math.pow(400 / body.mass, 0.4)), 40);
            if (speed <= 0.05) {
                continue;
            }
            if (body.shard) {
                speed *= (0.3 + 0.55 * random.nextDouble()) / Math.sqrt(Math.max(much, 0.15)); // light: even from afar, it flies
            }
            d = Math.max(d, 1e-3);
            double m = body.mass * speed, r = body.reach * 0.25;
            double ny = dy / d + 0.35, l = Math.sqrt(dx * dx / d / d + ny * ny + dz * dz / d / d);
            // a little beside its middle: it turns
            body.hit(body.at[0] + r * dz / d, body.at[1] - r * 0.5, body.at[2] - r * dx / d, dx / d / l * m, ny / l * m, dz / d / l * m);
        }
    }

    // ---------------------------------------------------------------- a tick

    /** Bodies that moved during it have {@link #moved(Body)}. */
    public void tick(World world) {
        boolean awake = false;
        for (Body body : bodies) {
            body.moved = false;
            body.blow = 0;
            body.around = null;
            awake |= !body.asleep;
        }
        if (!awake) {
            return;
        }
        for (int step = 0; step < STEPS; step++) {
            late = 1 - (double) step / STEPS;
            step(world);
        }
        sleep();
    }

    /** How much of this tick what moves by itself has still to go: it is met where it will be at its end. */
    private double late;

    public boolean moved(Body body) {
        return body.moved;
    }

    private void step(World world) {
        for (Body body : bodies) {
            if (body.ride != null && !body.asleep && body.touched++ > STEPS) {
                body.ride = null; // it is in the air
                body.aboard = false;
                body.carrier = null;
            }
        }
        for (Body body : bodies) {
            if (!body.asleep) {
                forces(world, body);
            }
        }
        find(world);
        for (Vehicle vehicle : vehicles) {
            if (!vehicle.body.asleep) {
                vehicle.step(H, gravity);
            }
        }
        prepare();
        for (int i = 0; i < ITERATIONS; i++) {
            for (Joint joint : joints) {
                solve(joint, true);
            }
            for (Rig rig : rigs) {
                rig.solve(true);
            }
            for (Contact contact : contacts) {
                solve(contact, true);
            }
        }
        for (Body body : bodies) {
            if (!body.asleep) {
                double fast = Math.sqrt(square(body.speed)), turn = Math.sqrt(square(body.spin));
                for (int k = 0; k < 3; k++) {
                    if (fast > FASTEST) {
                        body.speed[k] *= FASTEST / fast;
                    }
                    if (turn > 40) {
                        body.spin[k] *= 40 / turn;
                    }
                }
                body.integrate(H);
                body.moved = true;
            }
        }
        // the speed that took them out of each other is not theirs to keep
        for (int i = 0; i < 3; i++) {
            for (Joint joint : joints) {
                solve(joint, false);
            }
            for (Rig rig : rigs) {
                rig.solve(false);
            }
            for (Contact contact : contacts) {
                solve(contact, false);
            }
        }
        bounce();
        for (Body body : bodies) {
            if (!body.asleep) {
                body.place();
            }
        }
        joints.removeIf(joint -> {
            double force = Math.sqrt(square(joint.push)) / H;
            return force > joint.breaks && broken.add(joint.bond) | true;
        });
        rigs.removeIf(rig -> rig.force(H) > rig.breaks && broken.add(rig.bond) | true);
        if (!broken.isEmpty()) {
            joints.removeIf(joint -> broken.contains(joint.bond));
            broken.clear();
        }
    }

    private final java.util.Set<Integer> broken = new java.util.HashSet<>();

    private static double square(double[] v) {
        return v[0] * v[0] + v[1] * v[1] + v[2] * v[2];
    }

    private final double[] flow = new double[3];

    private void forces(World world, Body body) {
        body.speed[1] -= gravity * H;
        double[] b = body.box;
        double height = Math.max(b[4] - b[1], 1e-3);
        double level = world.water(body.at[0], Math.max(b[1], Math.min(body.at[1], b[4])), body.at[2], flow);
        if (Double.isNaN(level)) {
            level = world.water(body.at[0], b[1], body.at[2], flow);
        }
        double under = Double.isNaN(level) ? 0 : Math.clamp((level - b[1]) / height, 0, 1);
        if (under > 0) {
            double out = body.volume + body.hollow, load = body.water == null ? 0 : body.full * out * WATER * 1.02; // full, it goes down
            double lift = gravity * WATER * out * under / (body.mass + load); // Archimedes
            if (load > 0) { // its water is on one side: it leans
                double weight = load * gravity * H * body.mass / (body.mass + load), rx = body.water[0] - body.at[0], ry = body.water[1] - body.at[1], rz = body.water[2] - body.at[2];
                body.push(0, -weight, 0, rx, ry, rz, 1);
                body.push(0, weight, 0, 0, 0, 0, 1);
            }
            body.speed[1] += Math.min(lift, gravity * 12) * H;
            double rising = body.speed[1] - flow[1];
            if (rising > 0) { // what is light comes up fast, but does not fly out: the water over it holds it back, as the square of its speed
                body.speed[1] -= rising * Math.min(0.5, 0.5 * WATER * out / height * rising * under * under / (body.mass + load) * H);
            }
            double drag = Math.min(1, under * 1.6 * H), turning = Math.min(1, under * 1.8 * H);
            for (int k = 0; k < 3; k++) {
                body.speed[k] += (flow[k] - body.speed[k]) * drag;
                body.spin[k] -= body.spin[k] * turning;
            }
            // what is wide lies flat on the water: it is lifted at its corners
            if (under < 1) {
                int count = 0;
                for (Posed part : body.parts) {
                    count += part.corners.length / 3;
                }
                for (Posed part : body.parts) {
                    double[] c = part.corners;
                    for (int i = 0; i < c.length; i += 3) {
                        double deep = Math.clamp((level - c[i + 1]) / height, 0, 1) - under;
                        body.push(0, deep * body.mass / count * gravity * H * 0.8, 0, c[i] - body.at[0], c[i + 1] - body.at[1], c[i + 2] - body.at[2], 1);
                    }
                }
            }
        }
        double keep = 1 / (1 + H * -Math.log(1 - Math.min(body.linearDamping, 0.999))), keepTurn = 1 / (1 + H * -Math.log(1 - Math.min(body.angularDamping, 0.999)));
        for (int k = 0; k < 3; k++) {
            body.speed[k] *= keep;
            body.spin[k] *= keepTurn;
        }
    }

    // ---------------------------------------------------------------- what touches what

    private void find(World world) {
        known.clear();
        for (Contact contact : contacts) {
            known.computeIfAbsent(contact.b == null ? contact.a : pair(contact.a, contact.b), k -> new ArrayList<>(2)).add(contact);
        }
        contacts = new ArrayList<>(contacts.size() + 16);
        int size = bodies.size();
        Body[] sorted = bodies.toArray(Body[]::new);
        java.util.Arrays.sort(sorted, java.util.Comparator.comparingDouble(body -> body.box[0]));
        for (int i = 0; i < size; i++) {
            Body a = sorted[i];
            double fast = Math.sqrt(square(a.speed)) * H + 0.02;
            for (int j = i + 1; j < size && sorted[j].box[0] <= a.box[3] + 2; j++) {
                Body b = sorted[j];
                double margin = fast + Math.sqrt(square(b.speed)) * H;
                if (a.asleep && b.asleep || (a.groups & b.groups) == 0 || !overlap(a.box, b.box, margin) || !strangers.isEmpty() && strangers.contains(pair(a, b))) {
                    continue;
                }
                if (a.parts.length == 0 && b.parts.length == 0) {
                    if (narrow.balls(a.at, a.radius, b.at, b.radius, margin)) {
                        meet(a, b);
                    }
                } else if (a.parts.length == 0 || b.parts.length == 0) {
                    Body ball = a.parts.length == 0 ? a : b, other = ball == a ? b : a;
                    for (Posed part : other.parts) {
                        if (overlap(ball.box, part.box, margin) && narrow.ball(ball.at, ball.radius, part, margin, false)) {
                            meet(ball, other);
                        }
                    }
                } else {
                    for (Posed one : a.parts) {
                        if (!overlap(one.box, b.box, margin)) {
                            continue;
                        }
                        for (Posed two : b.parts) {
                            if (overlap(one.box, two.box, margin) && narrow.solids(one, two, margin, false)) {
                                meet(a, b);
                            }
                        }
                    }
                }
            }
        }
        for (Body body : bodies) {
            if (!body.asleep) {
                still(world, body);
            }
        }
        ride();
    }

    private void meet(Body a, Body b) {
        if (a.asleep || b.asleep) {
            Body one = a.asleep ? b : a;
            if (square(one.speed) + square(one.spin) * 0.1 > 4 * SLOW * SLOW || one.still == 0) {
                a.wake();
                b.wake();
            }
        }
        contact(a, b, Math.sqrt(a.friction * b.friction), Math.max(a.bounce, b.bounce));
    }

    /** The most that what one lies on may change its speed at once and still take one along, in blocks per second. */
    private static final double HOLDS = 12;

    /** What starts, turns or stops takes along at once what lies on it, and what lies on that: nothing slides nor falls over. */
    private void ride() {
        for (Body body : bodies) {
            body.jolt = null;
        }
        boolean any = false;
        for (Contact c : contacts) {
            if (c.b != null || c.force >= 0 || c.ny < 0.6 || c.count == 0) {
                continue;
            }
            double[] now = new double[3];
            double[] m = c.from;
            if (m != null) {
                double[] v = goes(m, c.a.at);
                now[0] = v[0];
                now[1] = v[2];
                now[2] = Math.atan2(m[8] - m[2], m[0] + m[10]) / TICK;
            }
            double[] was = c.a.ride;
            c.a.ride = now;
            c.a.touched = 0;
            c.a.aboard = m != null;
            c.a.carrier = c.owner;
            if (was != null && c.a.jolt == null) {
                double[] jolt = {now[0] - was[0], now[1] - was[1], now[2] - was[2]};
                double size = square(jolt);
                if (size > 1e-8 && size < HOLDS * HOLDS) {
                    c.a.jolt = jolt;
                    any = true;
                }
            }
        }
        for (int pass = 0; pass < 12 && (any || pass == 0); pass++) {
            any = false;
            for (Contact c : contacts) {
                if (c.b != null && Math.abs(c.ny) > 0.6) {
                    Body under = c.ny > 0 ? c.b : c.a, over = c.ny > 0 ? c.a : c.b;
                    if ((under.aboard && !over.aboard || under.carrier != null && over.carrier == null) && over.touched > 0) {
                        over.aboard = under.aboard;
                        over.carrier = under.carrier;
                        over.touched = 0;
                        any = true;
                    }
                    if (under.jolt != null && over.jolt == null && !over.asleep) {
                        over.jolt = under.jolt;
                        any = true;
                    }
                }
            }
        }
        for (Body body : bodies) {
            if (body.jolt != null) {
                body.speed[0] += body.jolt[0];
                body.speed[2] += body.jolt[1];
                body.spin[1] += body.jolt[2];
            }
        }
    }

    /** The world around a body. */
    private void still(World world, Body body) {
        double margin = Math.sqrt(square(body.speed)) * H + 0.02;
        if (body.around == null || !body.aroundHolds()) {
            double[] box = body.box.clone();
            double far = 0.25 + body.feels + 1.2 * TICK * Math.sqrt(square(body.speed));
            for (int k = 0; k < 3; k++) {
                box[k] -= far;
                box[k + 3] += far;
            }
            body.around = new Surroundings();
            world.around(box, body.around);
            body.around.done();
            body.aroundBox = box;
        }
        double[] b = body.box;
        for (Surroundings.Wall wall : body.around.walls) {
            if (wall.x0() > b[3] + margin || wall.x1() < b[0] - margin || wall.y0() > b[4] + margin || wall.y1() < b[1] - margin || wall.z0() > b[5] + margin
                    || wall.z1() < b[2] - margin) {
                continue;
            }
            for (int part = body.parts.length == 0 ? -1 : 0; part < body.parts.length; part++) {
                if (touches(body, part, wall.solid(), margin, false)) {
                    contact(body, null, Math.sqrt(body.friction * wall.friction()), Math.max(body.bounce, wall.bounce()));
                }
                if (part < 0) {
                    break;
                }
            }
        }
        for (Surroundings.Face face : body.around.faces) {
            double[] m = face.before();
            double more = 0;
            if (m != null) {
                double x = drift(m, 0, body.at), y = drift(m, 1, body.at), z = drift(m, 2, body.at);
                more = Math.min(Math.sqrt(x * x + y * y + z * z), 2);
            }
            for (int part = body.parts.length == 0 ? -1 : 0; part < Math.max(body.parts.length, 0); part++) {
                if (!touches(body, part, face.solid(), margin + more, true)) {
                    if (part < 0) {
                        break;
                    }
                    continue;
                }
                Contact contact = contact(body, null, Math.sqrt(body.friction * 0.6), body.bounce);
                contact.owner = face.owner();
                if (m != null) { // it takes along what lies on it
                    contact.goes = new double[12];
                    contact.from = m;
                    double[] at = new double[3];
                    for (int i = 0; i < contact.count; i++) {
                        System.arraycopy(contact.p, i * 3, at, 0, 3);
                        double x = drift(m, 0, at), y = drift(m, 1, at), z = drift(m, 2, at);
                        System.arraycopy(goes(m, at), 0, contact.goes, i * 3, 3);
                        contact.apart[i] += (x * contact.nx + y * contact.ny + z * contact.nz) * late;
                    }
                }
                if (part < 0) {
                    break;
                }
            }
        }
        for (Surroundings.Pusher pusher : body.around.pushers) {
            if (pusher.x0() > b[3] + margin || pusher.x1() < b[0] - margin || pusher.y0() > b[4] + margin || pusher.y1() < b[1] - margin || pusher.z0() > b[5] + margin
                    || pusher.z1() < b[2] - margin) {
                continue;
            }
            for (int part = body.parts.length == 0 ? -1 : 0; part < body.parts.length; part++) {
                if (touches(body, part, pusher.solid(), margin, false)) {
                    Contact contact = contact(body, null, 0.3, 0);
                    contact.vx = pusher.vx();
                    contact.vy = pusher.vy();
                    contact.vz = pusher.vz();
                    contact.force = pusher.force() * H;
                    break; // it pushes once
                }
                if (part < 0) {
                    break;
                }
            }
        }
    }

    /** @param part of its parts, or -1 for a ball */
    private boolean touches(Body body, int part, Posed other, double margin, boolean surface) {
        if (part < 0) {
            return narrow.ball(body.at, body.radius, other, margin, surface);
        }
        return overlap(body.parts[part].box, other.box, margin) && narrow.solids(body.parts[part], other, margin, surface);
    }

    /** How far a place of a surface that moves went during this tick, along an axis. */
    private static double drift(double[] before, int axis, double[] at) {
        return at[axis] - (before[axis * 4] * at[0] + before[axis * 4 + 1] * at[1] + before[axis * 4 + 2] * at[2] + before[axis * 4 + 3]);
    }

    /** How fast a place of it goes during a step: along the arc if it turns, or what is on a table would slowly leave it. */
    private static double[] goes(double[] before, double[] at) {
        double[] v = new double[3], place = at.clone();
        for (int pass = 0; pass < 2; pass++) {
            for (int k = 0; k < 3; k++) {
                double after = 0; // the way back of the way back
                for (int j = 0; j < 3; j++) {
                    after += before[j * 4 + k] * (place[j] - before[j * 4 + 3]);
                }
                v[k] = (after - place[k] + drift(before, k, place)) / 2 / TICK;
            }
            for (int k = 0; k < 3; k++) {
                place[k] = at[k] + v[k] * H / 2;
            }
        }
        return v;
    }

    private Contact contact(Body a, Body b, double friction, double bounce) {
        Contact c = new Contact();
        c.a = a;
        c.b = b;
        c.nx = narrow.normal[0];
        c.ny = narrow.normal[1];
        c.nz = narrow.normal[2];
        c.friction = friction;
        c.bounce = bounce;
        c.force = -1;
        c.count = narrow.count;
        List<Contact> old = known.get(b == null ? a : (Object) pair(a, b));
        for (int i = 0; i < c.count; i++) {
            System.arraycopy(narrow.points, i * 4, c.p, i * 3, 3);
            c.apart[i] = narrow.points[i * 4 + 3];
            // it goes on holding what it held
            double nearest = 0.0036;
            for (int o = 0; old != null && o < old.size(); o++) {
                Contact was = old.get(o);
                if (was.nx * c.nx + was.ny * c.ny + was.nz * c.nz < 0.98 || was.a != a) {
                    continue;
                }
                for (int j = 0; j < was.count; j++) {
                    double x = was.p[j * 3] - c.p[i * 3], y = was.p[j * 3 + 1] - c.p[i * 3 + 1], z = was.p[j * 3 + 2] - c.p[i * 3 + 2], l = x * x + y * y + z * z;
                    if (l < nearest) {
                        nearest = l;
                        c.push[i] = was.push[j];
                        // friction, in the axes of the new contact
                        axes(c);
                        double fx = was.t[0] * was.sideX[j] + was.t[3] * was.sideY[j], fy = was.t[1] * was.sideX[j] + was.t[4] * was.sideY[j],
                                fz = was.t[2] * was.sideX[j] + was.t[5] * was.sideY[j];
                        c.sideX[i] = fx * c.t[0] + fy * c.t[1] + fz * c.t[2];
                        c.sideY[i] = fx * c.t[3] + fy * c.t[4] + fz * c.t[5];
                    }
                }
            }
        }
        axes(c);
        contacts.add(c);
        return c;
    }

    private static void axes(Contact c) {
        double x, y, z;
        if (Math.abs(c.nx) > 0.6) {
            x = -c.nz;
            y = 0;
            z = c.nx;
        } else {
            x = 0;
            y = c.nz;
            z = -c.ny;
        }
        double l = Math.sqrt(x * x + y * y + z * z);
        c.t[0] = x / l;
        c.t[1] = y / l;
        c.t[2] = z / l;
        c.t[3] = c.ny * c.t[2] - c.nz * c.t[1];
        c.t[4] = c.nz * c.t[0] - c.nx * c.t[2];
        c.t[5] = c.nx * c.t[1] - c.ny * c.t[0];
    }

    // ---------------------------------------------------------------- what holds

    private void prepare() {
        for (Contact c : contacts) {
            for (int i = 0; i < c.count; i++) {
                double ax = c.p[i * 3] - c.a.at[0], ay = c.p[i * 3 + 1] - c.a.at[1], az = c.p[i * 3 + 2] - c.a.at[2], bx = 0, by = 0, bz = 0;
                double n = c.a.effective(ax, ay, az, c.nx, c.ny, c.nz), u = c.a.effective(ax, ay, az, c.t[0], c.t[1], c.t[2]), v = c.a.effective(ax, ay, az, c.t[3], c.t[4], c.t[5]);
                if (c.b != null) {
                    bx = c.p[i * 3] - c.b.at[0];
                    by = c.p[i * 3 + 1] - c.b.at[1];
                    bz = c.p[i * 3 + 2] - c.b.at[2];
                    n += c.b.effective(bx, by, bz, c.nx, c.ny, c.nz);
                    u += c.b.effective(bx, by, bz, c.t[0], c.t[1], c.t[2]);
                    v += c.b.effective(bx, by, bz, c.t[3], c.t[4], c.t[5]);
                }
                c.mass[i] = 1 / n;
                c.ux[i] = 1 / u;
                c.uy[i] = 1 / v;
                c.before[i] = speed(c, i, ax, ay, az, bx, by, bz, c.nx, c.ny, c.nz);
                double x = c.nx * c.push[i] + c.t[0] * c.sideX[i] + c.t[3] * c.sideY[i], y = c.ny * c.push[i] + c.t[1] * c.sideX[i] + c.t[4] * c.sideY[i],
                        z = c.nz * c.push[i] + c.t[2] * c.sideX[i] + c.t[5] * c.sideY[i];
                c.a.push(x, y, z, ax, ay, az, 1);
                if (c.b != null) {
                    c.b.push(x, y, z, bx, by, bz, -1);
                }
            }
        }
        for (Rig rig : rigs) {
            rig.prepare(H);
        }
        for (Joint j : joints) {
            if (j.a.asleep && (j.b == null || j.b.asleep)) {
                j.m = null;
                continue;
            }
            if (j.a.asleep) {
                j.a.wake();
            }
            if (j.b != null && j.b.asleep) {
                j.b.wake();
            }
            double[] ra = j.a.rotation;
            for (int k = 0; k < 3; k++) {
                j.ra[k] = ra[k * 3] * j.onA[0] + ra[k * 3 + 1] * j.onA[1] + ra[k * 3 + 2] * j.onA[2];
                j.rb[k] = j.b == null ? 0 : j.b.rotation[k * 3] * j.onB[0] + j.b.rotation[k * 3 + 1] * j.onB[1] + j.b.rotation[k * 3 + 2] * j.onB[2];
                j.apart[k] = j.a.at[k] + j.ra[k] - (j.b == null ? j.onB[k] : j.b.at[k] + j.rb[k]);
            }
            double[] m = new double[9];
            mass(j.a, j.ra, m);
            if (j.b != null) {
                mass(j.b, j.rb, m);
            }
            j.m = Body.invert(m);
            j.a.push(j.push[0], j.push[1], j.push[2], j.ra[0], j.ra[1], j.ra[2], 1);
            if (j.b != null) {
                j.b.push(j.push[0], j.push[1], j.push[2], j.rb[0], j.rb[1], j.rb[2], -1);
            }
        }
    }

    /** How a push at r moves r: added to m. */
    private static void mass(Body body, double[] r, double[] m) {
        for (int k = 0; k < 3; k++) {
            double x = k == 0 ? 1 : 0, y = k == 1 ? 1 : 0, z = k == 2 ? 1 : 0;
            double tx = r[1] * z - r[2] * y, ty = r[2] * x - r[0] * z, tz = r[0] * y - r[1] * x;
            double[] i = body.inertia;
            double wx = i[0] * tx + i[1] * ty + i[2] * tz, wy = i[3] * tx + i[4] * ty + i[5] * tz, wz = i[6] * tx + i[7] * ty + i[8] * tz;
            m[k] += x * body.inverseMass + wy * r[2] - wz * r[1];
            m[3 + k] += y * body.inverseMass + wz * r[0] - wx * r[2];
            m[6 + k] += z * body.inverseMass + wx * r[1] - wy * r[0];
        }
    }

    private static void solve(Joint j, boolean pull) {
        if (j.m == null) {
            return;
        }
        double[] v = new double[3];
        for (int k = 0; k < 3; k++) {
            int l = (k + 1) % 3, m = (k + 2) % 3;
            v[k] = j.a.speed[k] + j.a.spin[l] * j.ra[m] - j.a.spin[m] * j.ra[l];
            if (j.b != null) {
                v[k] -= j.b.speed[k] + j.b.spin[l] * j.rb[m] - j.b.spin[m] * j.rb[l];
            }
            if (pull) {
                v[k] += Math.clamp(j.apart[k] * 0.25 / H, -8, 8);
            }
        }
        double x = -(j.m[0] * v[0] + j.m[1] * v[1] + j.m[2] * v[2]), y = -(j.m[3] * v[0] + j.m[4] * v[1] + j.m[5] * v[2]), z = -(j.m[6] * v[0] + j.m[7] * v[1] + j.m[8] * v[2]);
        j.push[0] += x;
        j.push[1] += y;
        j.push[2] += z;
        j.a.push(x, y, z, j.ra[0], j.ra[1], j.ra[2], 1);
        if (j.b != null) {
            j.b.push(x, y, z, j.rb[0], j.rb[1], j.rb[2], -1);
        }
    }

    /** How fast the first leaves the second, along a direction. */
    private static double speed(Contact c, int i, double ax, double ay, double az, double bx, double by, double bz, double nx, double ny, double nz) {
        double[] s = c.a.speed, w = c.a.spin;
        double x = s[0] + w[1] * az - w[2] * ay - c.vx, y = s[1] + w[2] * ax - w[0] * az - c.vy, z = s[2] + w[0] * ay - w[1] * ax - c.vz;
        if (c.goes != null) {
            x -= c.goes[i * 3];
            y -= c.goes[i * 3 + 1];
            z -= c.goes[i * 3 + 2];
        }
        if (c.b != null) {
            s = c.b.speed;
            w = c.b.spin;
            x -= s[0] + w[1] * bz - w[2] * by;
            y -= s[1] + w[2] * bx - w[0] * bz;
            z -= s[2] + w[0] * by - w[1] * bx;
        }
        return x * nx + y * ny + z * nz;
    }

    private void solve(Contact c, boolean pull) {
        Body a = c.a, b = c.b;
        for (int i = 0; i < c.count; i++) {
            double ax = c.p[i * 3] - a.at[0], ay = c.p[i * 3 + 1] - a.at[1], az = c.p[i * 3 + 2] - a.at[2], bx = 0, by = 0, bz = 0;
            if (b != null) {
                bx = c.p[i * 3] - b.at[0];
                by = c.p[i * 3 + 1] - b.at[1];
                bz = c.p[i * 3 + 2] - b.at[2];
            }
            // friction first: what holds matters more
            double most = c.friction * c.push[i];
            double u = c.sideX[i] - speed(c, i, ax, ay, az, bx, by, bz, c.t[0], c.t[1], c.t[2]) * c.ux[i], v = c.sideY[i] - speed(c, i, ax, ay, az, bx, by, bz, c.t[3], c.t[4], c.t[5]) * c.uy[i];
            double l = Math.sqrt(u * u + v * v);
            if (l > most) {
                u *= most / l;
                v *= most / l;
            }
            double du = u - c.sideX[i], dv = v - c.sideY[i];
            c.sideX[i] = u;
            c.sideY[i] = v;
            double x = c.t[0] * du + c.t[3] * dv, y = c.t[1] * du + c.t[4] * dv, z = c.t[2] * du + c.t[5] * dv;
            a.push(x, y, z, ax, ay, az, 1);
            if (b != null) {
                b.push(x, y, z, bx, by, bz, -1);
            }
            // what is in the other comes out as if a damped spring pushed it: a stiff push would make towers sway
            double apart = c.apart[i], wanted = apart > 0 ? -apart / H : pull ? Math.min(OUT, Math.max(0, -apart - SLOP) * SPRING) : 0;
            boolean soft = pull && apart <= 0;
            double push = Math.max(0, c.push[i] * (soft ? 1 - RELEASE : 1)
                    - (speed(c, i, ax, ay, az, bx, by, bz, c.nx, c.ny, c.nz) - wanted) * c.mass[i] * (soft ? 1 - RELEASE : 1));
            if (c.force >= 0) {
                push = Math.min(push, c.force / c.count);
            }
            double d = push - c.push[i];
            c.push[i] = push;
            a.push(c.nx * d, c.ny * d, c.nz * d, ax, ay, az, 1);
            if (b != null) {
                b.push(c.nx * d, c.ny * d, c.nz * d, bx, by, bz, -1);
            }
        }
    }

    private void bounce() {
        for (Contact c : contacts) {
            for (int i = 0; i < c.count; i++) {
                if (c.push[i] <= 0 || c.force >= 0) {
                    continue;
                }
                if (c.before[i] < -BOUNCES) {
                    c.a.blow = Math.max(c.a.blow, c.push[i] * c.count);
                    if (c.b != null) {
                        c.b.blow = Math.max(c.b.blow, c.push[i] * c.count);
                    }
                }
                if (c.bounce <= 0 || c.before[i] > -BOUNCES) {
                    continue;
                }
                double ax = c.p[i * 3] - c.a.at[0], ay = c.p[i * 3 + 1] - c.a.at[1], az = c.p[i * 3 + 2] - c.a.at[2], bx = 0, by = 0, bz = 0;
                if (c.b != null) {
                    bx = c.p[i * 3] - c.b.at[0];
                    by = c.p[i * 3 + 1] - c.b.at[1];
                    bz = c.p[i * 3 + 2] - c.b.at[2];
                }
                double d = Math.max(0, -(speed(c, i, ax, ay, az, bx, by, bz, c.nx, c.ny, c.nz) + c.bounce * c.before[i]) * c.mass[i]);
                c.push[i] += d;
                c.a.push(c.nx * d, c.ny * d, c.nz * d, ax, ay, az, 1);
                if (c.b != null) {
                    c.b.push(c.nx * d, c.ny * d, c.nz * d, bx, by, bz, -1);
                }
            }
        }
    }

    // ---------------------------------------------------------------- rest

    private int[] parent = new int[0];

    private int root(int i) {
        while (parent[i] != i) {
            i = parent[i] = parent[parent[i]];
        }
        return i;
    }

    /** What rolls slowly on something stops, as on any real ground. */
    private static void brake(Body body) {
        if (!body.asleep && square(body.speed) < 0.12 && square(body.spin) < 1.5) {
            for (int k = 0; k < 3; k++) {
                body.speed[k] *= 0.985;
                body.spin[k] *= 0.97;
            }
        }
    }

    /** What is still for a moment sleeps, with all that touches it. */
    private void sleep() {
        int size = bodies.size();
        parent = new int[size];
        for (int i = 0; i < size; i++) {
            parent[i] = i;
            bodies.get(i).island = i;
        }
        for (Contact c : contacts) {
            if (c.goes == null) {
                brake(c.a);
            } else {
                c.a.still = 0;
            }
            if (c.b != null) {
                brake(c.b);
                parent[root(c.a.island)] = root(c.b.island);
            }
            if (c.force >= 0 && (c.vx != 0 || c.vz != 0)) {
                c.a.still = 0; // someone pushes it
            }
        }
        for (Joint j : joints) {
            if (j.b != null) {
                parent[root(j.a.island)] = root(j.b.island);
            }
        }
        for (Rig rig : rigs) {
            if (rig.a != null) {
                parent[root(rig.a.island)] = root(rig.b.island);
            }
            if (rig.drives()) {
                rig.b.still = 0;
            }
        }
        for (Vehicle vehicle : vehicles) {
            if (vehicle.driven) {
                vehicle.body.still = 0;
            }
        }
        int[] least = new int[size];
        java.util.Arrays.fill(least, Integer.MAX_VALUE);
        for (int i = 0; i < size; i++) {
            Body body = bodies.get(i);
            if (!body.asleep) {
                boolean calm = square(body.speed) < SLOW * SLOW && square(body.spin) < SLOW_TURN * SLOW_TURN;
                body.still = calm ? body.still + 1 : 0;
                least[root(i)] = Math.min(least[root(i)], body.still);
            }
        }
        for (int i = 0; i < size; i++) {
            Body body = bodies.get(i);
            if (!body.asleep && least[root(i)] >= SLEEPY) {
                body.asleep = true;
                java.util.Arrays.fill(body.speed, 0);
                java.util.Arrays.fill(body.spin, 0);
            }
        }
        contacts.removeIf(c -> c.a.asleep && (c.b == null || c.b.asleep));
    }

    /** Now and then: what sleeps looks whether what it lies on is still there. */
    public void check(World world) {
        for (Body body : bodies) {
            if (body.asleep) {
                double[] box = body.box.clone();
                for (int k = 0; k < 3; k++) {
                    box[k] -= 0.25;
                    box[k + 3] += 0.25;
                }
                Surroundings now = new Surroundings();
                world.around(box, now);
                now.done();
                boolean pushed = now.pushers.stream().anyMatch(p -> (p.vx() != 0 || p.vz() != 0) && overlap(body.box, new double[] {p.x0(), p.y0(), p.z0(), p.x1(), p.y1(), p.z1()}, 0.02));
                if (body.checked != 0 && now.mark != body.checked || pushed) {
                    body.wake();
                }
                body.checked = now.mark;
            } else {
                body.checked = 0;
            }
        }
    }
}
