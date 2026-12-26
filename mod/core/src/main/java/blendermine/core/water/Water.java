package blendermine.core.water;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import com.google.gson.JsonArray;
import java.util.Arrays;
import java.util.Locale;

/**
 * What a scene does to the water of Minecraft: its look, its waves and its physics, as set in the World tab of Blender
 * ({@code water.py}), and how that changes in its animation.
 */
public final class Water {
    /** The settings, under the names that Blender sends, and their values where it says nothing. */
    public enum Key {
        ENABLED(0), RADIUS(0), KEEP_PACK(0),
        REALISM(0.8F), COLOR_R(0.02F), COLOR_G(0.2F), COLOR_B(0.3F), COLOR_MIX(0), OPACITY(0.7F), CLARITY(16),
        TEXTURE_MIX(1), TEXTURE_SCALE(1), TEXTURE_BLEND(0), ROUGHNESS(0.05F), METALLIC(0), REFLECTION(1), REFRACTION(1),
        GLOW_R(0), GLOW_G(0), GLOW_B(0), FOAM(0.5F), CAUSTICS(0.5F), RIPPLES(0.5F), RIPPLE_SCALE(1),
        WAVE_HEIGHT(0), WAVE_LENGTH(12), WAVE_DIRECTION(0), WAVE_SPREAD(0.5F), CHOPPINESS(0.5F), WAVE_SPEED(1), LEVEL(0),
        CURRENT(0), CURRENT_DIRECTION(0), BUOYANCY(1), VISCOSITY(1), WAVE_PUSH(1), DAMAGE(0), SOLID(0), BREATHABLE(0), FLOW(1),
        /** How far over the land high waves go, in blocks. */
        FLOOD(60),
        /** How strong high waves are against what is not solid (0: nothing breaks); whether hollows keep the water. */
        BREAK(1), KEEP(1),
        /** Holes of a mesh this narrow let no water in, in blocks. */
        GAP(0.15F),
        /** Not settings: what has gone by since the first frame. They never go back, so they go on when the animation starts again. */
        PHASE(0), RIPPLE(0), DRIFT_X(0), DRIFT_Y(0);

        public final float normal;

        Key(float normal) {
            this.normal = normal;
        }

        boolean grows() {
            return ordinal() >= PHASE.ordinal();
        }
    }

    private static final Key[] KEYS = Key.values();
    private static final double TURN = 2 * Math.PI;

    /** Where the water gets its texture. */
    public enum Source {MINECRAFT, IMAGE, NONE}

    private final float[] values = new float[KEYS.length];
    public final Source source;
    /** Names of textures of the scene, or "". */
    public final String texture, textureB;
    public final boolean nearest;
    final Message message;

    public Water(Message message) {
        this.message = message;
        for (Key key : KEYS) {
            values[key.ordinal()] = key.normal;
        }
        JsonArray names = message.json.getAsJsonArray("names"), numbers = message.json.getAsJsonArray("values");
        for (int i = 0; i < names.size(); i++) {
            Key key = key(names.get(i).getAsString());
            float value = numbers.get(i).getAsFloat();
            if (key != null && Float.isFinite(value)) {
                values[key.ordinal()] = value;
            }
        }
        source = switch (message.string("source")) {
            case "IMAGE" -> Source.IMAGE;
            case "NONE" -> Source.NONE;
            default -> Source.MINECRAFT;
        };
        texture = message.string("texture");
        textureB = message.string("texture_b");
        nearest = message.flag("nearest");
    }

    public Message message() {
        return message;
    }

    /** Null for a name that this version does not know. */
    public static Key key(String name) {
        for (Key key : KEYS) {
            if (key.name().toLowerCase(Locale.ROOT).equals(name)) {
                return key;
            }
        }
        return null;
    }

    public float value(Key key) {
        return values[key.ordinal()];
    }

    /** How far from the scene it changes the water; 0 for the whole dimension. Does not change in an animation. */
    public float radius() {
        return value(Key.RADIUS);
    }

    /** A tide higher than this covers the shores. */
    static final double TIDE = WaterState.SHORE + 0.02;

    /** At some moment, its waves or its tide may go past the shore. */
    public boolean floods(SceneModel.Animation animation) {
        return Math.max(value(Key.FLOOD), animation == null ? 0 : animation.mostWater(Key.FLOOD)) > 0
                && (Math.max(value(Key.WAVE_HEIGHT), animation == null ? 0 : animation.mostWater(Key.WAVE_HEIGHT)) > WaterState.CALM
                || Math.max(value(Key.LEVEL), animation == null ? 0 : animation.mostWater(Key.LEVEL)) > TIDE);
    }

    /** How fast the phase of the longest wave goes, in radians a second: as fast as on a real sea of deep water. */
    public static double phaseRate(double length, double speed) {
        return speed * Math.sqrt(9.81 * TURN / Math.max(length, 0.5));
    }

