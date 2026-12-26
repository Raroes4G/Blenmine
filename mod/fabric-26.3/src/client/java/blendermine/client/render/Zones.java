package blendermine.client.render;

import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * The zones of ambience of the scenes (extra "zones", see {@code zones.py}): where the eyes are, how much of each there is.
 * The sky, the fog and the daylight of the game go through its environment attributes, as those of its biomes; the colours of
 * the picture, through {@link Ambiance}; the music, through {@link SceneSounds}.
 */
public final class Zones {
    /** One zone, in the world. {@code sides}: from its middle to its three sides, of length 1; {@code half}: how far these are. */
    private record Zone(String key, SceneEntry entry, JsonObject json, double[] middle, double[][] sides, double[] half, double size) {
        double much(double x, double y, double z) {
            double fade = json.get("fade").getAsDouble() * entry.scale(), least = Double.MAX_VALUE;
            for (int k = 0; k < 3; k++) {
                double along = (x - middle[0]) * sides[k][0] + (y - middle[1]) * sides[k][1] + (z - middle[2]) * sides[k][2];
                least = Math.min(least, half[k] - Math.abs(along));
            }
            if (least <= 0) {
                return 0;
            }
            double t = Math.min(1, least / Math.max(1e-3, Math.min(fade, Math.min(half[0], Math.min(half[1], half[2]))))); // the middle of a small one is whole
            return t * t * (3 - 2 * t);
        }
    }

    private record Known(Message extra, SceneEntry entry, List<Zone> zones) {}

    private record Here(Zone zone, float much) {}

    /** How the colours of the picture change: tint, saturation, contrast. */
    public record Grade(float r, float g, float b, float saturation, float contrast) {}

    private static final Map<String, Known> known = new HashMap<>();
    /** The zones the eyes are in, the largest first: a small one inside of it comes over it. */
    private static List<Here> here = List.of();

    private Zones() {}

    /** Before a frame, and once a tick. */
    public static void look(Vec3 eyes) {
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        if (studio == null || mc.level == null) {
            here = List.of();
            return;
        }
        String dimension = mc.level.dimension().identifier().toString();
        List<Here> found = null;
        for (ClientScene scene : studio.scenes()) {
            Message extra = scene.model() == null || !scene.entry().shownIn(dimension) ? null : scene.model().extra("zones");
            if (extra == null) {
                continue;
            }
            Known one = known.get(scene.entry().id());
            if (one == null || one.extra != extra || !one.entry.equals(scene.entry())) {
                known.put(scene.entry().id(), one = new Known(extra, scene.entry(), read(extra, scene.entry())));
            }
            for (Zone zone : one.zones) {
                double much = zone.much(eyes.x, eyes.y, eyes.z);
                if (much > 0) {
                    (found == null ? found = new ArrayList<>() : found).add(new Here(zone, (float) much));
                }
            }
        }
        if (found != null) {
            found.sort(Comparator.comparingDouble(h -> -h.zone.size));
        }
        here = found == null ? List.of() : found;
    }

    private static List<Zone> read(Message extra, SceneEntry entry) {
        List<Zone> zones = new ArrayList<>();
        for (JsonElement element : extra.json.getAsJsonArray("zones")) {
            JsonObject json = element.getAsJsonObject();
            double[] middle = Motion.world(entry, numbers(json.getAsJsonArray("middle"))), half = new double[3];
            double[][] sides = new double[3][];
            for (int k = 0; k < 3; k++) {
                sides[k] = Motion.turnToWorld(entry, numbers(json.getAsJsonArray("sides").get(k).getAsJsonArray()));
                half[k] = Math.max(1e-6, Math.sqrt(sides[k][0] * sides[k][0] + sides[k][1] * sides[k][1] + sides[k][2] * sides[k][2]));
                for (int i = 0; i < 3; i++) {
                    sides[k][i] /= half[k];
                }
            }
            zones.add(new Zone(entry.id() + "/" + json.get("object").getAsString(), entry, json, middle, sides, half, half[0] * half[1] * half[2]));
        }
        return zones;
    }

