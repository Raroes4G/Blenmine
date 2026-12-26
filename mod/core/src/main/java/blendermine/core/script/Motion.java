package blendermine.core.script;

import blendermine.core.link.Message;
import blendermine.core.physics.Physical;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Where the scripts of a scene put its objects: what each one did since Blender, now and a tick ago, and the point of
 * the timeline it shows. The same on the server, which runs the scripts, and on the clients, which are told.
 */
public final class Motion {
    private static final double[] STILL = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
    /** Ticks a client may be behind before it skips some. */
    private static final int LATE = 3;

    private static final class Track {
        double[] before = STILL, now = STILL;
        /** Has its own place in the timeline. */
        boolean plays;
        float at, rate, first, last;
        boolean loops;
        /** Of a body: what moves under it, and where that was when it was where it is said to be (see {@link Motion#carrying}). */
        String carrier;
        double[] under, underNow;
        /** Of the wheels of a vehicle: how far up, how much turned to the side, how much rolled; three numbers each. */
        float[] wheelsBefore, wheels;

        float wrap(float at) {
            if (loops && last > first) {
                float span = last - first;
                return first + (((at - first) % span) + span) % span;
            }
            return Math.min(Math.max(at, first), last);
        }
    }

    /** A place on an object, taken by an entity of the game. */
    public record Seat(String object, int index) {}

    private SceneScripts scripts;
    private final Map<String, Track> tracks = new HashMap<>();
    private final Map<Integer, Seat> seats = new HashMap<>();
    private final Deque<JsonArray> waiting = new ArrayDeque<>();
    /** What falls and breaks, where the simulation of the server has it: by number of body. */
    private Physical physical;
    private Track[] falling = new Track[0];
    private final Set<String> broken = new HashSet<>();
    private volatile int breaks;
    private final Deque<Message> fallen = new ArrayDeque<>();
    /** What came about bodies that are not known yet. */
    private final List<Message> early = new java.util.ArrayList<>();
    private int earlyMark;

    /** The scene has these scripts now; null for none. */
    public synchronized void scripts(SceneScripts scripts) {
        if (scripts == this.scripts) {
            return;
        }
        this.scripts = scripts;
        prepare();
    }

    /** The scene has these bodies now; null for none. */
    public synchronized void physical(Physical physical) {
        if (physical != this.physical) {
            this.physical = physical;
            falling = new Track[physical == null ? 0 : physical.bodies().size()];
            broken.clear();
            breaks++;
            if (physical != null && physical.mark == earlyMark) {
                early.forEach(this::falls); // the news came before the scene
            }
            early.clear();
        }
    }

    public Physical physical() {
        return physical;
    }

    public SceneScripts scripts() {
        return scripts;
    }

    /** What has a script waits for it, rather than playing the timeline of the scene. */
    private void prepare() {
        if (scripts != null) {
            for (SceneScripts.Item item : scripts.items()) {
                if (!item.script().isEmpty()) {
                    tracks.computeIfAbsent(item.name(), name -> new Track()).plays = true;
                }
            }
        }
    }

    /** Everything is again as in Blender. */
    public synchronized void reset() {
        tracks.clear();
        seats.clear();
        waiting.clear();
        fallen.clear();
        broken.clear();
        breaks++;
        early.clear();
        java.util.Arrays.fill(falling, null);
        prepare();
    }

    // ---------------------------------------------------------------- news

    /** What the scripts moved during a tick, for the next {@link #advance}. */
    public synchronized void push(JsonArray items) {
        waiting.add(items);
        while (waiting.size() > LATE) {
            apply(waiting.poll());
        }
    }

    /** What the scripts moved in this very tick. */
    public synchronized void now(JsonArray items) {
        apply(items);
    }

    /** Where the simulation of the server has the bodies, for the next {@link #advance}; see {@link #falls}. */
    public synchronized void push(Message message) {
        fallen.add(message);
        while (fallen.size() > LATE) {
            falls(fallen.poll());
        }
    }

