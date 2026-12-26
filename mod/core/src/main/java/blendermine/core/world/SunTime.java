package blendermine.core.world;

import blendermine.core.link.Message;
import com.google.gson.JsonArray;

/**
 * The time of the day at which Minecraft's sun is where a Sun lamp of Blender points: the sun of the overworld turns about
 * the axis north-south, by 360 degrees from noon (6000) to noon, with the ease of {@code data/minecraft/timeline/day.json}.
 */
public final class SunTime {
    /** The cubic bezier of the track minecraft:visual/sun_angle. */
    private static final double X1 = 0.362, Y1 = 0.241, X2 = 0.638, Y2 = 0.759;

    private SunTime() {}

    private static double bezier(double s, double a, double b) {
        double t = 1 - s;
        return 3 * t * t * s * a + 3 * t * s * s * b + s * s * s;
    }

    /** The angle of the sun, in degrees from 0 (noon) to 360, at a time of the day in ticks. */
    public static double angle(double ticks) {
        double x = Math.floorMod((long) Math.floor(ticks - 6000), 24000) / 24000.0 + (ticks - Math.floor(ticks)) / 24000.0;
        double low = 0, high = 1;
        for (int i = 0; i < 40; i++) {
            double s = (low + high) / 2;
            if (bezier(s, X1, X2) < x) {
                low = s;
            } else {
                high = s;
            }
        }
        return 360 * bezier((low + high) / 2, Y1, Y2);
    }

    /** The time of the day, from 0 to 24000, when the sun is at this angle (degrees, 0 at noon, 90 at sunset). */
    public static long ticks(double degrees) {
        double y = ((degrees % 360) + 360) % 360 / 360;
        double low = 0, high = 1;
        for (int i = 0; i < 40; i++) {
            double s = (low + high) / 2;
            if (bezier(s, Y1, Y2) < y) {
                low = s;
            } else {
                high = s;
            }
        }
        double x = bezier((low + high) / 2, X1, X2);
        return Math.floorMod(Math.round(6000 + x * 24000), 24000);
    }

    /**
     * The angle at which a direction towards the sun is, in the world: x, y, z in Minecraft's axes, around the scene; the scene
     * is turned by {@code yaw} degrees. Only how high it is, and whether east or west, count.
     */
    public static double degrees(double x, double y, double z, float yaw) {
        double turn = Math.toRadians(-yaw);
        double wx = x * Math.cos(turn) + z * Math.sin(turn); // as SceneRenderer: rotateY(-yaw)
        return Math.toDegrees(Math.atan2(-wx, y));
    }

    /** The time a scene gives to the world at this moment of its timeline, or -1. */
    public static long of(Message sun, SceneEntry entry, double frame) {
        JsonArray directions = sun.json.getAsJsonArray("directions");
        if (directions == null || directions.isEmpty()) {
            return -1;
        }
        int at = Math.clamp((long) Math.floor(frame), 0, directions.size() - 1);
        JsonArray d = directions.get(at).getAsJsonArray();
        return ticks(degrees(d.get(0).getAsDouble(), d.get(1).getAsDouble(), d.get(2).getAsDouble(), entry.yaw()));
    }
}