    private static double[] numbers(JsonArray array) {
        double[] out = new double[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsDouble();
        }
        return out;
    }

    public static void clear() {
        known.clear();
        here = List.of();
    }

    /** How much of any zone there is where the eyes are: for the tests. */
    public static float much() {
        return here.isEmpty() ? 0 : here.getLast().much;
    }

    private static Vector3f color(JsonObject json, String name) {
        JsonArray c = json.getAsJsonArray(name);
        return new Vector3f(c.get(0).getAsFloat(), c.get(1).getAsFloat(), c.get(2).getAsFloat());
    }

    /** An attribute of the game where the eyes are, with what the zones do to it. */
    @SuppressWarnings("unchecked")
    public static <V> V change(EnvironmentAttribute<V> attribute, V value) {
        if (here.isEmpty()) {
            return value;
        }
        if (Shaders.active() && attribute != EnvironmentAttributes.MUSIC_VOLUME) {
            return value; // a pack does what it wants of them: see veil()
        }
        if (attribute == EnvironmentAttributes.SKY_COLOR) {
            return (V) mixed((Vector3fc) value, "sky", 1);
        } else if (attribute == EnvironmentAttributes.FOG_COLOR) {
            return (V) mixed((Vector3fc) value, "fog", 1);
        } else if (attribute == EnvironmentAttributes.SKY_LIGHT_COLOR) {
            return (V) mixed((Vector3fc) value, "light", 1);
        } else if (attribute == EnvironmentAttributes.SKY_LIGHT_FACTOR) {
            return (V) number((Float) value, "light_power", false);
        } else if (attribute == EnvironmentAttributes.FOG_START_DISTANCE) {
            return (V) number((Float) value, "fog_start", false);
        } else if (attribute == EnvironmentAttributes.FOG_END_DISTANCE) {
            return (V) number((Float) value, "fog_end", true);
        } else if (attribute == EnvironmentAttributes.SKY_FOG_END_DISTANCE || attribute == EnvironmentAttributes.CLOUD_FOG_END_DISTANCE) {
            return (V) number((Float) value, "fog_end", true); // the sky is behind the fog too
        } else if (attribute == EnvironmentAttributes.SUNRISE_SUNSET_COLOR) {
            Vector4f out = new Vector4f((Vector4fc) value);
            for (Here h : here) {
                if (h.zone.json.has("sky") || h.zone.json.has("fog")) {
                    out.w *= 1 - h.much;
                }
            }
            return (V) out;
        } else if (attribute == EnvironmentAttributes.CLOUD_COLOR) {
            Vector4f out = new Vector4f((Vector4fc) value);
            for (Here h : here) {
                if (h.zone.json.has("light")) {
                    Vector3f to = color(h.zone.json, "light").mul(0.25F + 0.75F * h.zone.json.get("light_power").getAsFloat());
                    out.x *= 1 + (to.x - 1) * h.much;
                    out.y *= 1 + (to.y - 1) * h.much;
                    out.z *= 1 + (to.z - 1) * h.much;
                }
            }
            return (V) out;
        } else if (attribute == EnvironmentAttributes.MUSIC_VOLUME) {
            float out = (Float) value;
            for (Here h : here) {
                out *= h.zone.json.get("quiet").getAsBoolean() ? 1 - h.much : 1;
            }
            return (V) (Float) out;
        }
        return value;
    }

    private static Vector3fc mixed(Vector3fc value, String name, float strength) {
        Vector3f out = null;
        for (Here h : here) {
            if (h.zone.json.has(name)) {
                out = (out == null ? new Vector3f(value) : out).lerp(color(h.zone.json, name), h.much * strength);
            }
        }
        return out == null ? value : out;
    }