    /**
     * What a message says at once: {@code broken}, the names of all that is broken (if it changed), and for each body that moved
     * its number, then how it moved since the start in the axes of the scene: x, y, z, and a turn x, y, z, w.
     */
    public synchronized void falls(Message message) {
        int mark = message.integer("mark");
        if (physical == null || physical.mark != mark) {
            if (mark != earlyMark || message.flag("full")) {
                early.clear();
                earlyMark = mark;
            }
            if (early.size() < 2000) {
                early.add(message);
            }
            return;
        }
        if (message.flag("full")) {
            java.util.Arrays.fill(falling, null); // all of it follows; what does not is at its place
        }
        if (message.json.has("broken")) {
            Set<String> now = new HashSet<>();
            message.json.getAsJsonArray("broken").forEach(name -> now.add(name.getAsString()));
            if (broken.retainAll(now) | broken.addAll(now)) {
                breaks++;
            }
        }
        JsonObject aboard = message.json.getAsJsonObject("aboard"), places = message.json.getAsJsonObject("places");
        ByteBuffer data = message.blob();
        JsonObject rolling = message.json.getAsJsonObject("wheels");
        while (data.remaining() >= 32) {
            int number = data.getInt();
            double x = data.getFloat(), y = data.getFloat(), z = data.getFloat(), a = data.getFloat(), b = data.getFloat(), c = data.getFloat(), w = data.getFloat();
            if (number < 0 || number >= falling.length) {
                continue;
            }
            JsonElement carrier = aboard == null ? null : aboard.get(String.valueOf(number));
            Track track = falling[number];
            boolean fresh = track == null;
            if (fresh) {
                track = falling[number] = new Track();
            }
            track.now = new double[] {1 - 2 * (b * b + c * c), 2 * (a * b - c * w), 2 * (a * c + b * w), x, 2 * (a * b + c * w), 1 - 2 * (a * a + c * c), 2 * (b * c - a * w), y,
                    2 * (a * c - b * w), 2 * (b * c + a * w), 1 - 2 * (a * a + b * b), z};
            if (rolling != null && rolling.has(String.valueOf(number))) {
                JsonArray numbers = rolling.getAsJsonArray(String.valueOf(number));
                track.wheels = new float[numbers.size()];
                for (int i = 0; i < track.wheels.length; i++) {
                    track.wheels[i] = numbers.get(i).getAsFloat();
                }
                track.wheelsBefore = track.wheelsBefore == null || track.wheelsBefore.length != track.wheels.length ? track.wheels : track.wheelsBefore;
            }
            if (carrier == null) {
                track.carrier = null;
            } else {
                double[] place = SceneScripts.numbers(places.getAsJsonArray(carrier.getAsString()));
                if (!carrier.getAsString().equals(track.carrier)) {
                    track.under = place;
                }
                track.carrier = carrier.getAsString();
                track.underNow = place;
            }
            if (fresh && !physical.bodies().get(number).piece().isEmpty()) {
                track.before = track.now; // it was not there: it does not fly to its place
            }
        }
    }

    /** It broke just now, before any message says so: the whole object holds its pieces no more. */
    public synchronized void breaks(String name) {
        if (broken.add(name)) {
            breaks++;
        }
    }

    /** Another number once something broke or is whole again: where things are was worked out for nothing, even in the same tick. */
    public int breaks() {
        return breaks;
    }

    public synchronized boolean isBroken(String name) {
        return broken.contains(name);
    }

    /** It is on a body that falls, or a piece: it is no ground for the others. */
    public synchronized boolean falls(String key) {
        Physical.Part part = physical == null ? null : physical.part(key);
        return part != null && part.body() >= 0;
    }

    /** A tick of the game. */
    public synchronized void advance() {
        for (Track track : falling) {
            if (track != null) {
                track.before = track.now;
                track.under = track.underNow;
                track.wheelsBefore = track.wheels;
            }
        }
        if (!fallen.isEmpty()) {
            falls(fallen.poll());
        }
        for (Track track : tracks.values()) {
            track.before = track.now;
            if (track.rate != 0) {
                track.at = track.wrap(track.at + track.rate);
            }
        }
        JsonArray items = waiting.poll();
        if (items != null) {
            apply(items);
        }
    }

    private void apply(JsonArray items) {
        for (JsonElement element : items) {
            JsonObject item = element.getAsJsonObject();
            Track track = tracks.computeIfAbsent(item.get("o").getAsString(), name -> new Track());
            if (item.has("m")) {
                double[] matrix = SceneScripts.numbers(item.getAsJsonArray("m"));
                if (matrix.length == 12) {
                    track.now = matrix;
                }
            }
            if (item.has("a")) {
                double[] a = SceneScripts.numbers(item.getAsJsonArray("a"));
                track.plays = true;
                track.at = (float) a[0];
                track.rate = (float) a[1];
                track.first = (float) a[2];
                track.last = (float) a[3];
                track.loops = a[4] != 0;
            }
        }
    }

