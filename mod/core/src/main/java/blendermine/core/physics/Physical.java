package blendermine.core.physics;

import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What falls, rolls and breaks in a scene (extras "physics" and "breakable", see {@code physics.py}), as the server simulates
 * it and as the clients are told of it: both number the bodies the same way.
 */
public final class Physical {
    /**
     * An instance that is on a body.
     *
     * @param body   a name of {@link #bodies}
     * @param rest   where the instance is before anything moved, as Blender writes it
     * @param broken the breakable object it belongs to, or ""
     * @param piece  it is only there once that is broken; otherwise only as long as it is not
     * @param wheel  which wheel of a vehicle it is, or -1
     */
    public record Part(int body, float[] rest, String broken, boolean piece, int wheel) {}

    /** A wheel, in the axes of the scene: its middle, and the instances it is made of. */
    public record Wheel(List<String> keys, double[] at, double radius, boolean steers, boolean drives) {}

    /**
     * A body that one drives.
     *
     * @param front where it looks, in the axes of the scene
     * @param seats places where one sits, in the axes of the scene
     */
    public record Ride(Vehicle.Settings settings, List<Wheel> wheels, double[] front, List<double[]> seats) {}

    /** @param shape BOX, SPHERE, CAPSULE, CYLINDER, CONE, HULL, HOLLOW (as its mesh is) or COMPOUND (what belongs to it); @param key the instance that gives its shape */
    public record Shape(String name, String key, String shape, double mass, double friction, double bounce, double linear, double angular, int groups, String piece) {}

    /**
     * @param places in the axes of the scene, x, y, z each
     * @param axes   when it is more than places held together: its three directions; and what happens along and around them
     */
    public record Bond(String a, String b, List<double[]> places, double breaks, boolean touch, double[] axes, Rig.Way[] ways) {}

    /**
     * @param strength 1 is glass, 3 is wood, 10 is stone
     * @param mends    seconds after which it is whole again, or 0
     * @param cleans   seconds after which its pieces are gone, or 0
     */
    public record Breakable(String name, String key, double strength, boolean falls, double mends, double cleans, String sound, List<Integer> pieces) {}

    private final List<Shape> bodies = new ArrayList<>();
    private final Map<String, Integer> numbers = new HashMap<>();
    private final Map<String, Part> parts = new HashMap<>();
    private final List<Bond> bonds = new ArrayList<>();
    private final Map<Integer, Ride> rides = new LinkedHashMap<>();
    private final Map<String, Breakable> breakables = new LinkedHashMap<>();
    public final double gravity;
    /** The same for the same bodies in the same order: a number of body means nothing without it. */
    public final int mark;

    /** Each may be null. */
    public Physical(Message physics, Message breakable) {
        gravity = physics == null ? 9.81 : physics.number("gravity", 9.81F);
        if (physics != null) {
            for (JsonElement element : physics.json.getAsJsonArray("bodies")) {
                JsonObject b = element.getAsJsonObject();
                int number = add(new Shape(b.get("name").getAsString(), b.get("key").getAsString(), b.get("shape").getAsString(), b.get("mass").getAsDouble(),
                        b.get("friction").getAsDouble(), b.get("bounce").getAsDouble(), b.get("linear").getAsDouble(), b.get("angular").getAsDouble(),
                        b.get("groups").getAsInt(), ""));
                b.getAsJsonObject("parts").entrySet().forEach(part -> parts.put(part.getKey(), new Part(number, matrix(part.getValue().getAsJsonArray()), "", false, -1)));
                if (b.has("vehicle")) {
                    ride(number, b.getAsJsonObject("vehicle"));
                }
            }
            for (JsonElement element : physics.json.getAsJsonArray("bonds")) {
                JsonObject b = element.getAsJsonObject();
                List<double[]> places = new ArrayList<>();
                b.getAsJsonArray("places").forEach(p -> places.add(new double[] {p.getAsJsonArray().get(0).getAsDouble(), p.getAsJsonArray().get(1).getAsDouble(),
                        p.getAsJsonArray().get(2).getAsDouble()}));
                bonds.add(new Bond(b.get("a").getAsString(), b.get("b").getAsString(), places, b.get("breaks").getAsDouble(), b.get("touch").getAsBoolean(),
                        b.has("axes") ? numbers(b.getAsJsonArray("axes")) : null, b.has("ways") ? ways(b.getAsJsonArray("ways")) : null));
            }
        }
        if (breakable != null) {
            for (JsonElement element : breakable.json.getAsJsonArray("objects")) {
                JsonObject b = element.getAsJsonObject();
                String name = b.get("name").getAsString();
                List<Integer> pieces = new ArrayList<>();
                float[] rest = matrix(b.getAsJsonArray("rest"));
                for (JsonElement piece : b.getAsJsonArray("pieces")) {
                    String key = piece.getAsString();
                    int number = add(new Shape(key, key, "HULL", b.get("mass").getAsDouble(), b.get("friction").getAsDouble(), b.get("bounce").getAsDouble(), 0.04, 0.1, 1, name));
                    pieces.add(number);
                    parts.put(key, new Part(number, rest, name, true, -1));
                }
                for (JsonElement key : b.getAsJsonArray("keys")) {
                    Part known = parts.get(key.getAsString());
                    parts.put(key.getAsString(), new Part(known == null ? -1 : known.body, known == null ? null : known.rest, name, false, known == null ? -1 : known.wheel));
                }
                breakables.put(name, new Breakable(name, b.get("key").getAsString(), b.get("strength").getAsDouble(), b.get("falls").getAsBoolean(), b.get("mends").getAsDouble(),
                        b.get("cleans").getAsDouble(), b.get("sound").getAsString(), List.copyOf(pieces)));
            }
        }
        mark = numbers.hashCode() * 31 + bodies.size();
    }