    /** @param ratio from far to near: half way is a tenth of the way between 1000 and 10, not 500 */
    private static Float number(float value, String name, boolean ratio) {
        for (Here h : here) {
            if (h.zone.json.has(name)) {
                float to = h.zone.json.get(name).getAsFloat();
                value = ratio && value > 0.1F && to > 0.1F ? (float) (value * Math.pow(to / value, h.much)) : value + (to - value) * h.much;
            }
        }
        return value;
    }

    /** What the zones do to the picture, or null. */
    static Grade grade() {
        Grade out = null;
        for (Here h : here) {
            if (h.zone.json.has("tint")) {
                Grade g = out == null ? new Grade(1, 1, 1, 1, 1) : out;
                float power = (float) Math.pow(2, h.zone.json.get("exposure").getAsFloat() / 2.2F), m = h.much;
                Vector3f tint = color(h.zone.json, "tint").mul(power);
                out = new Grade(g.r + (tint.x - g.r) * m, g.g + (tint.y - g.g) * m, g.b + (tint.z - g.b) * m, g.saturation + (h.zone.json.get("saturation").getAsFloat() - g.saturation) * m,
                        g.contrast + (h.zone.json.get("contrast").getAsFloat() - g.contrast) * m);
            }
        }
        for (Here h : here) {
            if (Shaders.active() && h.zone.json.has("light")) { // the light of the pack is in the picture already
                Grade g = out == null ? new Grade(1, 1, 1, 1, 1) : out;
                Vector3f light = color(h.zone.json, "light").mul(0.15F + 0.85F * h.zone.json.get("light_power").getAsFloat());
                out = new Grade(g.r * (1 + (light.x - 1) * h.much), g.g * (1 + (light.y - 1) * h.much), g.b * (1 + (light.z - 1) * h.much), g.saturation, g.contrast);
            }
        }
        return out;
    }

    /** The fog and the sky of the zones, for over the picture of a shader pack: colours, and how much of each. */
    record Veil(Vector4f fog, float start, float end, Vector4f sky) {}

    static Veil veil() {
        Vector4f fog = new Vector4f(0), sky = new Vector4f(0); // an empty one would have a w of 1
        float start = 0, end = 1;
        for (Here h : here) {
            if (h.zone.json.has("fog")) {
                over(fog, color(h.zone.json, "fog"), h.much);
                float part = fog.w <= 0 ? 1 : h.much / fog.w;
                start += (h.zone.json.get("fog_start").getAsFloat() - start) * part;
                end += (h.zone.json.get("fog_end").getAsFloat() - end) * part;
            }
            if (h.zone.json.has("sky")) {
                over(sky, color(h.zone.json, "sky"), h.much);
            }
        }
        // on the edge of a zone its fog is thin rather than far
        return fog.w <= 0 && sky.w <= 0 ? null : new Veil(fog, start, end, sky);
    }

    private static void over(Vector4f under, Vector3f color, float much) {
        float whole = much + under.w * (1 - much), part = much / whole;
        under.x += (color.x - under.x) * part;
        under.y += (color.y - under.y) * part;
        under.z += (color.z - under.z) * part;
        under.w = whole;
    }

    /** How much of the World of a scene is the sky here, for its zones that say so. */
    static float world(SceneEntry entry) {
        float most = 0;
        for (Here h : here) {
            if (h.zone.json.has("world") && h.zone.entry.id().equals(entry.id())) {
                most = Math.max(most, h.much);
            }
        }
        return most;
    }

    /** What is heard everywhere in a zone. */
    record Music(String key, SceneEntry entry, String sound, float volume) {}

    static List<Music> music() {
        List<Music> out = new ArrayList<>();
        for (Here h : here) {
            if (h.zone.json.has("sound")) {
                out.add(new Music("zone/" + h.zone.key, h.zone.entry, h.zone.json.get("sound").getAsString(), h.zone.json.get("volume").getAsFloat() * h.much));
            }
        }
        return out;
    }
}