    /** Everything, for someone who comes later. */
    public synchronized JsonArray snapshot() {
        JsonArray out = new JsonArray();
        tracks.forEach((name, track) -> {
            JsonObject item = new JsonObject();
            item.addProperty("o", name);
            if (track.now != STILL) {
                JsonArray matrix = new JsonArray();
                for (double v : track.now) {
                    matrix.add(v);
                }
                item.add("m", matrix);
            }
            if (track.plays) {
                JsonArray a = new JsonArray();
                for (float v : new float[] {track.at, track.rate, track.first, track.last, track.loops ? 1 : 0}) {
                    a.add(v);
                }
                item.add("a", a);
            }
            out.add(item);
        });
        return out;
    }

    // ---------------------------------------------------------------- seats

    public synchronized void seats(Map<Integer, Seat> now) {
        seats.clear();
        seats.putAll(now);
    }

    /** Where an entity that is a seat is, in the world, and how much it turned since the tick before, in degrees; or null. */
    public synchronized double[] seat(SceneEntry entry, int entity) {
        Seat seat = seats.get(entity);
        int vehicle = seat == null || physical == null ? -1 : physical.number(seat.object);
        if (vehicle >= 0 && physical.rides().containsKey(vehicle)) {
            List<double[]> places = physical.rides().get(vehicle).seats();
            double[] at = places.get(Math.min(seat.index, places.size() - 1)), now = falling[vehicle] == null ? STILL : falling[vehicle].now,
                    was = falling[vehicle] == null ? STILL : falling[vehicle].before, out = world(entry, moved(now, at));
            // in a plane, one looks where one wants to go: the plane does not turn the eyes
            double turn = physical.rides().get(vehicle).settings().plane() ? 0 : Math.toDegrees(Math.atan2(was[4], was[0]) - Math.atan2(now[4], now[0]));
            return new double[] {out[0], out[1], out[2], turn > 180 ? turn - 360 : turn < -180 ? turn + 360 : turn};
        }
        SceneScripts.Item item = seat == null || scripts == null ? null : scripts.item(seat.object);
        if (item == null || item.bounds() == null) {
            return null;
        }
        double[] at = place(item, seat.index), matrix = new double[12], old = new double[12];
        total(item.name(), 1, matrix);
        total(item.name(), 0, old);
        double[] out = world(entry, moved(matrix, at));
        // the turn around the vertical, as Minecraft counts: the other way
        double turn = Math.toDegrees(Math.atan2(old[4], old[0]) - Math.atan2(matrix[4], matrix[0]));
        return new double[] {out[0], out[1], out[2], turn > 180 ? turn - 360 : turn < -180 ? turn + 360 : turn};
    }

    /** How many may sit on an object: 0 if nobody can. */
    public synchronized int places(String object) {
        Physical.Ride ride = physical == null ? null : physical.rides().get(physical.number(object));
        SceneScripts.Item item = scripts == null ? null : scripts.item(object);
        return ride != null ? ride.seats().size() : item == null || item.bounds() == null ? 0 : Math.max(1, item.seats().size());
    }

    private static double[] place(SceneScripts.Item item, int index) {
        if (index < item.seats().size()) {
            return item.seats().get(index);
        }
        double[] b = item.bounds();
        return new double[] {(b[0] + b[3]) / 2, (b[1] + b[4]) / 2, b[5]};
    }

    /** The middle of an object and its children, in the world. */
    public synchronized double[] middle(SceneEntry entry, SceneScripts.Item item) {
        double[] b = item.bounds(), matrix = new double[12];
        total(item.name(), 1, matrix);
        return world(entry, moved(matrix, new double[] {(b[0] + b[3]) / 2, (b[1] + b[4]) / 2, (b[2] + b[5]) / 2}));
    }

    static double[] moved(double[] m, double[] p) {
        return new double[] {m[0] * p[0] + m[1] * p[1] + m[2] * p[2] + m[3], m[4] * p[0] + m[5] * p[1] + m[6] * p[2] + m[7],
                m[8] * p[0] + m[9] * p[1] + m[10] * p[2] + m[11]};
    }

    /** From a scene to the world. */
    public static double[] world(SceneEntry entry, double[] p) {
        double angle = Math.toRadians(-entry.yaw()), cos = Math.cos(angle) * entry.scale(), sin = Math.sin(angle) * entry.scale();
        double x = p[0], y = p[2], z = -p[1];
        return new double[] {entry.x() + cos * x + sin * z, entry.y() + entry.scale() * y, entry.z() - sin * x + cos * z};
    }

