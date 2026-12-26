package blendermine.core.rope;

import blendermine.core.link.Message;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;

/** A line in the world that players hold on to: a zipline or a climbing rope (see {@code ropes.py}). */
public final class Rope {
    public final String object;
    public final boolean slides;
    /** Of its motor, in blocks per second; 0 for none. */
    public final double speed;
    /** x, y, z of each point. */
    private final double[] points;
    /** How far along the line each point is. */
    private final double[] along;

    Rope(String object, boolean slides, double speed, double[] points) {
        this.object = object;
        this.slides = slides;
        this.speed = speed;
        this.points = points;
        along = new double[points.length / 3];
        for (int i = 1; i < along.length; i++) {
            double x = points[i * 3] - points[i * 3 - 3], y = points[i * 3 + 1] - points[i * 3 - 2], z = points[i * 3 + 2] - points[i * 3 - 1];
            along[i] = along[i - 1] + Math.sqrt(x * x + y * y + z * z);
        }
    }

    /** Those of a scene, where it stands. */
    public static List<Rope> of(Message extra, SceneEntry entry) {
        List<Rope> ropes = new ArrayList<>();
        for (JsonElement element : extra.json.getAsJsonArray("ropes")) {
            JsonObject one = element.getAsJsonObject();
            JsonArray places = one.getAsJsonArray("points");
            double[] points = new double[places.size() / 3 * 3];
            for (int i = 0; i + 2 < points.length; i += 3) {
                double[] p = Motion.world(entry, new double[] {places.get(i).getAsDouble(), places.get(i + 1).getAsDouble(), places.get(i + 2).getAsDouble()});
                System.arraycopy(p, 0, points, i, 3);
            }
            Rope rope = points.length < 6 ? null : new Rope(one.get("object").getAsString(), one.get("kind").getAsString().equals("zipline"),
                    one.get("speed").getAsDouble(), points);
            if (rope != null && rope.length() > 0.2) {
                ropes.add(rope);
            }
        }
        return ropes;
    }

    public double length() {
        return along[along.length - 1];
    }

    private int piece(double at) {
        int low = 0, high = along.length - 2;
        while (low < high) {
            int middle = (low + high + 1) / 2;
            if (along[middle] <= at) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        while (low < along.length - 2 && along[low + 1] - along[low] < 1e-9) {
            low++;
        }
        return low;
    }

    /** The place so far along the line. */
    public double[] place(double at) {
        int i = piece(at);
        double t = Math.clamp((at - along[i]) / Math.max(along[i + 1] - along[i], 1e-9), 0, 1);
        double[] p = new double[3];
        for (int k = 0; k < 3; k++) {
            p[k] = points[i * 3 + k] + (points[i * 3 + 3 + k] - points[i * 3 + k]) * t;
        }
        return p;
    }

    /** Which way the line goes there, towards its end: of length 1. */
    public double[] way(double at) {
        double[] a = place(Math.max(0, at - 0.15)), b = place(Math.min(length(), at + 0.15));
        double x = b[0] - a[0], y = b[1] - a[1], z = b[2] - a[2], l = Math.max(Math.sqrt(x * x + y * y + z * z), 1e-9);
        return new double[] {x / l, y / l, z / l};
    }

    /**
     * Where a look meets the line.
     *
     * @param look of length 1
     * @return how far along the line, how far from the eyes, how far beside; or null beyond {@code reach} or {@code beside}
     */
    public double[] seen(double[] eyes, double[] look, double reach, double beside) {
        double[] best = null;
        for (int i = 0; i + 1 < along.length; i++) {
            double size = along[i + 1] - along[i];
            if (size < 1e-9) {
                continue;
            }
            // two lines: the places of both that are the nearest to each other
            double[] d = new double[3], r = new double[3];
            double b = 0, dr = 0, lr = 0;
            for (int k = 0; k < 3; k++) {
                d[k] = (points[i * 3 + 3 + k] - points[i * 3 + k]) / size;
                r[k] = points[i * 3 + k] - eyes[k];
                b += d[k] * look[k];
                dr += d[k] * r[k];
                lr += look[k] * r[k];
            }
            double on = 1 - b * b < 1e-6 ? 0 : Math.clamp((b * lr - dr) / (1 - b * b), 0, size), away = 0, far = 0;
            for (int k = 0; k < 3; k++) {
                away += (r[k] + d[k] * on) * look[k];
            }
            away = Math.clamp(away, 0, reach);
            for (int k = 0; k < 3; k++) {
                double o = r[k] + d[k] * on - look[k] * away;
                far += o * o;
            }
            far = Math.sqrt(far);
            if (far <= beside && (best == null || far < best[2] - 1e-6)) {
                best = new double[] {along[i] + on, away, far};
            }
        }
        return best;
    }
}
