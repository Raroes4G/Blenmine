package blendermine.core.physics;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The physics of the scenes of a world: one simulation for each dimension, so that the objects of all its scenes meet. The
 * clients are told where the bodies are; what they draw, and what one walks on, comes from {@link Motion}.
 *
 * <p>Methods belong to the server thread, except {@link #loaded}.
 */
public final class PhysicsServer {
    /** The Minecraft world. */
    public interface World {
        /** Blocks and creatures that touch a box; the meshes are added here. */
        void around(String dimension, double[] box, Surroundings into);

        double water(String dimension, double x, double y, double z, double[] flow);

        /** The place is loaded, and things move there. */
        boolean awake(String dimension, double x, double y, double z);

        /** How low one may fall. */
        double bottom(String dimension);

        void send(Message message);

        /** An object broke: a noise, dust. */
        void broke(String dimension, double[] box, String sound);

        /** Adds to a surrounding the meshes that do not fall. */
        void meshes(String dimension, double[] box, Surroundings into);

        /** The boxes of the meshes that moved during this tick: what sleeps on them wakes up. */
        default void movers(String dimension, java.util.function.Consumer<double[]> into) {}

        /** How what lies in a box, as a scene stands in Blender, is carried by what moves there now: 3 rows of 4, or null. */
        default double[] carried(String dimension, double[] box) {
            return null;
        }

        /** What moves takes along what stands in a box during this tick: x, y, z, and a turn in degrees of Minecraft; or null. */
        default double[] carry(String dimension, double[] box) {
            return null;
        }

        /** The water in a body: how full it is, how much it can hold (in cubic blocks), and where its water is, in the world; or null. */
        default double[] load(String scene, String body) {
            return null;
        }

        /** Whether a body breaks the blocks that it meets. */
        default boolean wrecks(String scene, String body) {
            return false;
        }

        /** Such a body meets a block: the energy this took, 0 without any block, infinite if it holds. */
        default double wreck(String scene, String body, String dimension, int x, int y, int z, double energy, double[] speed) {
            return 0;
        }

        /** Such a body has just landed at so many blocks per second. True if it is gone in an explosion. */
        default boolean landed(String scene, String body, String dimension, double[] at, double speed) {
            return false;
        }

        /** What who sits in a vehicle does. */
        default void drive(String scene, String object, Vehicle.Driver into) {}
    }

    /** From its middle to its farthest corner, in blocks: beyond, there would be too many blocks around it to look at. */
    private static final double LARGE = 14;
    private static final int SAVE_EVERY = 20 * 60, CHECK_EVERY = 10;

    private static final class Sim {
        final Physical physical;
        final SceneModel model;
        final Motion motion;
        SceneEntry built;
        /** By number; null for the pieces of what is whole. */
        final Body[] bodies;
        /** What is broken, and for how many ticks. */
        final Map<String, Integer> broken = new LinkedHashMap<>();
        final Map<String, Double> worn = new HashMap<>();
        final Set<Integer> gone = new HashSet<>();
        JsonObject saved;
        boolean paused, brokenChanged;
        /** By number of body. */
        final Map<Integer, Vehicle> vehicles = new HashMap<>();
        /** The shapes that have hollows, cut in pieces that have none: by mesh, being worked out. */
        final Map<String, java.util.concurrent.CompletableFuture<List<double[]>>> hollows = new HashMap<>();
        /** Of its animation, at this tick. */
        float frame;

        Sim(Physical physical, SceneModel model, Motion motion) {
            this.physical = physical;
            this.model = model;
            this.motion = motion;
            bodies = new Body[physical.bodies().size()];
            for (Physical.Shape shape : physical.bodies()) {
                SceneModel.Mesh mesh = shape.shape().equals("HOLLOW") ? mesh(model, shape.key()) : null;
                if (mesh != null && mesh.corners() >= 3) {
                    hollows.computeIfAbsent(mesh.id(), id -> java.util.concurrent.CompletableFuture.supplyAsync(() -> hollow(mesh)));
                }
            }
        }
    }

    private static SceneModel.Mesh mesh(SceneModel model, String key) {
        for (SceneModel.Instance one : model.instances()) {
            if (one.key().equals(key)) {
                return model.mesh(one.mesh());
            }
        }
        return null;
    }

    private static List<double[]> hollow(SceneModel.Mesh mesh) {
        double[] corners = new double[mesh.corners() / 3 * 9], low = {1e30, 1e30, 1e30}, high = {-1e30, -1e30, -1e30};
        for (int i = 0; i < corners.length; i++) {
            corners[i] = mesh.data().getFloat(i / 3 * SceneModel.CORNER + i % 3 * 4);
            low[i % 3] = Math.min(low[i % 3], corners[i]);
            high[i % 3] = Math.max(high[i % 3], corners[i]);
        }
        return Hollow.split(corners, Math.max(high[0] - low[0], Math.max(high[1] - low[1], high[2] - low[2])));
    }

    private final World world;
    private final Function<String, SceneEntry> entries;
    private final Function<String, Path> files;
    private final java.util.function.Consumer<String> log;
    private final Map<String, Sim> scenes = new LinkedHashMap<>();
    private final Map<String, Sim> arrived = new LinkedHashMap<>();
    private final Map<String, Boolean> edited = new HashMap<>();
    private final Map<String, Dynamics> spaces = new HashMap<>();
    private final Map<Body, String> dimensions = new java.util.IdentityHashMap<>();
    private int ticks;
    /** How long the last tick took, in milliseconds: for the tests. */
    public double cost;

    public PhysicsServer(World world, Function<String, SceneEntry> entries, Function<String, Path> files, java.util.function.Consumer<String> log) {
        this.world = world;
        this.entries = entries;
        this.files = files;
        this.log = log;
    }

    /**
     * A scene is read, or gone (null). Any thread.
     *
     * @param revision of what is saved, or 0: where things lie is only kept for the very same scene
     */
    public void loaded(String id, SceneModel model, Motion motion, int revision) {
        Physical physical = model == null ? null : model.physical();
        Sim sim = physical == null || motion == null ? null : new Sim(physical, model, motion);
        if (sim != null) {
            motion.physical(physical);
        }
        if (sim != null && revision > 0) {
            try {
                Path file = files.apply(id);
                if (Files.exists(file)) {
                    JsonObject saved = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                    sim.saved = saved.get("revision").getAsInt() == revision && saved.get("mark").getAsInt() == physical.mark ? saved : null;
                }
            } catch (IOException | RuntimeException e) {
                log.accept("Where the objects of " + id + " lay is lost: " + e);
            }
        }
        synchronized (arrived) {
            arrived.put(id, sim);
        }
    }

    /** Someone looks at the scene in Blender: everything goes back to its place, and starts again after. */
    public void edited(String id, boolean now) {
        edited.put(id, now);
        Sim sim = scenes.get(id);
        if (sim != null && sim.paused != now) {
            sim.paused = now;
            if (now) {
                reset(id);
            }
        }
    }

    /** Everything is again as in Blender. */
    public boolean reset(String id) {
        Sim sim = scenes.get(id);
        if (sim == null) {
            return false;
        }
        empty(sim);
        sim.saved = null;
        sim.broken.clear();
        sim.worn.clear();
        sim.motion.reset();
        world.send(state(id, sim, true));
        return true;
    }

    private void empty(Sim sim) {
        for (int i = 0; i < sim.bodies.length; i++) {
            take(sim, i);
        }
        sim.gone.clear();
        sim.vehicles.clear();
        sim.built = null;
    }

    private void take(Sim sim, int number) {
        Body body = sim.bodies[number];
        if (body != null) {
            Dynamics space = spaces.get(dimensions.remove(body));
            if (space != null) {
                space.remove(body);
            }
            sim.bodies[number] = null;
        }
    }

    // ---------------------------------------------------------------- shapes

    /** From where Blender has it to the world: 3 rows of 4. */
    public static double[] toWorld(SceneEntry entry, float[] blender) {
        float[] m = SceneModel.toMinecraft(blender);
        double angle = Math.toRadians(-entry.yaw()), cos = Math.cos(angle) * entry.scale(), sin = Math.sin(angle) * entry.scale();
        double[] out = new double[12];
        for (int k = 0; k < 4; k++) {
            out[k] = cos * m[k] + sin * m[8 + k];
            out[4 + k] = entry.scale() * m[4 + k];
            out[8 + k] = -sin * m[k] + cos * m[8 + k];
        }
        out[3] += entry.x();
        out[7] += entry.y();
        out[11] += entry.z();
        return out;
    }

    private static double at(double[] m, int row, double x, double y, double z) {
        return m[row * 4] * x + m[row * 4 + 1] * y + m[row * 4 + 2] * z + m[row * 4 + 3];
    }

    /** A body where Blender has it, or null if there is nothing of it. */
    private static Body body(Sim sim, SceneEntry entry, Physical.Shape shape, double mass) {
        Body body = make(sim, entry, shape, mass);
        return body == null || body.reach > LARGE ? null : body; // a mountain stays where it is
    }

    /** Of several parts, each placed in the world. */
    private static Body whole(Physical.Shape shape, double mass, List<double[]> parts) {
        double[] first = parts.getFirst();
        List<Hull> hulls = new ArrayList<>();
        for (double[] part : parts) {
            double[] near = new double[part.length];
            for (int i = 0; i < part.length; i++) {
                near[i] = part[i] - first[i % 3];
            }
            hulls.add(Hull.of(near));
        }
        return new Body(shape.name(), hulls, 0, mass, first[0], first[1], first[2], shape.friction(), shape.bounce(), shape.linear(), shape.angular(), shape.groups());
    }

    private static double[] placed(double[] m, double[] points) {
        double[] out = new double[points.length];
        for (int i = 0; i < points.length; i += 3) {
            for (int k = 0; k < 3; k++) {
                out[i + k] = at(m, k, points[i], points[i + 1], points[i + 2]);
            }
        }
        return out;
    }

    private static Body make(Sim sim, SceneEntry entry, Physical.Shape shape, double mass) {
        if (shape.shape().equals("COMPOUND")) { // what belongs to it, each as it is
            List<double[]> parts = new ArrayList<>();
            for (SceneModel.Instance one : sim.model.instances()) {
                Physical.Part part = sim.physical.part(one.key());
                SceneModel.Mesh mesh = part == null || part.body() < 0 || part.rest() == null || part.wheel() >= 0 || one.key().equals(shape.key())
                        || !sim.physical.bodies().get(part.body()).name().equals(shape.name()) ? null : sim.model.mesh(one.mesh());
                if (mesh != null && mesh.corners() >= 3 && parts.size() < 40) {
                    double[] points = new double[mesh.corners() * 3];
                    for (int i = 0; i < points.length; i++) {
                        points[i] = mesh.data().getFloat(i / 3 * SceneModel.CORNER + i % 3 * 4);
                    }
                    parts.add(placed(toWorld(entry, part.rest()), points));
                }
            }
            if (!parts.isEmpty()) {
                return whole(shape, mass, parts);
            }
        }
        SceneModel.Mesh mesh = mesh(sim.model, shape.key());
        Physical.Part part = sim.physical.part(shape.key());
        if (mesh == null || mesh.corners() < 3 || part == null || part.rest() == null) {
            return null;
        }
        if (sim.hollows.containsKey(mesh.id())) {
            double[] m = toWorld(entry, part.rest());
            return whole(shape, mass, sim.hollows.get(mesh.id()).join().stream().map(points -> placed(m, points)).toList());
        }
        double[] m = toWorld(entry, part.rest()), low = {1e30, 1e30, 1e30}, high = {-1e30, -1e30, -1e30};
        java.util.BitSet seen = new java.util.BitSet();
        double[] points = new double[mesh.corners() * 3];
        int count = 0;
        for (int i = 0; i < mesh.corners(); i++) {
            int vertex = mesh.vertexOf(i);
            if (vertex >= 0 && seen.get(vertex)) {
                continue;
            }
            seen.set(Math.max(vertex, 0));
            for (int k = 0; k < 3; k++) {
                double v = mesh.data().getFloat(i * SceneModel.CORNER + k * 4);
                points[count * 3 + k] = v;
                low[k] = Math.min(low[k], v);
                high[k] = Math.max(high[k], v);
            }
            count++;
        }
        double[] mid = new double[3], half = new double[3];
        for (int k = 0; k < 3; k++) {
            mid[k] = (low[k] + high[k]) / 2;
            half[k] = (high[k] - low[k]) / 2;
        }
        double wx = at(m, 0, mid[0], mid[1], mid[2]), wy = at(m, 1, mid[0], mid[1], mid[2]), wz = at(m, 2, mid[0], mid[1], mid[2]);
        switch (shape.shape()) {
            case "SPHERE" -> {
                double radius = 0;
                for (int k = 0; k < 3; k++) {
                    radius = Math.max(radius, half[k] * Math.sqrt(m[k] * m[k] + m[4 + k] * m[4 + k] + m[8 + k] * m[8 + k]));
                }
                return new Body(shape.name(), (Hull) null, Math.max(radius, 0.02), mass, wx, wy, wz, shape.friction(), shape.bounce(), shape.linear(), shape.angular(), shape.groups());
            }
            case "BOX" -> points = around(mid, half, 4, true, true);
            case "CYLINDER" -> points = around(mid, half, 18, false, true);
            case "CONE" -> points = around(mid, half, 18, false, false);
            case "CAPSULE" -> points = capsule(mid, half);
            default -> points = java.util.Arrays.copyOf(points, count * 3);
        }
        double[] placed = new double[points.length];
        for (int i = 0; i < points.length; i += 3) {
            placed[i] = at(m, 0, points[i], points[i + 1], points[i + 2]) - wx;
            placed[i + 1] = at(m, 1, points[i], points[i + 1], points[i + 2]) - wy;
            placed[i + 2] = at(m, 2, points[i], points[i + 1], points[i + 2]) - wz;
        }
        return new Body(shape.name(), Hull.of(placed), 0, mass, wx, wy, wz, shape.friction(), shape.bounce(), shape.linear(), shape.angular(), shape.groups());
    }

    private static double[] around(double[] mid, double[] half, int sides, boolean square, boolean flat) {
        double[] out = new double[(flat ? sides * 2 : sides + 1) * 3];
        for (int i = 0; i < sides; i++) {
            double x = square ? (i == 0 || i == 3 ? -1 : 1) : Math.cos(i * 2 * Math.PI / sides), y = square ? (i < 2 ? -1 : 1) : Math.sin(i * 2 * Math.PI / sides);
            for (int top = 0; top < (flat ? 2 : 1); top++) {
                int o = (i + top * sides) * 3;
                out[o] = mid[0] + half[0] * x;
                out[o + 1] = mid[1] + half[1] * y;
                out[o + 2] = mid[2] + half[2] * (top * 2 - 1);
            }
        }
        if (!flat) {
            out[sides * 3] = mid[0];
            out[sides * 3 + 1] = mid[1];
            out[sides * 3 + 2] = mid[2] + half[2];
        }
        return out;
    }

    private static double[] capsule(double[] mid, double[] half) {
        double radius = Math.max(half[0], half[1]), straight = Math.max(0, half[2] - radius);
        List<double[]> points = new ArrayList<>();
        for (int ring = -2; ring <= 2; ring++) {
            double tilt = ring * Math.PI / 4, r = Math.cos(tilt) * radius, h = Math.sin(tilt) * radius;
            for (int side : ring == 0 ? new int[] {-1, 1} : new int[] {ring < 0 ? -1 : 1}) {
                for (int i = 0; i < (Math.abs(ring) == 2 ? 1 : 10); i++) {
                    points.add(new double[] {mid[0] + r * Math.cos(i * Math.PI / 5), mid[1] + r * Math.sin(i * Math.PI / 5), mid[2] + h + side * straight});
                }
            }
        }
        double[] out = new double[points.size() * 3];
        for (int i = 0; i < points.size(); i++) {
            System.arraycopy(points.get(i), 0, out, i * 3, 3);
        }
        return out;
    }

    private Dynamics space(String dimension, double gravity) {
        Dynamics space = spaces.computeIfAbsent(dimension, d -> new Dynamics());
        space.gravity(gravity);
        return space;
    }

    private void put(Sim sim, int number, Body body, SceneEntry entry) {
        sim.bodies[number] = body;
        dimensions.put(body, entry.dimension());
        space(entry.dimension(), sim.physical.gravity).add(body);
    }

    private void build(String id, Sim sim, SceneEntry entry) {
        sim.built = entry;
        Physical physical = sim.physical;
        for (int i = 0; i < physical.bodies().size(); i++) {
            Physical.Shape shape = physical.bodies().get(i);
            if (shape.piece().isEmpty()) {
                Body body = body(sim, entry, shape, shape.mass());
                if (body != null) {
                    put(sim, i, body, entry);
                }
            }
        }
        aboard(sim, entry);
        Dynamics space = space(entry.dimension(), physical.gravity);
        for (Physical.Bond bond : physical.bonds()) {
            Body a = find(sim, bond.a()), b = find(sim, bond.b());
            if (a == null && b == null) {
                continue;
            }
            if (bond.ways() != null) {
                double[] axes = new double[9];
                for (int i = 0; i < 3; i++) {
                    double[] axis = Motion.turnToWorld(entry, new double[] {bond.axes()[i * 3], bond.axes()[i * 3 + 1], bond.axes()[i * 3 + 2]});
                    for (int k = 0; k < 3; k++) {
                        axes[i * 3 + k] = axis[k] / entry.scale();
                    }
                }
                Rig.Way[] ways = bond.ways().clone();
                for (int i = 0; i < 3; i++) { // distances are those of the scene
                    Rig.Way w = ways[i];
                    ways[i] = new Rig.Way(w.low() * entry.scale(), w.high() * entry.scale(), w.stiffness(), w.damping(), w.motor() * entry.scale(), w.most());
                }
                if (b == null) { // the other way round: what the world holds is the second
                    for (int i = 0; i < 6; i++) {
                        Rig.Way w = ways[i];
                        ways[i] = w.low() > w.high() ? new Rig.Way(1, -1, w.stiffness(), w.damping(), -w.motor(), w.most())
                                : new Rig.Way(-w.high(), -w.low(), w.stiffness(), w.damping(), -w.motor(), w.most());
                    }
                }
                space.rig(b == null ? null : a, b == null ? a : b, Motion.world(entry, bond.places().getFirst()), axes, ways, bond.breaks() > 0 ? bond.breaks() : Double.POSITIVE_INFINITY,
                        bond.touch());
                continue;
            }
            List<double[]> places = new ArrayList<>();
            bond.places().forEach(place -> places.add(Motion.world(entry, place)));
            space.join(a != null ? a : b, a != null ? b : null, places, bond.breaks() > 0 ? bond.breaks() : Double.POSITIVE_INFINITY, bond.touch());
        }
        physical.rides().forEach((number, ride) -> {
            Body body = sim.bodies[number];
            if (body != null) {
                Vehicle vehicle = vehicle(entry, ride, body);
                sim.vehicles.put(number, vehicle);
                space.add(vehicle);
            }
        });
        JsonObject saved = sim.saved;
        sim.saved = null;
        if (saved != null) {
            for (Map.Entry<String, JsonElement> one : saved.getAsJsonObject("broken").entrySet()) {
                Physical.Breakable breakable = physical.breakables().get(one.getKey());
                if (breakable != null) {
                    split(sim, entry, breakable, null);
                    sim.broken.put(one.getKey(), one.getValue().getAsInt());
                }
            }
            for (Map.Entry<String, JsonElement> one : saved.getAsJsonObject("bodies").entrySet()) {
                int number = physical.number(one.getKey());
                if (number >= 0 && sim.bodies[number] != null) {
                    restore(sim.bodies[number], one.getValue().getAsJsonArray());
                }
            }
            for (JsonElement gone : saved.getAsJsonArray("gone")) {
                int number = physical.number(gone.getAsString());
                if (number >= 0) {
                    take(sim, number);
                    sim.gone.add(number);
                }
            }
        }
        Message all = state(id, sim, true);
        sim.motion.falls(all);
        world.send(all);
    }

    private static Vehicle vehicle(SceneEntry entry, Physical.Ride ride, Body body) {
        List<Vehicle.Wheel> wheels = new ArrayList<>();
        for (Physical.Wheel wheel : ride.wheels()) {
            double[] at = Motion.world(entry, wheel.at());
            wheels.add(new Vehicle.Wheel(new double[] {at[0] - body.home[0], at[1] - body.home[1], at[2] - body.home[2]}, wheel.radius() * entry.scale(), wheel.steers(), wheel.drives()));
        }
        double[] front = Motion.turnToWorld(entry, ride.front());
        double l = Math.max(1e-9, Math.hypot(front[0], front[2]));
        Vehicle.Settings s = ride.settings();
        return new Vehicle(body, new Vehicle.Settings(s.plane(), s.speed(), s.power(), s.grip(), s.travel() * entry.scale(), s.steer()), wheels, new double[] {front[0] / l, 0, front[2] / l});
    }

    /** The vehicle that an object is, for the tests and for those who drive; or null. */
    public Vehicle vehicle(String id, String object) {
        Sim sim = scenes.get(id);
        return sim == null ? null : sim.vehicles.get(sim.physical.number(object));
    }

    /** What stands in Blender on something that moves in the world starts on it, wherever that is by now; and what lies on that. */
    private void aboard(Sim sim, SceneEntry entry) {
        Set<Body> held = new HashSet<>();
        for (Physical.Bond bond : sim.physical.bonds()) {
            Body a = find(sim, bond.a()), b = find(sim, bond.b());
            if (a == null || b == null) {
                held.add(a == null ? b : a); // to the world
            }
        }
        Map<Body, double[]> by = new LinkedHashMap<>(), speeds = new HashMap<>();
        List<Body> left = new ArrayList<>();
        for (Body body : sim.bodies) {
            double[] carried = body == null || held.contains(body) ? null : world.carried(entry.dimension(), body.box);
            if (carried != null) {
                by.put(body, carried);
            } else if (body != null && !held.contains(body)) {
                left.add(body);
            }
        }
        for (boolean more = !by.isEmpty(); more; ) {
            more = false;
            for (Body body : List.copyOf(left)) {
                for (Body under : List.copyOf(by.keySet())) {
                    double[] a = body.box, b = under.box;
                    if (Math.abs(a[1] - b[4]) < 0.15 && a[0] < b[3] && b[0] < a[3] && a[2] < b[5] && b[2] < a[5]) {
                        by.put(body, by.get(under));
                        speeds.put(body, under.ride);
                        left.remove(body);
                        more = true;
                        break;
                    }
                }
            }
        }
        by.forEach((body, m) -> {
            double[] at = body.at.clone();
            for (int k = 0; k < 3; k++) {
                body.at[k] = m[k * 4] * at[0] + m[k * 4 + 1] * at[1] + m[k * 4 + 2] * at[2] + m[k * 4 + 3];
            }
            quaternion(m, body.turn);
            body.place();
            body.moved = true;
        });
        by.forEach((body, m) -> { // and goes as fast
            double[] carry = world.carry(entry.dimension(), body.box);
            if (carry != null) {
                for (int k = 0; k < 3; k++) {
                    body.speed[k] = carry[k] * 20;
                }
                body.spin[1] = Math.toRadians(-carry[3]) * 20;
            }
        });
        speeds.keySet().forEach(body -> { // what lies on another one is not on the ground of that
            for (Body under : by.keySet()) {
                if (!speeds.containsKey(under) && by.get(under) == by.get(body)) {
                    System.arraycopy(under.speed, 0, body.speed, 0, 3);
                    body.spin[1] = under.spin[1];
                }
            }
        });
        by.keySet().forEach(body -> body.ride = new double[] {body.speed[0], body.speed[2], body.spin[1]});
    }

    private static Body find(Sim sim, String name) {
        int number = sim.physical.number(name);
        return number < 0 ? null : sim.bodies[number];
    }

    private static void restore(Body body, JsonArray numbers) {
        double[][] to = {body.at, body.turn, body.speed, body.spin};
        int i = 0;
        for (double[] part : to) {
            for (int k = 0; k < part.length; k++) {
                part[k] = numbers.get(i++).getAsDouble();
            }
        }
        body.asleep = numbers.size() > i && numbers.get(i).getAsBoolean();
        body.ride = new double[] {body.speed[0], body.speed[2], body.spin[1]}; // what it lies on went as fast
        body.place();
        body.moved = true;
    }

    // ---------------------------------------------------------------- breaking

    /** Puts its pieces where it is, with its speed. */
    private void split(Sim sim, SceneEntry entry, Physical.Breakable breakable, double[] blast) {
        Physical physical = sim.physical;
        Physical.Part whole = physical.part(breakable.key());
        Body body = whole != null && whole.body() >= 0 ? sim.bodies[whole.body()] : null;
        double[] by = body == null ? carriedBy(sim, entry, breakable) : null;
        Map<Integer, Body> made = new LinkedHashMap<>();
        double volume = 0;
        for (int number : breakable.pieces()) {
            Body piece = body(sim, entry, physical.bodies().get(number), 1);
            if (piece != null) {
                made.put(number, piece);
                volume += piece.volume;
            }
        }
        for (Map.Entry<Integer, Body> one : made.entrySet()) {
            Physical.Shape shape = physical.bodies().get(one.getKey());
            Body piece = body(sim, entry, shape, Math.max(0.01, shape.mass() * one.getValue().volume / Math.max(volume, 1e-9)));
            if (body != null) {
                double[] at = body.carried(piece.home[0], piece.home[1], piece.home[2]);
                System.arraycopy(at, 0, piece.at, 0, 3);
                System.arraycopy(body.turn, 0, piece.turn, 0, 4);
                double x = at[0] - body.at[0], y = at[1] - body.at[1], z = at[2] - body.at[2];
                piece.speed[0] = body.speed[0] + body.spin[1] * z - body.spin[2] * y;
                piece.speed[1] = body.speed[1] + body.spin[2] * x - body.spin[0] * z;
                piece.speed[2] = body.speed[2] + body.spin[0] * y - body.spin[1] * x;
                System.arraycopy(body.spin, 0, piece.spin, 0, 3);
            } else if (by != null) {
                for (int k = 0; k < 3; k++) {
                    piece.at[k] = by[k * 4] * piece.home[0] + by[k * 4 + 1] * piece.home[1] + by[k * 4 + 2] * piece.home[2] + by[k * 4 + 3];
                }
                quaternion(by, piece.turn);
            }
            if (blast != null) { // away from the blow, a little
                double x = piece.at[0] - blast[0], y = piece.at[1] - blast[1], z = piece.at[2] - blast[2], l = Math.max(0.2, Math.sqrt(x * x + y * y + z * z)), v = blast[3];
                piece.speed[0] += x / l * v;
                piece.speed[1] += Math.abs(y / l) * v * 0.5;
                piece.speed[2] += z / l * v;
            }
            piece.shard = true;
            piece.place();
            put(sim, one.getKey(), piece, entry);
        }
        if (body != null) {
            take(sim, whole.body());
        }
    }

    /** What the animation or a script did to it since it was at rest, in the world: 3 rows of 4, or null if nothing. */
    private static double[] carriedBy(Sim sim, SceneEntry entry, Physical.Breakable breakable) {
        for (SceneModel.Instance instance : sim.model.instances()) {
            if (!instance.key().equals(breakable.key()) || breakable.pieces().isEmpty()) {
                continue;
            }
            float[] now = new float[16];
            sim.motion.matrix(instance, sim.model.animation(), 1, entry.playing() && sim.model.animation() != null ? sim.frame : -1, now);
            if (now[15] == 0) {
                return null;
            }
            double[] a = toWorld(entry, now), b = toWorld(entry, sim.physical.part(sim.physical.bodies().get(breakable.pieces().get(0)).name()).rest());
            double[] inverse = Body.invert(new double[] {b[0], b[1], b[2], b[4], b[5], b[6], b[8], b[9], b[10]});
            if (inverse == null) {
                return null;
            }
            double[] out = new double[12];
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 3; c++) {
                    out[r * 4 + c] = a[r * 4] * inverse[c] + a[r * 4 + 1] * inverse[3 + c] + a[r * 4 + 2] * inverse[6 + c];
                }
                out[r * 4 + 3] = a[r * 4 + 3] - out[r * 4] * b[3] - out[r * 4 + 1] * b[7] - out[r * 4 + 2] * b[11];
            }
            return out;
        }
        return null;
    }

    private static void quaternion(double[] m, double[] q) {
        double trace = m[0] + m[5] + m[10];
        if (trace > 0) {
            double s = Math.sqrt(trace + 1) * 2;
            q[3] = s / 4;
            q[0] = (m[9] - m[6]) / s;
            q[1] = (m[2] - m[8]) / s;
            q[2] = (m[4] - m[1]) / s;
        } else {
            int i = m[0] > m[5] && m[0] > m[10] ? 0 : m[5] > m[10] ? 1 : 2, j = (i + 1) % 3, k = (i + 2) % 3;
            double s = Math.sqrt(Math.max(1e-12, 1 + m[i * 5] - m[j * 5] - m[k * 5])) * 2;
            q[i] = s / 4;
            q[j] = (m[j * 4 + i] + m[i * 4 + j]) / s;
            q[k] = (m[k * 4 + i] + m[i * 4 + k]) / s;
            q[3] = (m[k * 4 + j] - m[j * 4 + k]) / s;
        }
        double l = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
        for (int n = 0; n < 4; n++) {
            q[n] = l > 1e-9 ? q[n] / l : n == 3 ? 1 : 0;
        }
    }

    /**
     * Breaks an object. False if it is broken already, or cannot be.
     *
     * @param blast where the blow comes from (x, y, z) and how fast the pieces leave it; or null
     */
    public boolean smash(String id, String name, double[] blast) {
        Sim sim = scenes.get(id);
        Physical.Breakable breakable = sim == null ? null : sim.physical.breakables().get(name);
        if (breakable == null || sim.built == null || sim.broken.containsKey(name)) {
            return false;
        }
        split(sim, sim.built, breakable, blast);
        sim.broken.put(name, 0);
        sim.motion.breaks(name); // or its pieces, for a tick, are shut in it and stop against its faces
        sim.worn.remove(name);
        sim.brokenChanged = true;
        double[] box = {1e30, 1e30, 1e30, -1e30, -1e30, -1e30};
        for (int number : breakable.pieces()) {
            if (sim.bodies[number] != null) {
                for (int k = 0; k < 3; k++) {
                    box[k] = Math.min(box[k], sim.bodies[number].box[k]);
                    box[k + 3] = Math.max(box[k + 3], sim.bodies[number].box[k + 3]);
                }
            }
        }
        if (box[0] < box[3]) {
            world.broke(sim.built.dimension(), box, breakable.sound());
            space(sim.built.dimension(), sim.physical.gravity).wakeNear(box, 0.5);
        }
        return true;
    }

    /** It is whole again, at its place. */
    public boolean mend(String id, String name) {
        Sim sim = scenes.get(id);
        if (sim == null || sim.broken.remove(name) == null) {
            return false;
        }
        Physical.Breakable breakable = sim.physical.breakables().get(name);
        for (int number : breakable.pieces()) {
            take(sim, number);
            sim.gone.remove(number);
        }
        Physical.Part whole = sim.physical.part(breakable.key());
        if (whole != null && whole.body() >= 0) {
            Physical.Shape shape = sim.physical.bodies().get(whole.body());
            Body body = body(sim, sim.built, shape, shape.mass());
            if (body != null) {
                put(sim, whole.body(), body, sim.built);
            }
        }
        sim.brokenChanged = true;
        return true;
    }

    /** A blow of a tool: several break it. Returns how much of it is left, from 1 to 0; or -1 if there is nothing to hit. */
    public double wear(String id, String name, double much, double[] from) {
        Sim sim = scenes.get(id);
        Physical.Breakable breakable = sim == null ? null : sim.physical.breakables().get(name);
        if (breakable == null || sim.built == null || sim.broken.containsKey(name)) {
            return -1;
        }
        double worn = sim.worn.merge(name, much, Double::sum);
        Physical.Part whole = sim.physical.part(breakable.key());
        if (whole != null && whole.body() >= 0 && sim.bodies[whole.body()] != null) {
            sim.bodies[whole.body()].wake();
        }
        if (worn >= breakable.strength() - 1e-6) {
            smash(id, name, new double[] {from[0], from[1], from[2], 1.5});
            return 0;
        }
        return 1 - worn / breakable.strength();
    }

    /** An explosion of this strength (4 is TNT): what is weak breaks, what is not held flies. */
    public void explode(String dimension, double x, double y, double z, double power) {
        for (Map.Entry<String, Sim> scene : List.copyOf(scenes.entrySet())) {
            Sim sim = scene.getValue();
            if (sim.built == null || !sim.built.dimension().equals(dimension)) {
                continue;
            }
            for (Physical.Breakable breakable : sim.physical.breakables().values()) {
                double[] box = sim.broken.containsKey(breakable.name()) ? null : bounds(sim, breakable);
                if (box == null) {
                    continue;
                }
                double dx = Math.max(0, Math.max(box[0] - x, x - box[3])), dy = Math.max(0, Math.max(box[1] - y, y - box[4])), dz = Math.max(0, Math.max(box[2] - z, z - box[5]));
                double felt = power * 1.5 * (1 - Math.sqrt(dx * dx + dy * dy + dz * dz) / (2 * power));
                if (felt >= breakable.strength() / 2) {
                    smash(scene.getKey(), breakable.name(), null);
                }
            }
        }
        Dynamics space = spaces.get(dimension);
        if (space != null) {
            space.explode(x, y, z, power);
        }
    }

    /** The box around a breakable object that is whole, where it is now; or null. */
    public double[] whole(String id, String name) {
        Sim sim = scenes.get(id);
        Physical.Breakable breakable = sim == null || sim.built == null || sim.paused || sim.broken.containsKey(name) ? null : sim.physical.breakables().get(name);
        return breakable == null ? null : bounds(sim, breakable);
    }

    /** The box around a breakable object, where it is now; or null. */
    private double[] bounds(Sim sim, Physical.Breakable breakable) {
        Physical.Part whole = sim.physical.part(breakable.key());
        if (whole != null && whole.body() >= 0) {
            return sim.bodies[whole.body()] == null ? null : sim.bodies[whole.body()].bounds();
        }
        for (SceneModel.Instance instance : sim.model.instances()) {
            SceneModel.Mesh mesh = instance.key().equals(breakable.key()) ? sim.model.mesh(instance.mesh()) : null;
            if (mesh == null) {
                continue;
            }
            float[] now = new float[16];
            sim.motion.matrix(instance, sim.model.animation(), 1, sim.built.playing() && sim.model.animation() != null ? sim.frame : -1, now);
            if (now[15] == 0) {
                return null;
            }
            double[] m = toWorld(sim.built, now), box = {1e30, 1e30, 1e30, -1e30, -1e30, -1e30};
            for (int i = 0; i < mesh.corners(); i++) {
                int o = i * SceneModel.CORNER;
                float x = mesh.data().getFloat(o), y = mesh.data().getFloat(o + 4), z = mesh.data().getFloat(o + 8);
                for (int k = 0; k < 3; k++) {
                    double v = at(m, k, x, y, z);
                    box[k] = Math.min(box[k], v);
                    box[k + 3] = Math.max(box[k + 3], v);
                }
            }
            return box;
        }
        return null;
    }

    /** The blocks of a place changed. */
    public void changed(String dimension, double x, double y, double z) {
        Dynamics space = spaces.get(dimension);
        if (space != null) {
            space.wakeNear(new double[] {x, y, z, x + 1, y + 1, z + 1}, 0.1);
        }
    }

    /** Something hits a body there, with so many newton seconds. True if there was one. */
    public boolean hit(String dimension, double x, double y, double z, double px, double py, double pz) {
        Dynamics space = spaces.get(dimension);
        Body best = null;
        for (Body body : space == null ? List.<Body>of() : space.bodies()) {
            double[] b = body.box;
            if (x > b[0] - 0.05 && x < b[3] + 0.05 && y > b[1] - 0.05 && y < b[4] + 0.05 && z > b[2] - 0.05 && z < b[5] + 0.05 && (best == null || body.reach < best.reach)) {
                best = body;
            }
        }
        if (best != null) {
            best.hit(x, y, z, px, py, pz);
        }
        return best != null;
    }

    // ---------------------------------------------------------------- every tick

    public void tick(long now) {
        long begin = System.nanoTime();
        Map<String, Sim> news;
        synchronized (arrived) {
            news = new LinkedHashMap<>(arrived);
            arrived.clear();
        }
        news.forEach((id, sim) -> {
            Sim old = scenes.remove(id);
            if (old != null) {
                empty(old);
            }
            if (sim != null) {
                sim.paused = edited.getOrDefault(id, false);
                scenes.put(id, sim);
            }
        });
        if (scenes.isEmpty()) {
            return;
        }
        ticks++;
        for (Map.Entry<String, Sim> scene : List.copyOf(scenes.entrySet())) {
            Sim sim = scene.getValue();
            SceneEntry entry = entries.apply(scene.getKey());
            SceneModel.Animation animation = sim.model.animation();
            sim.frame = animation == null ? 0 : (float) ((now + 1.0) / 20 * animation.fps % animation.frames);
            if (entry == null || !entry.placed() || sim.paused) {
                if (sim.built != null) {
                    reset(scene.getKey());
                }
                continue;
            }
            SceneEntry was = sim.built;
            if (was != null && (was.x() != entry.x() || was.y() != entry.y() || was.z() != entry.z() || was.yaw() != entry.yaw() || was.scale() != entry.scale()
                    || !was.dimension().equals(entry.dimension()))) {
                reset(scene.getKey()); // it was placed elsewhere
                was = null;
            }
            if (was == null && world.awake(entry.dimension(), entry.x(), entry.y(), entry.z()) && sim.hollows.values().stream().allMatch(java.util.concurrent.CompletableFuture::isDone)) {
                build(scene.getKey(), sim, entry);
            } else if (was != null) {
                sim.built = entry;
            }
            sim.vehicles.forEach((number, vehicle) -> {
                vehicle.driver.there = false;
                world.drive(scene.getKey(), sim.physical.bodies().get(number).name(), vehicle.driver);
                if (vehicle.driver.there && (vehicle.driver.ahead != 0 || vehicle.driver.side != 0 || vehicle.driver.brake)) {
                    vehicle.body.wake();
                }
            });
        }
        for (Map.Entry<String, Sim> scene : List.copyOf(scenes.entrySet())) {
            Sim sim = scene.getValue();
            for (Body body : sim.built == null ? new Body[0] : sim.bodies) {
                if (body != null) {
                    double[] load = world.load(scene.getKey(), body.name);
                    if (load != null) {
                        if (Math.abs(load[0] - body.full) > 0.004) {
                            body.wake();
                        }
                        body.full = body.asleep ? body.full : load[0]; // a slow leak wakes it in the end
                        // of a shape that keeps its hollow, that hollow is air
                        body.hollow = body.parts.length > 1 ? load[1] * 1.15 : 0;
                        body.water = new double[] {load[2], load[3], load[4]};
                    }
                }
                if (body != null && !body.asleep && world.wrecks(scene.getKey(), body.name)) {
                    wreck(scene.getKey(), sim.built.dimension(), body);
                }
            }
        }
        spaces.forEach((dimension, space) -> {
            Dynamics.World there = there(dimension);
            List<Body> held = new ArrayList<>();
            for (Body body : space.bodies()) {
                if (!body.asleep && !world.awake(dimension, body.at[0], body.at[1], body.at[2])) {
                    body.asleep = true; // until someone comes back
                    held.add(body);
                    double[] moved = body.aboard ? world.carry(dimension, body.box) : null;
                    if (moved != null) { // what it lies on goes on without anyone
                        for (int k = 0; k < 3; k++) {
                            body.at[k] += moved[k];
                        }
                        double half = Math.toRadians(-moved[3]) / 2, s = Math.sin(half), c = Math.cos(half), x = body.turn[0], y = body.turn[1], z = body.turn[2], w = body.turn[3];
                        body.turn[0] = c * x + s * z;
                        body.turn[1] = c * y + s * w;
                        body.turn[2] = c * z - s * x;
                        body.turn[3] = c * w - s * y;
                        body.place();
                        body.moved = true;
                    }
                }
            }
            if (space.bodies().stream().anyMatch(body -> body.asleep)) {
                world.movers(dimension, box -> space.wakeNear(box, 0.1));
            }
            space.tick(there);
            if (ticks % CHECK_EVERY == 0) {
                space.check(there);
            }
            held.forEach(body -> body.asleep = false);
        });
        for (Map.Entry<String, Sim> scene : List.copyOf(scenes.entrySet())) {
            Sim sim = scene.getValue();
            if (sim.built != null) {
                after(scene.getKey(), sim);
            }
        }
        struck.clear();
        if (ticks % SAVE_EVERY == 0) {
            save();
        }
        cost = (System.nanoTime() - begin) / 1e6;
    }

    private final Narrow narrow = new Narrow();

    /** The blocks that a body will meet during this tick break, as long as it has the energy: it is slowed by that. */
    private void wreck(String id, String dimension, Body body) {
        double fast = Math.sqrt(body.speed[0] * body.speed[0] + body.speed[1] * body.speed[1] + body.speed[2] * body.speed[2]);
        if (fast < 1.5) {
            return;
        }
        double energy = 0.5 * body.mass * fast * fast, all = energy;
        int steps = Math.clamp((int) Math.ceil(fast / 20 / 0.4), 1, 10);
        Set<Long> seen = new HashSet<>();
        double[] b = body.box;
        boolean holds = false;
        for (int step = 1; step <= steps && !holds; step++) {
            double t = (double) step / steps / 20 * 1.15, dx = body.speed[0] * t, dy = body.speed[1] * t, dz = body.speed[2] * t;
            int x0 = (int) Math.floor(b[0] + dx), x1 = (int) Math.floor(b[3] + dx), y0 = (int) Math.floor(b[1] + dy), y1 = (int) Math.floor(b[4] + dy), z0 = (int) Math.floor(b[2] + dz),
                    z1 = (int) Math.floor(b[5] + dz);
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        if (seen.contains(((long) x & 0x3FFFFFF) << 38 | ((long) y & 0xFFF) << 26 | z & 0x3FFFFFF)) {
                            continue;
                        }
                        Posed block = Posed.still(Hull.box(x - dx, y - dy, z - dz, x + 1 - dx, y + 1 - dy, z + 1 - dz));
                        boolean touches = body.parts.length == 0 && narrow.ball(body.at, body.radius, block, 0.01, false);
                        for (Posed part : body.parts) {
                            touches = touches || narrow.solids(part, block, 0.01, false);
                        }
                        if (!touches) {
                            continue;
                        }
                        seen.add(((long) x & 0x3FFFFFF) << 38 | ((long) y & 0xFFF) << 26 | z & 0x3FFFFFF);
                        // what it goes towards, not what it rolls on
                        double tx = Math.clamp(body.at[0], x - dx, x + 1 - dx) - body.at[0], ty = Math.clamp(body.at[1], y - dy, y + 1 - dy) - body.at[1],
                                tz = Math.clamp(body.at[2], z - dz, z + 1 - dz) - body.at[2], far = Math.sqrt(tx * tx + ty * ty + tz * tz);
                        double into = far < 1e-6 ? fast : (body.speed[0] * tx + body.speed[1] * ty + body.speed[2] * tz) / far;
                        if (into < 1.5) {
                            continue;
                        }
                        double took = world.wreck(id, body.name, dimension, x, y, z, Math.min(energy, 0.5 * body.mass * into * into), body.speed);
                        if (took == Double.POSITIVE_INFINITY) {
                            holds = true; // it stops there, as against any wall
                        } else {
                            energy -= took;
                        }
                    }
                }
            }
        }
        if (energy < all) {
            double keep = Math.sqrt(Math.max(energy, 0) / all);
            for (int k = 0; k < 3; k++) {
                body.speed[k] *= keep;
            }
            body.blow = Math.max(body.blow, body.mass * fast * (1 - keep));
            struck.merge(body, fast, Math::max);
        }
    }

    /** Bodies that broke something during this tick, and how fast they were. */
    private final Map<Body, Double> struck = new java.util.IdentityHashMap<>();

    private Dynamics.World there(String dimension) {
        return new Dynamics.World() {
            @Override
            public void around(double[] box, Surroundings into) {
                world.around(dimension, box, into);
                world.meshes(dimension, box, into);
            }

            @Override
            public double water(double x, double y, double z, double[] flow) {
                return world.water(dimension, x, y, z, flow);
            }
        };
    }

    /** What breaks in its fall, what is mended, what is gone; and tells it. */
    private void after(String id, Sim sim) {
        double bottom = world.bottom(sim.built.dimension());
        for (int i = 0; i < sim.bodies.length; i++) {
            if (sim.bodies[i] != null && sim.bodies[i].at[1] < bottom) {
                take(sim, i);
                sim.gone.add(i);
            }
        }
        for (Physical.Breakable breakable : sim.physical.breakables().values()) {
            Physical.Part whole = sim.physical.part(breakable.key());
            Body body = whole != null && whole.body() >= 0 ? sim.bodies[whole.body()] : null;
            Integer since = sim.broken.get(breakable.name());
            if (since == null && breakable.falls() && body != null && body.blow / body.mass > 1.5 + breakable.strength() * 1.6) {
                smash(id, breakable.name(), null);
            } else if (since != null) {
                sim.broken.put(breakable.name(), since + 1);
                if (breakable.mends() > 0 && since > breakable.mends() * 20) {
                    mend(id, breakable.name());
                } else if (breakable.cleans() > 0 && since > breakable.cleans() * 20) {
                    for (int number : breakable.pieces()) {
                        if (sim.bodies[number] != null) {
                            take(sim, number);
                            sim.gone.add(number);
                            sim.brokenChanged = true;
                        }
                    }
                }
            }
        }
        for (int i = 0; i < sim.bodies.length; i++) {
            Body body = sim.bodies[i];
            double hit = body == null ? 0 : Math.max(body.blow / body.mass, struck.getOrDefault(body, 0.0));
            if (hit > 4 && world.wrecks(id, body.name) && world.landed(id, body.name, sim.built.dimension(), body.at.clone(), hit)) {
                Physical.Breakable whole = sim.physical.breakables().get(body.name);
                if (whole != null) {
                    smash(id, body.name, new double[] {body.at[0], body.at[1] - 1, body.at[2], 9});
                } else {
                    take(sim, i);
                    sim.gone.add(i);
                }
                sim.brokenChanged = true;
            }
        }
        boolean any = sim.brokenChanged;
        for (Body body : sim.bodies) {
            any |= body != null && body.moved;
        }
        if (any) {
            Message message = state(id, sim, false);
            sim.motion.falls(message);
            world.send(message);
            sim.brokenChanged = false;
        }
    }

    /** See {@link Motion#falls}. */
    private Message state(String id, Sim sim, boolean all) {
        JsonObject json = Message.json("scene_physics");
        json.addProperty("id", id);
        json.addProperty("mark", sim.physical.mark);
        if (all) {
            json.addProperty("full", true);
        }
        if (all || sim.brokenChanged) {
            JsonArray broken = new JsonArray();
            sim.broken.keySet().forEach(broken::add);
            json.add("broken", broken);
        }
        ByteBuffer data = ByteBuffer.allocate(sim.bodies.length * 32).order(ByteOrder.LITTLE_ENDIAN);
        JsonObject aboard = new JsonObject(), places = new JsonObject(), wheels = new JsonObject();
        SceneEntry entry = sim.built;
        for (int i = 0; i < sim.bodies.length && entry != null; i++) {
            Body body = sim.bodies[i];
            if (sim.gone.contains(i) && (all || sim.brokenChanged)) {
                data.putInt(i).putFloat(0).putFloat(0).putFloat(-1e6F).putFloat(0).putFloat(0).putFloat(0).putFloat(1);
            }
            if (body == null || !all && !body.moved) {
                continue;
            }
            // x' = R (x - home) + at, in the axes of the scene: its rotation keeps its angle, around the turned axis
            double angle = Math.toRadians(-entry.yaw()), cos = Math.cos(angle), sin = Math.sin(angle);
            double qx = body.turn[0], qy = body.turn[1], qz = body.turn[2], w = body.turn[3];
            double ax = cos * qx - sin * qz, az = sin * qx + cos * qz; // to the scene, still Y up
            double[] q = {ax, -az, qy, w}; // Blender's axes
            double[] home = toScene(entry, body.home), at = toScene(entry, body.at), r = new double[9];
            Body.matrix(q, r);
            Vehicle vehicle = sim.vehicles.get(i);
            if (vehicle != null) {
                JsonArray numbers = new JsonArray();
                for (int one = 0; one < vehicle.up.length; one++) {
                    numbers.add(Math.round(vehicle.up[one] / entry.scale() * 1e4) / 1e4F);
                    numbers.add(Math.round(vehicle.turn[one] * 1e4) / 1e4F);
                    numbers.add(Math.round(vehicle.rolled[one] * 1e3) / 1e3F);
                }
                wheels.add(String.valueOf(i), numbers);
            }
            data.putInt(i);
            for (int k = 0; k < 3; k++) {
                data.putFloat((float) (at[k] - r[k * 3] * home[0] - r[k * 3 + 1] * home[1] - r[k * 3 + 2] * home[2]));
            }
            data.putFloat((float) q[0]).putFloat((float) q[1]).putFloat((float) q[2]).putFloat((float) q[3]);
            if (body.carrier != null && body.carrier.startsWith(id + "|")) {
                String carrier = body.carrier.substring(id.length() + 1);
                aboard.addProperty(String.valueOf(i), carrier);
                if (!places.has(carrier)) {
                    JsonArray place = new JsonArray();
                    for (double v : sim.motion.carrying(carrier, sim.model.animation(), 1, entry.playing() && sim.model.animation() != null ? sim.frame : -1)) {
                        place.add((float) v);
                    }
                    places.add(carrier, place);
                }
            }
        }
        if (aboard.size() > 0) { // the players see what moves at a moment of their own: these stay on it
            json.add("places", places);
            json.add("aboard", aboard);
        }
        if (wheels.size() > 0) {
            json.add("wheels", wheels);
        }
        return Message.of(json, java.util.Arrays.copyOf(data.array(), data.position()));
    }

    private static double[] toScene(SceneEntry entry, double[] p) {
        return Motion.turnToScene(entry, new double[] {p[0] - entry.x(), p[1] - entry.y(), p[2] - entry.z()});
    }

    // ---------------------------------------------------------------- others

    /** For someone who comes later. */
    public void join(java.util.function.Consumer<Message> to) {
        scenes.forEach((id, sim) -> to.accept(state(id, sim, true)));
    }

    /** What is broken in a scene, and how many bodies it has: for the tests. */
    public Set<String> broken(String id) {
        return scenes.containsKey(id) ? scenes.get(id).broken.keySet() : Set.of();
    }

    /** Where a body is, in the world; or null. */
    public double[] place(String id, String name) {
        Sim sim = scenes.get(id);
        Body body = sim == null ? null : find(sim, name);
        return body == null ? null : new double[] {body.at[0], body.at[1], body.at[2], body.asleep ? 1 : 0};
    }

    /** How much what was its top still looks up: 1 when it does, -1 upside down. For what was not turned in Blender. */
    public double upright(String id, String name) {
        Sim sim = scenes.get(id);
        Body body = sim == null ? null : find(sim, name);
        return body == null ? 0 : body.rotation[4];
    }

    public int count() {
        return dimensions.size();
    }

    public void save() {
        scenes.forEach((id, sim) -> {
            SceneEntry entry = entries.apply(id);
            if (entry == null || sim.built == null || entry.revision() == 0) {
                return;
            }
            JsonObject json = new JsonObject(), bodies = new JsonObject(), broken = new JsonObject();
            json.addProperty("revision", entry.revision());
            json.addProperty("mark", sim.physical.mark);
            for (Body body : sim.bodies) {
                if (body != null) {
                    JsonArray numbers = new JsonArray();
                    for (double[] part : new double[][] {body.at, body.turn, body.speed, body.spin}) {
                        for (double v : part) {
                            numbers.add(Math.round(v * 1e6) / 1e6);
                        }
                    }
                    numbers.add(body.asleep);
                    bodies.add(body.name, numbers);
                }
            }
            sim.broken.forEach(broken::addProperty);
            JsonArray gone = new JsonArray();
            sim.gone.forEach(number -> gone.add(sim.physical.bodies().get(number).name()));
            json.add("bodies", bodies);
            json.add("broken", broken);
            json.add("gone", gone);
            try {
                Path file = files.apply(id);
                Files.createDirectories(file.getParent());
                Files.writeString(file, json.toString());
            } catch (IOException e) {
                log.accept("Where the objects lie is not saved: " + e);
            }
        });
    }
}