    /** A direction of the world in the scene. */
    public static double[] turnToScene(SceneEntry entry, double[] v) {
        double angle = Math.toRadians(-entry.yaw()), cos = Math.cos(angle), sin = Math.sin(angle);
        return new double[] {(cos * v[0] - sin * v[2]) / entry.scale(), -(sin * v[0] + cos * v[2]) / entry.scale(), v[1] / entry.scale()};
    }

    /** A direction of the scene in the world. */
    public static double[] turnToWorld(SceneEntry entry, double[] v) {
        double[] p = world(entry, v);
        return new double[] {p[0] - entry.x(), p[1] - entry.y(), p[2] - entry.z()};
    }

    // ---------------------------------------------------------------- objects

    /** Scripts decide where this instance is. */
    public synchronized boolean drives(String key) {
        if (physical != null && physical.part(key) != null) {
            return true;
        }
        if (scripts == null) {
            return false;
        }
        for (String name : scripts.chain(key)) {
            if (tracks.containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    /** The frame an instance shows, between the last tick (0) and this one (1); or {@code scene} if no script plays it. */
    public synchronized float frame(String key, float partial, float scene) {
        if (scripts != null) {
            for (String name : scripts.chain(key)) {
                Track track = tracks.get(name);
                if (track != null && track.plays) {
                    return track.rate == 0 ? track.at : track.wrap(track.at - track.rate * (1 - partial));
                }
            }
        }
        return scene;
    }

    /** What the scripts did to an object and all that it belongs to: 3 rows of 4. */
    /** Where the scripts put an object now, from where it was in Blender: 3 rows of 4. */
    public synchronized double[] placeOf(String key) {
        double[] out = new double[12];
        total(key, 1, out);
        return out;
    }

    /** A wheel goes up and down, turns to the side, and rolls: around its middle, before the vehicle takes it along. */
    private static void roll(Physical.Ride ride, int wheel, Track track, float partial, double[] m) {
        int o = wheel * 3;
        float[] a = track.wheelsBefore == null ? track.wheels : track.wheelsBefore, b = track.wheels;
        double up = a[o] + (b[o] - a[o]) * partial, turn = -(a[o + 1] + (b[o + 1] - a[o + 1]) * partial), rolled = a[o + 2] + (b[o + 2] - a[o + 2]) * partial;
        double[] at = ride.wheels().get(wheel).at(), f = ride.front();
        double l = Math.max(1e-9, Math.hypot(f[0], f[1])), ax = -f[1] / l, ay = f[0] / l; // Z x front
        double c = Math.cos(rolled), s = Math.sin(rolled), t = 1 - c, ct = Math.cos(turn), st = Math.sin(turn);
        double[] spin = {t * ax * ax + c, t * ax * ay, s * ay, 0, t * ax * ay, t * ay * ay + c, -s * ax, 0, -s * ay, s * ax, c, 0}, side = {ct, -st, 0, 0, st, ct, 0, 0, 0, 0, 1, 0},
                both = new double[12], out = new double[12], back = m.clone();
        multiply(side, spin, both);
        for (int k = 0; k < 3; k++) {
            back[k * 4 + 3] -= at[k];
            both[k * 4 + 3] = at[k] + (k == 2 ? up : 0);
        }
        multiply(both, back, out);
        System.arraycopy(out, 0, m, 0, 12);
    }

    private void total(String key, float partial, double[] out) {
        System.arraycopy(STILL, 0, out, 0, 12);
        if (scripts == null) {
            return;
        }
        List<String> chain = scripts.chain(key);
        for (String name : chain) {
            Track track = tracks.get(name);
            if (track == null || track.now == STILL && track.before == STILL) {
                continue;
            }
            double[] m = new double[12];
            for (int i = 0; i < 12; i++) {
                m[i] = track.before[i] + (track.now[i] - track.before[i]) * partial;
            }
            multiply(m, out.clone(), out);
        }
    }

    private static void multiply(double[] a, double[] b, double[] out) {
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 4; c++) {
                out[r * 4 + c] = a[r * 4] * b[c] + a[r * 4 + 1] * b[4 + c] + a[r * 4 + 2] * b[8 + c] + (c == 3 ? a[r * 4 + 3] : 0);
            }
        }
    }

    /** Where its animation and the scripts put an object at a moment: 3 rows of 4, without its place at rest if it has no animation. */
    public synchronized double[] carrying(String key, SceneModel.Animation animation, float partial, float scene) {
        double[] total = new double[12], out = new double[12];
        total(key, partial, total);
        float[] m = new float[16];
        float frame = animation == null ? -1 : frame(key, partial, scene);
        if (frame < 0 || !animation.matrix(key, frame, m)) {
            return total;
        }
        double[] own = new double[12];
        for (int i = 0; i < 12; i++) {
            own[i] = m[i];
        }
        multiply(total, own, out);
        return out;
    }

    /** The server told where a body is on something that moves, a moment ago: it is at the same place on it now. */
    private void follow(Track track, SceneModel.Animation animation, float partial, float scene, double[] matrix) {
        double[] b = new double[12], a = carrying(track.carrier, animation, partial, scene), back = new double[12], by = new double[12], moved = new double[12];
        for (int i = 0; i < 12; i++) {
            b[i] = track.under[i] + (track.underNow[i] - track.under[i]) * partial;
        }
        double d = b[0] * (b[5] * b[10] - b[6] * b[9]) - b[1] * (b[4] * b[10] - b[6] * b[8]) + b[2] * (b[4] * b[9] - b[5] * b[8]);
        if (Math.abs(d) < 1e-9) {
            return;
        }
        double[] r = {b[5] * b[10] - b[6] * b[9], b[2] * b[9] - b[1] * b[10], b[1] * b[6] - b[2] * b[5], b[6] * b[8] - b[4] * b[10], b[0] * b[10] - b[2] * b[8], b[2] * b[4] - b[0] * b[6],
                b[4] * b[9] - b[5] * b[8], b[1] * b[8] - b[0] * b[9], b[0] * b[5] - b[1] * b[4]};
        for (int row = 0; row < 3; row++) {
            for (int c = 0; c < 3; c++) {
                back[row * 4 + c] = r[row * 3 + c] / d;
            }
            back[row * 4 + 3] = -(r[row * 3] * b[3] + r[row * 3 + 1] * b[7] + r[row * 3 + 2] * b[11]) / d;
        }
        multiply(a, back, by);
        multiply(by, matrix, moved);
        double x = moved[3] - matrix[3], y = moved[7] - matrix[7], z = moved[11] - matrix[11];
        if (x * x + y * y + z * z < 9) { // otherwise the animation has just jumped
            System.arraycopy(moved, 0, matrix, 0, 12);
        }
    }

    /**
     * The matrix of an instance that {@link #drives} tells of, as Blender would write it.
     *
     * @param scene the frame of the scene, negative if its animation does not run
     */
    public synchronized void matrix(SceneModel.Instance instance, SceneModel.Animation animation, float partial, float scene, float[] out) {
        Physical.Part part = physical == null ? null : physical.part(instance.key());
        if (part != null && !part.broken().isEmpty() && part.piece() != broken.contains(part.broken())) {
            java.util.Arrays.fill(out, 0); // whole, or broken: not both
            return;
        }
        if (part != null && part.body() >= 0) {
            System.arraycopy(part.rest(), 0, out, 0, 16);
            Track track = falling[part.body()];
            if (track != null) {
                double[] by = new double[12], from = new double[12], to = new double[12];
                for (int i = 0; i < 12; i++) {
                    by[i] = track.before[i] + (track.now[i] - track.before[i]) * partial;
                    from[i] = out[i];
                }
                if (part.wheel() >= 0 && track.wheels != null && track.wheels.length > part.wheel() * 3 + 2) {
                    roll(physical.rides().get(part.body()), part.wheel(), track, partial, from);
                }
                multiply(by, from, to);
                if (track.carrier != null) {
                    follow(track, animation, partial, scene, to);
                }
                for (int i = 0; i < 12; i++) {
                    out[i] = (float) to[i];
                }
            }
            return;
        }
        float frame = animation == null ? -1 : frame(instance.key(), partial, scene);
        if (frame < 0 || !animation.matrix(instance.key(), frame, out)) {
            System.arraycopy(instance.matrix(), 0, out, 0, 16);
        }
        if (out[15] == 0) {
            return; // not in this frame
        }
        double[] total = new double[12], m = new double[12], result = new double[12];
        total(instance.key(), partial, total);
        for (int i = 0; i < 12; i++) {
            m[i] = out[i];
        }
        multiply(total, m, result);
        for (int i = 0; i < 12; i++) {
            out[i] = (float) result[i];
        }
        if (total[0] == 0 && total[5] == 0 && total[10] == 0 && total[1] == 0 && total[2] == 0) {
            out[15] = 0; // hidden
        }
    }
}