    private void ride(int number, JsonObject v) {
        List<Wheel> wheels = new ArrayList<>();
        for (JsonElement element : v.getAsJsonArray("wheels")) {
            JsonObject w = element.getAsJsonObject();
            List<String> keys = new ArrayList<>();
            for (JsonElement key : w.getAsJsonArray("keys")) {
                Part known = parts.get(key.getAsString());
                if (known != null) {
                    parts.put(key.getAsString(), new Part(known.body, known.rest, known.broken, known.piece, wheels.size()));
                    keys.add(key.getAsString());
                }
            }
            wheels.add(new Wheel(keys, numbers(w.getAsJsonArray("at")), Math.max(0.05, w.get("radius").getAsDouble()), w.get("steers").getAsBoolean(), w.get("drives").getAsBoolean()));
        }
        List<double[]> seats = new ArrayList<>();
        v.getAsJsonArray("seats").forEach(seat -> seats.add(numbers(seat.getAsJsonArray())));
        rides.put(number, new Ride(new Vehicle.Settings(v.get("kind").getAsString().equals("plane"), Math.clamp(v.get("speed").getAsDouble(), 1, 55),
                Math.clamp(v.get("power").getAsDouble(), 0.1, 60), Math.clamp(v.get("grip").getAsDouble(), 0.05, 4), Math.clamp(v.get("travel").getAsDouble(), 0.03, 2),
                v.get("steer").getAsDouble()), List.copyOf(wheels), numbers(v.getAsJsonArray("front")), List.copyOf(seats)));
    }

    private static double[] numbers(JsonArray array) {
        double[] out = new double[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsDouble();
        }
        return out;
    }

    /** Each: low, high, stiffness, damping, and speed and strength of a motor if it has one. */
    private static Rig.Way[] ways(JsonArray array) {
        Rig.Way[] out = new Rig.Way[6];
        for (int i = 0; i < 6; i++) {
            double[] w = numbers(array.get(i).getAsJsonArray());
            out[i] = new Rig.Way(w[0], w[1], w[2], w[3], w.length > 5 ? w[4] : Double.NaN, w.length > 5 ? w[5] : 0);
        }
        return out;
    }

    /** By number of body. */
    public Map<Integer, Ride> rides() {
        return rides;
    }

    private int add(Shape body) {
        numbers.put(body.name, bodies.size());
        bodies.add(body);
        return bodies.size() - 1;
    }

    private static float[] matrix(JsonArray array) {
        float[] out = new float[16];
        for (int i = 0; i < 16; i++) {
            out[i] = array.get(i).getAsFloat();
        }
        return out;
    }

    public List<Shape> bodies() {
        return bodies;
    }

    public int number(String name) {
        return numbers.getOrDefault(name, -1);
    }

    public List<Bond> bonds() {
        return bonds;
    }

    public Map<String, Breakable> breakables() {
        return breakables;
    }

    /** Null if the instance neither falls nor breaks. */
    public Part part(String key) {
        return parts.get(key);
    }

    /** The breakable object an instance is of, while it is whole; or null. */
    public Breakable whole(String key) {
        Part part = parts.get(key);
        return part == null || part.piece || part.broken.isEmpty() ? null : breakables.get(part.broken);
    }

    public boolean empty() {
        return parts.isEmpty();
    }
}
