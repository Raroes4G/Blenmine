package blendermine.core.water;

import blendermine.core.scene.SceneModel;
import blendermine.core.water.Water.Key;
import blendermine.core.world.SceneEntry;

/** The water of a scene at one moment. The same waves for who draws them and for who floats on them. */
public final class WaterState {
    public static final int WAVES = 6;
    /** Each wave next to the longest: its length, its share of the height, and how far it turns from the wind. */
    private static final double[] LENGTHS = {1, 0.71, 0.47, 0.31, 0.21, 0.13}, SHARES = {0.40, 0.23, 0.16, 0.10, 0.07, 0.04},
            TURNS = {0, 0.55, -0.75, 1.15, -0.4, 0.95};
    private static final double[] SUMS = new double[1];

    static {
        for (double share : SHARES) {
            SUMS[0] += share;
        }
    }

    public final SceneEntry entry;
    public final Water water;
    private final float[] values;
    /** Radians since the beginning, seconds of small waves, blocks of current along x and z of the world. */
    public final double phase, ripple, driftX, driftZ;
    public final double[] kx = new double[WAVES], kz = new double[WAVES], height = new double[WAVES], turn = new double[WAVES];
    /** How fast the phase of each wave goes, in radians a second. */
    private final double[] rate = new double[WAVES];
    /** How much sharper the crests are than the hollows. */
    public final double sharp;
    /** Waves of this many blocks stay at the shore; those of so many go past it with all their height. */
    public static final float CALM = 2, WILD = 6;
    /** How much they go past it, from 0 to 1. */
    public final double surge;
    /** Over what part of its reach the water that goes past the shore gets lower: waves little by little, a high tide only at its end. */
    public final double fade;
    /** They do, now or at another moment. */
    public final boolean floods;
    /** What its waves have done since the beginning, and how long ago that was, in seconds; null if they never pass the shore. */
    public final Story story;
    public final double clock;
    /** The scene it comes from; set by who asks for it. */
    public Scene scene;

    /**
     * @param animation what plays, or null
     * @param still     the time is the one of Blender's timeline
     * @param motion    what scripts move, or null
     * @param ticks     of the world
     */
    public record Scene(SceneModel model, SceneModel.Animation animation, boolean still, blendermine.core.script.Motion motion, double ticks) {}

    /** The direction of the current in the world, and its blocks a second. */
    public final double currentX, currentZ;

    /** @param still the time is the one of Blender's timeline */
    public WaterState(SceneEntry entry, Water water, SceneModel.Animation animation, double ticks, boolean still) {
        this(entry, water, new double[Water.GROWN], grown -> water.at(animation, ticks, still, grown), water.floods(animation), null, 0);
    }


    WaterState(SceneEntry entry, Water water, double[] grown, java.util.function.Function<double[], float[]> at, boolean floods, Story story, double clock) {
        this.entry = entry;
        this.water = water;
        this.story = story;
        this.clock = clock;
        this.floods = floods;
        values = at.apply(grown);
        phase = grown[0];
        ripple = grown[1];
        // x, y of the scene are x, -z of the world, turned with it
        double yaw = Math.toRadians(-entry.yaw());
        driftX = grown[2] * Math.cos(yaw) - grown[3] * Math.sin(yaw);
        driftZ = -(grown[2] * Math.sin(yaw) + grown[3] * Math.cos(yaw));
        double wind = Math.toRadians(get(Key.WAVE_DIRECTION)) + yaw, length = Math.max(0.5, get(Key.WAVE_LENGTH));
        for (int i = 0; i < WAVES; i++) {
            double angle = wind + TURNS[i] * get(Key.WAVE_SPREAD), k = 2 * Math.PI / (length * LENGTHS[i]);
            kx[i] = k * Math.cos(angle);
            kz[i] = -k * Math.sin(angle);
            height[i] = get(Key.WAVE_HEIGHT) * 0.5 * SHARES[i] / SUMS[0];
            turn[i] = phase / Math.sqrt(LENGTHS[i]);
            rate[i] = Water.phaseRate(length, get(Key.WAVE_SPEED)) / Math.sqrt(LENGTHS[i]);
        }
        sharp = 0.25 * Math.clamp(get(Key.CHOPPINESS), 0, 1);
        double wild = Math.clamp((get(Key.WAVE_HEIGHT) - CALM) / (WILD - CALM), 0, 1);
        double tide = Math.clamp((get(Key.LEVEL) - SHORE) / 0.4, 0, 1); // the sea itself is higher than its shores
        surge = get(Key.FLOOD) > 0 ? Math.max(wild * wild * (3 - 2 * wild), tide * tide * (3 - 2 * tide)) : 0;
        fade = fade(story == null ? get(Key.LEVEL) : story.most(Key.LEVEL));
        double flow = Math.toRadians(get(Key.CURRENT_DIRECTION)) + yaw;
        currentX = get(Key.CURRENT) * Math.cos(flow);
        currentZ = -get(Key.CURRENT) * Math.sin(flow);
    }

    public float get(Key key) {
        return values[key.ordinal()];
    }

    public boolean on(Key key) {
        return get(key) >= 0.5F;
    }

    /**
     * How open the water is for these waves.
     *
     * @param open near the shore, for small waves ({@link Shore})
     * @param far  how far the sea is ({@link Flood}), or less than 0
     */
    public double open(double open, double far) {
        return far < 0 ? open : open + (run(get(Key.FLOOD), far, fade) - open) * surge;
    }