    /**
     * The settings at a moment of the world, in ticks.
     *
     * @param animation what plays, or null
     * @param still     the time is the one of Blender's timeline: the player is in Blender
     */
    public float[] at(SceneModel.Animation animation, double ticks, boolean still, double[] grown) {
        float[] out = values.clone();
        double seconds = ticks / 20;
        Arrays.fill(grown, 0);
        // a wave that floods the land starts again with the animation, as what it fills and breaks does
        double loops = floods(animation) ? 0 : Math.floor(seconds * (animation == null ? 1 : animation.fps / animation.frames));
        if (animation != null && animation.water(seconds * animation.fps % animation.frames, loops, out, grown)) {
            return out;
        }
        for (int k = 0; k < grown.length; k++) {
            grown[k] = value(KEYS[Key.PHASE.ordinal() + k]);
        }
        if (!still) {
            grown[0] = seconds * phaseRate(value(Key.WAVE_LENGTH), value(Key.WAVE_SPEED));
            grown[1] = seconds * value(Key.WAVE_SPEED);
            double angle = Math.toRadians(value(Key.CURRENT_DIRECTION));
            grown[2] = seconds * value(Key.CURRENT) * Math.cos(angle);
            grown[3] = seconds * value(Key.CURRENT) * Math.sin(angle);
        }
        return out;
    }

    /**
     * All of Blender's timeline, while it is edited: what the water does at each frame, for what it fills and breaks to be
     * right at whatever frame one looks.
     */
    public static final class Flow {
        /** Frames of the timeline: the first, and how many from one step to the next. */
        public final int start, step, steps;
        /** Steps a second. */
        public final float fps;
        /** The objects that move. */
        public final java.util.Set<String> moving = new java.util.HashSet<>();
        private final Water base;
        private final Track track;

        public Flow(Message message) {
            base = new Water(message);
            start = message.integer("start");
            step = Math.max(1, message.integer("step"));
            steps = Math.max(1, message.integer("frames"));
            fps = Math.max(0.01F, message.number("fps", 24));
            message.json.getAsJsonArray("moving").forEach(name -> moving.add(name.getAsString()));
            JsonArray changing = message.json.getAsJsonArray("changing");
            if ((long) changing.size() * steps * 4 > message.blob().capacity()) {
                throw new IllegalArgumentException("Water shorter than announced");
            }
            track = new Track(changing, message.blob(), 0, steps);
        }

        float[] at(double step, double[] grown) {
            float[] out = base.values.clone();
            track.at(Math.clamp(step, 0, steps - 1), 0, out, grown);
            return out;
        }

        public float most(Key key) {
            return Math.max(base.value(key), track.most(key));
        }

        boolean floods() {
            return most(Key.FLOOD) > 0 && (most(Key.WAVE_HEIGHT) > WaterState.CALM || most(Key.LEVEL) > TIDE);
        }
    }

    /** How many numbers only grow. */
    public static final int GROWN = 4;

    /** The settings that change in an animation, frame by frame. */
    public static final class Track {
        private final Key[] keys;
        private final float[] data;
        private final int frames;
        private final float[] most = new float[KEYS.length];

        public Track(JsonArray names, java.nio.ByteBuffer blob, int offset, int frames) {
            keys = new Key[names.size()];
            data = new float[keys.length * frames];
            this.frames = frames;
            for (int i = 0; i < keys.length; i++) {
                keys[i] = key(names.get(i).getAsString());
            }
            for (int i = 0; i < data.length; i++) {
                data[i] = blob.getFloat(offset + i * 4);
                Key key = keys[i % keys.length];
                if (key != null) {
                    most[key.ordinal()] = Math.max(most[key.ordinal()], data[i]);
                }
            }
        }

        /** The highest value of a setting that changes; 0 for one that does not. */
        public float most(Key key) {
            return most[key.ordinal()];
        }

        public void at(double frame, double loops, float[] out, double[] grown) {
            int a = Math.clamp((int) frame, 0, frames - 1), b = Math.min(a + 1, frames - 1);
            float t = (float) (frame - a);
            for (int i = 0; i < keys.length; i++) {
                if (keys[i] == null) {
                    continue;
                }
                float from = data[a * keys.length + i], to = data[b * keys.length + i];
                if (keys[i].grows()) {
                    double step = a < b ? to - from : a > 0 ? from - data[(a - 1) * keys.length + i] : 0;
                    double whole = frames < 2 ? 0 : data[(frames - 1) * keys.length + i] * (double) frames / (frames - 1);
                    grown[keys[i].ordinal() - Key.PHASE.ordinal()] = loops * whole + from + step * t;
                } else {
                    out[keys[i].ordinal()] = from + (to - from) * t;
                }
            }
        }
    }
}