    /**
     * The same for water that is not the sea, and that its waves go over: it has fewer of its own, the more it gets of theirs.
     *
     * @param far how far the sea is, or less than 0
     */
    public double calm(double open, double far) {
        return far < 0 ? open : open * (1 - run(get(Key.FLOOD), far, fade) * surge);
    }

    /** @param level the highest the tide gets; see {@link #fade} */
    public static double fade(double level) {
        return 0.7 - 0.55 * Math.clamp((level - SHORE) / 0.4, 0, 1);
    }

    /** What is left of the height of a wave this far from the sea. */
    public static double run(double flood, double far, double fade) {
        double reach = Math.min(flood, Flood.REACH), s = reach <= 0 ? 0 : Math.clamp((reach - far) / (fade * reach), 0, 1);
        return s * s * (3 - 2 * s);
    }

    public boolean covers(double x, double z) {
        double radius = water.radius() * entry.scale();
        return radius <= 0 || Math.hypot(x - entry.x(), z - entry.z()) < radius;
    }

    /** Its waves die out before the end of its place, where the water is again the one of Minecraft: from 0 there to 1. */
    public static double edge(double radius, double distance) {
        return radius <= 0 ? 1 : Math.clamp((radius - 1 - distance) / Math.min(8, radius / 2), 0, 1);
    }

    private double edgeAt(double x, double z) {
        double radius = water.radius() * entry.scale();
        return radius <= 0 ? 1 : edge(radius, Math.hypot(x - entry.x(), z - entry.z()));
    }

    /**
     * How far the waves and the tide move the surface, in blocks.
     *
     * @param open how open the water is there, from 0 at the shore to 1
     */
    public double offset(double x, double z, double open) {
        return offset(x, z, open, Double.POSITIVE_INFINITY, false);
    }

    /**
     * The same for water that has a bottom.
     *
     * @param fall how far it may go down ({@link Shore#fall})
     * @param both and up: water that the waves of the sea do not reach
     */
    public double offset(double x, double z, double open, double fall, boolean both) {
        double level = get(Key.LEVEL), sum = 0;
        if (open > 0 && height[0] > 0) {
            for (int i = 0; i < WAVES; i++) {
                double angle = kx[i] * x + kz[i] * z - turn[i];
                sum += height[i] * (Math.cos(angle) + sharp * Math.cos(2 * angle));
            }
        }
        double room = Math.max(0, fall + Shore.KEPT * Math.min(level, 0)); // a tide may empty it
        return (Math.min(level, SHORE) + held((Math.max(level - SHORE, 0) + sum) * open, room, both)) * edgeAt(x, z);
    }

    /** Waves as they are up to half of what they may do, then less and less. The same in {@code water.glsl} and {@code water.py}. */
    static double held(double up, double most, boolean both) {
        if (up >= 0 && !both || Math.abs(up) <= most * 0.5) {
            return up;
        }
        return most < 1e-3 ? 0 : Math.signum(up) * most * (1 - 0.5 * Math.exp(1 - 2 * Math.abs(up) / most));
    }

    /** At the shore, the water cannot be higher than the ground next to it. */
    public static final double SHORE = 0.1;

    /** Where the surface goes up, along x and z. */
    public double[] slope(double x, double z, double open) {
        double sx = 0, sz = 0;
        for (int i = 0; i < WAVES && height[0] > 0; i++) {
            double angle = kx[i] * x + kz[i] * z - turn[i], d = -height[i] * (Math.sin(angle) + 2 * sharp * Math.sin(2 * angle)) * open;
            sx += d * kx[i];
            sz += d * kz[i];
        }
        return new double[] {sx, sz};
    }

    /** How much faster the water goes forward, on the whole, than it comes back with each hollow; on a real sea, less. */
    private static final double DRIFT = 0.5;

    /**
     * How the waves move the water of the surface along x and z, in blocks a second: forward on the crests, back towards the
     * wave that comes in the hollows, and a little forward on the whole. As strong as {@link Key#WAVE_PUSH} says, but never as
     * fast as the waves themselves: they go by under what floats.
     */
    public double[] carry(double x, double z, double open) {
        double vx = 0, vz = 0;
        for (int i = 0; i < WAVES && height[0] > 0 && open > 0; i++) {
            double k = Math.hypot(kx[i], kz[i]);
            double speed = rate[i] * Math.min(height[i], 1 / k) * (Math.cos(kx[i] * x + kz[i] * z - turn[i]) + DRIFT); // no faster than the wave
            vx += speed * kx[i] / k;
            vz += speed * kz[i] / k;
        }
        double all = open * edgeAt(x, z) * get(Key.WAVE_PUSH), most = 0.6 * rate[0] / Math.hypot(kx[0], kz[0]), speed = Math.hypot(vx, vz) * Math.abs(all);
        if (speed > most) {
            all *= most / speed;
        }
        return new double[] {vx * all, vz * all};
    }

    /** How fast the surface goes up, in blocks a second. */
    public double rise(double x, double z, double open) {
        double sum = 0;
        for (int i = 0; i < WAVES && height[0] > 0; i++) {
            double angle = kx[i] * x + kz[i] * z - turn[i];
            sum += height[i] * rate[i] * (Math.sin(angle) + 2 * sharp * Math.sin(2 * angle));
        }
        return sum * open * edgeAt(x, z);
    }

    /** The highest the surface may be over its place, and the lowest under it. */
    public double reach() {
        return get(Key.WAVE_HEIGHT) * 0.65 + Math.abs(get(Key.LEVEL));
    }
}
