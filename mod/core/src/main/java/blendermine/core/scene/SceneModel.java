package blendermine.core.scene;

import blendermine.core.link.Message;
import blendermine.core.physics.Physical;
import blendermine.core.script.SceneScripts;
import blendermine.core.water.Water;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * A Blender scene as Minecraft shows it. Built from the messages of the bridge, live or saved: the display file
 * of a scene is nothing but the messages that rebuild it, so there is one format and one reader.
 *
 * <p>Positions are in Blender's axes (Z up); {@link #toMinecraft} changes them.
 */
public final class SceneModel {
    /** Bytes of a corner: position 3f, uv 2f, normal 4b, colour 4B. */
    public static final int CORNER = 28;

    public record Range(String material, int first, int count) {}

    /** @param index the vertex of each corner (animated shapes move vertices, not corners) */
    public record Mesh(String id, int revision, int corners, int vertices, List<Range> ranges, ByteBuffer data, Message source) {
        public int vertexOf(int corner) {
            return data.getInt(corners * CORNER + corner * 4);
        }

        /** Each is its own: to compare all the vertices, or to count with them, at every frame would take most of its time. */
        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    /**
     * What light does at the surface of a material (see looks.py). Colours of light are linear.
     *
     * @param normal    an image of its relief, or empty; {@code relief}, how strong it is
     * @param glow      an image multiplied with {@code shine}, the light it gives; or empty
     * @param occlusion multiplied with the blue of the image of the surface
     * @param specular  what it reflects when seen from the front, from 0 to 1
     * @param soft      light goes a little inside it
     * @param film      how thick the film on it is, in nanometres (0: none), multiplied with the alpha of the image of the surface
     * @param grain     brushed metal: a spot of light is as long as 1 / grain, and as wide as grain; 1 for a round one
     * @param grainTurn turned by so many turns, from around an axis of the object (grainAlong 1, 2, 3: X, Y, Z of Blender) or along the U of its image (0)
     * @param cut       its opacity is all or nothing
     */
    public record Finish(String normal, float relief, String glow, float[] shine, float occlusion, float specular, float[] specularTint, float ior, float transmission,
                         float soft, float coat, float coatRoughness, float[] coatTint, float sheen, float[] sheenTint, boolean cut, float film, float filmIor, float grain, float grainTurn, int grainAlong) {
        /** @param emission as on a screen: the scenes saved before 0.9 say nothing else */
        static Finish of(JsonObject json, float[] emission) {
            float[] one = {1, 1, 1}, shine = new float[3];
            for (int i = 0; i < 3; i++) {
                shine[i] = (float) Math.pow(Math.max(0, emission[i]), 2.2);
            }
            return new Finish(text(json, "normal"), number(json, "relief", 1), text(json, "glow"), colors(json, "shine", shine), number(json, "occlusion", 1),
                    number(json, "specular", 0.04F), colors(json, "specularTint", one), Math.max(1, number(json, "ior", 1.5F)), number(json, "transmission", 0),
                    number(json, "soft", 0), number(json, "coat", 0), number(json, "coatRoughness", 0.03F), colors(json, "coatTint", one),
                    number(json, "sheen", 0), colors(json, "sheenTint", one), json.has("cut") && json.get("cut").getAsBoolean(),
                    number(json, "film", 0), Math.max(1, number(json, "filmIor", 1.33F)), Math.clamp(number(json, "grain", 1), 0.02F, 50), number(json, "grainTurn", 0),
                    (int) number(json, "grainAlong", 3));
        }

        private static String text(JsonObject json, String name) {
            return json.has(name) ? json.get(name).getAsString() : "";
        }

        private static float number(JsonObject json, String name, float otherwise) {
            float value = json.has(name) ? json.get(name).getAsFloat() : otherwise;
            return Float.isFinite(value) ? value : otherwise;
        }

        private static float[] colors(JsonObject json, String name, float[] otherwise) {
            float[] value = json.has(name) ? floats(json, name) : otherwise;
            return value.length >= 3 ? value : otherwise;
        }

        /** How much it mirrors what is around, where it does the most: 0 for chalk. */
        public float mirrors(Material material) {
            float smooth = 1 - material.roughness(), own = Math.max(material.metallic(), Math.min(1, specular * 12)) * smooth;
            if (!material.surface().isEmpty() || film > 0) {
                own = Math.max(own, 0.6F); // its image says where
            }
            return Math.max(own, Math.max(coat * (1 - coatRoughness), transmission));
        }
    }

    /** @param surface an image whose red is the roughness, green the metal and blue the ambient occlusion, multiplied with the numbers; or empty */
    public record Material(String id, float[] color, float metallic, float roughness, float[] emission, String texture, boolean nearest, boolean cull,
                           boolean blend, String surface, Finish finish, List<Layer> layers, Message source) {
        static Material of(JsonObject json, Message source) {
            List<Layer> layers = new ArrayList<>();
            if (json.has("layers")) {
                for (JsonElement e : json.getAsJsonArray("layers")) {
                    JsonObject layer = e.getAsJsonObject();
                    layers.add(new Layer(of(layer, source), Finish.number(layer, "weight", 1), Finish.colors(layer, "plain", new float[] {1, 1, 1}), Finish.text(layer, "mask")));
                }
            }
            float[] emission = floats(json, "emission");
            return new Material(Finish.text(json, "id"), floats(json, "color"), Finish.number(json, "metallic", 0), Finish.number(json, "roughness", 0.5F), emission,
                    Finish.text(json, "texture"), flag(json, "nearest"), flag(json, "cull"), flag(json, "blend"), Finish.text(json, "surface"), Finish.of(json, emission),
                    List.copyOf(layers), source);
        }

        private static boolean flag(JsonObject json, String name) {
            return json.has(name) && json.get(name).getAsBoolean();
        }

        /** The images it needs. */
        public List<String> images() {
            List<String> out = new ArrayList<>(List.of(texture, surface, finish.normal, finish.glow));
            for (Layer layer : layers) {
                out.add(layer.mask);
                out.addAll(layer.material.images());
            }
            out.removeIf(String::isEmpty);
            return out;
        }

        /** Light goes through some of it, bent. */
        public boolean glassy() {
            return finish.transmission > 0.01F && metallic < 0.99F || layers.stream().anyMatch(layer -> layer.material.glassy());
        }

        /** How much it mirrors what is around, where it does the most: 0 for chalk. */
        public float mirrors() {
            float most = finish.mirrors(this);
            for (Layer layer : layers) {
                most = Math.max(most, layer.weight * layer.material.mirrors());
            }
            return most;
        }
    }

    /**
     * One of the shaders that a Mix Shader (or an Add Shader) puts together; the material itself is then what all of them look like from afar.
     *
     * @param weight how much of it there is
     * @param plain  the colour of the whole material
     * @param mask   an image: the colour of the whole material, and how much of this shader there is in its alpha; or empty
     */
    public record Layer(Material material, float weight, float[] plain, String mask) {}

    /** RGBA8, bottom row first. */
    /** @param frames more than one for a film: the images one after the other, {@code fps} a second */
    public record Texture(String id, int revision, int width, int height, int frames, float fps, Message source) {
        /** Of the first image. It may have to be uncompressed: ask once, not for each pixel. */
        public ByteBuffer pixels() {
            return Films.encoded(this) ? Films.frame(this, 0) : source.blob();
        }

        @Override
        public boolean equals(Object other) {
            return this == other; // as a mesh
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    /**
     * @param matrix row by row, as Blender writes it
     * @param solid  nobody walks through it
     */
    public record Instance(String key, String mesh, float[] matrix, boolean solid) {}

    /** @param frames how many shapes it keeps, one every {@code every} frames of the animation: a long one keeps fewer */
    public record ShapeTrack(int vertices, float[] min, float[] size, int offset, int frames, int every) {}

    /** The baked timeline. */
    public static final class Animation {
        /** Of the timeline; then, up to {@link #total}, what creatures do (see {@code extra("clips")}). */
        public final int frames, total;
        public final float fps;
        /** The frame of Blender's timeline that comes first, and how many are between two. */
        public final int start, step;
        public final Map<String, Integer> objects = new LinkedHashMap<>();
        public final Map<String, ShapeTrack> meshes = new LinkedHashMap<>();
        /** Of the meshes whose number of vertices changes. */
        public final Map<String, Book> books = new LinkedHashMap<>();
        private final ByteBuffer data;

        /** How much room it takes. */
        public long bytes() {
            return data.capacity();
        }

        private final Message source;
        private final Water.Track water;

        Animation(Message message) {
            total = message.integer("frames");
            frames = message.json.has("main") ? Math.min(total, message.integer("main")) : total;
            fps = Math.max(0.01F, message.number("fps", 24));
            start = message.integer("start");
            step = Math.max(1, message.integer("step"));
            data = message.blob();
            source = message;
            int offset = 0;
            for (JsonElement key : message.json.getAsJsonArray("objects")) {
                objects.put(key.getAsString(), offset);
                offset += total * 64;
            }
            for (JsonElement element : message.json.getAsJsonArray("meshes")) {
                JsonObject mesh = element.getAsJsonObject();
                int vertices = mesh.get("vertices").getAsInt();
                int every = mesh.has("every") ? Math.max(1, mesh.get("every").getAsInt()) : 1, kept = mesh.has("frames") ? mesh.get("frames").getAsInt() : total;
                meshes.put(mesh.get("id").getAsString(), new ShapeTrack(vertices, floats(mesh, "min"), floats(mesh, "size"), offset, kept, every));
                offset += kept * vertices * 6;
            }
            JsonArray settings = message.json.getAsJsonArray("water");
            if (offset + (settings == null ? 0 : (long) settings.size() * frames * 4) > data.capacity()) {
                throw new IllegalArgumentException("Animation shorter than announced");
            }
            water = settings == null || settings.isEmpty() ? null : new Water.Track(settings, data, offset, frames);
            if (message.json.has("books")) {
                for (JsonElement element : message.json.getAsJsonArray("books")) {
                    Book book = new Book(element.getAsJsonObject(), data, frames);
                    books.put(book.mesh, book);
                }
            }
        }

        /** The settings of the water at a (fractional) frame, after some whole loops; false if it does not change. */
        public boolean water(double frame, double loops, float[] out, double[] grown) {
            if (water == null) {
                return false;
            }
            water.at(frame, loops, out, grown);
            return true;
        }

        public float mostWater(Water.Key key) {
            return water == null ? 0 : water.most(key);
        }

        public boolean changesWater() {
            return water != null;
        }

        public float seconds() {
            return frames / fps;
        }

        /** The matrix of an object at a (fractional) frame, or false if it does not move. */
        public boolean matrix(String key, float frame, float[] out) {
            Integer offset = objects.get(key);
            if (offset == null) {
                return false;
            }
            int a = Math.min((int) frame, total - 1), b = Math.min(a + 1, a < frames ? frames - 1 : total - 1); // the timeline does not run into a clip
            float t = frame - a;
            for (int i = 0; i < 16; i++) {
                float va = data.getFloat(offset + (a * 16 + i) * 4), vb = data.getFloat(offset + (b * 16 + i) * 4);
                out[i] = va + (vb - va) * t;
            }
            return true;
        }

        /** The vertices of a mesh at a (fractional) frame: x, y, z each. */
        public void shape(ShapeTrack track, float frame, float[] out) {
            float at = frame / track.every;
            int main = (frames + track.every - 1) / track.every;
            int a = Math.min((int) at, track.frames - 1), b = Math.min(a + 1, a < main ? Math.min(main, track.frames) - 1 : track.frames - 1);
            float t = Math.min(1, at - a);
            int oa = track.offset + a * track.vertices * 6, ob = track.offset + b * track.vertices * 6;
            for (int v = 0; v < track.vertices; v++) {
                for (int k = 0; k < 3; k++) {
                    int i = v * 3 + k;
                    float va = data.getShort(oa + i * 2) & 0xFFFF, vb = data.getShort(ob + i * 2) & 0xFFFF;
                    out[i] = track.min[k] + (va + (vb - va) * t) / 65535F * track.size[k];
                }
            }
        }
    }

    private final Map<String, Mesh> meshes = new LinkedHashMap<>();
    private final Map<String, Material> materials = new LinkedHashMap<>();
    private final Map<String, Texture> textures = new LinkedHashMap<>();
    private final Map<String, Instance> instances = new LinkedHashMap<>();
    private Animation animation;
    private SceneScripts scripts;
    private Message lamps, speakers;
    private Water water;
    private Water.Flow flow;
    private final Map<String, Message> sounds = new LinkedHashMap<>();
    /** What else the scene does, by kind: sun, post, sky, particles, cutscene, clips, look, item. See {@code extras.py}. */
    private final Map<String, Message> extras = new LinkedHashMap<>();
    private Physical physical;
    private boolean physicalKnown;
    private Animation inherited;
    private int revision, changes;
    private int frame;
    private boolean playing;

    public SceneModel() {}

    /** Keeps the animation of the previous state until the next bake, which follows only if something changed. */
    public SceneModel(Animation animation) {
        inherited = animation;
    }

    /** Applies one message; those that are not about the scene are ignored. */
    public void apply(Message m) {
        changes++;
        switch (m.type()) {
            case "reset" -> {
                meshes.clear();
                materials.clear();
                textures.clear();
                instances.clear();
                scripts = null;
                lamps = null;
                speakers = null;
                water = null;
                flow = null;
                sounds.clear();
                extras.clear();
                physicalKnown = false;
                animation = inherited;
                inherited = null;
            }
            case "mesh" -> {
                List<Range> ranges = new ArrayList<>();
                for (JsonElement e : m.json.getAsJsonArray("ranges")) {
                    JsonArray r = e.getAsJsonArray();
                    ranges.add(new Range(r.get(0).getAsString(), r.get(1).getAsInt(), r.get(2).getAsInt()));
                }
                int corners = m.integer("corners");
                ByteBuffer data = m.blob();
                if (data.capacity() < (long) corners * (CORNER + 4)) {
                    throw new IllegalArgumentException("Mesh shorter than announced");
                }
                meshes.put(m.string("id"), new Mesh(m.string("id"), ++revision, corners, m.integer("vertices"), List.copyOf(ranges), data, m));
            }
            case "material" -> materials.put(m.string("id"), Material.of(m.json, m));
            case "texture" -> {
                int bytes = m.blobSize();
                int width = m.integer("width"), height = m.integer("height");
                int frames = Math.max(1, m.integer("frames"));
                if ("jpeg".equals(m.string("encoding"))) {
                    if (width < 1 || height < 1 || bytes < (frames + 1) * 4) {
                        throw new IllegalArgumentException("Film shorter than announced");
                    }
                } else if (width < 1 || height < 1 || bytes < (long) width * height * 4 * frames) {
                    throw new IllegalArgumentException("Texture shorter than announced");
                }
                Message kept = blendermine.core.link.Packer.keep(m);
                Texture known = textures.get(m.string("id"));
                if (known == null || known.source != kept) { // the same image again: nothing new to draw
                    textures.put(m.string("id"), new Texture(m.string("id"), ++revision, width, height, frames, m.number("fps", 10), kept));
                }
            }
            case "objects" -> {
                ByteBuffer matrices = m.blob();
                int i = 0;
                for (JsonElement e : m.json.getAsJsonArray("items")) {
                    JsonArray item = e.getAsJsonArray();
                    float[] matrix = new float[16];
                    for (int k = 0; k < 16; k++) {
                        matrix[k] = matrices.getFloat((i * 16 + k) * 4);
                    }
                    instances.put(item.get(0).getAsString(), new Instance(item.get(0).getAsString(), item.get(1).getAsString(), matrix,
                            item.size() > 2 && item.get(2).getAsBoolean()));
                    i++;
                }
            }
            case "remove" -> {
                m.json.getAsJsonArray("objects").forEach(e -> instances.remove(e.getAsString()));
                m.json.getAsJsonArray("meshes").forEach(e -> meshes.remove(e.getAsString()));
            }
            case "anim" -> animation = m.integer("frames") > 0 ? new Animation(m) : null;
            case "lamps" -> lamps = m;
            case "speakers" -> speakers = m;
            case "water" -> water = m.json.getAsJsonArray("names").isEmpty() ? null : new Water(m);
            case "flow" -> flow = m.integer("frames") > 0 ? new Water.Flow(m) : null;
            case "sound" -> sounds.put(m.string("id"), m);
            case "scripts" -> scripts = new SceneScripts(m);
            case "extra" -> {
                physicalKnown &= !m.string("kind").equals("physics") && !m.string("kind").equals("breakable");
                if (m.flag("none")) {
                    extras.remove(m.string("kind"));
                } else {
                    extras.put(m.string("kind"), m);
                }
            }
            case "commit" -> {
                frame = m.integer("frame");
                playing = m.flag("playing");
            }
            default -> {
            }
        }
    }

    public Collection<Instance> instances() {
        return instances.values();
    }

    public Mesh mesh(String id) {
        return meshes.get(id);
    }

    public Collection<Mesh> meshes() {
        return meshes.values();
    }

    public Collection<Material> materials() {
        return materials.values();
    }

    public Material material(String id) {
        return materials.get(id);
    }

    public Texture texture(String id) {
        return textures.get(id);
    }

    public Collection<Texture> textures() {
        return textures.values();
    }

    public Animation animation() {
        return animation;
    }

    /** What lights the blocks around: x, y, z in Blender's axes, and a level from 1 to 15 each. */
    public JsonArray lamps() {
        return lamps == null ? new JsonArray() : lamps.json.getAsJsonArray("items");
    }

    /** Speakers: x, y, z in Blender's axes, the sound, volume, pitch, distance. */
    public JsonArray speakers() {
        return speakers == null ? new JsonArray() : speakers.json.getAsJsonArray("items");
    }

    /** What it does to the water of Minecraft, or null. */
    public Water water() {
        return water;
    }

    /** What the water does all along the timeline, while it is edited; otherwise null. */
    public Water.Flow flow() {
        return flow;
    }

    /** Mono, 16 bits, {@code rate} samples a second; null if unknown. */
    public Message sound(String id) {
        return sounds.get(id);
    }

    /** The kinds it has: for the tests. */
    public java.util.Set<String> extraKinds() {
        return extras.keySet();
    }

    /** What the scene does of this kind, or null: see {@code extras.py} in the add-on. */
    public Message extra(String kind) {
        return extras.get(kind);
    }

    /** What falls and what breaks, or null. */
    public Physical physical() {
        if (!physicalKnown) {
            physicalKnown = true;
            Physical found = extras.containsKey("physics") || extras.containsKey("breakable") ? new Physical(extras.get("physics"), extras.get("breakable")) : null;
            physical = found == null || found.empty() ? null : found;
        }
        return physical;
    }

    /** Its objects move by themselves in the world: scripts, or physics. */
    public boolean moves() {
        return scripts != null && !scripts.empty() || physical() != null;
    }

    /** Null without any. */
    public SceneScripts scripts() {
        return scripts;
    }

    /** Raised by every change. */
    public int changes() {
        return changes;
    }

    public int frame() {
        return frame;
    }

    /** Blender's timeline is running. */
    public boolean playing() {
        return playing;
    }

    public boolean empty() {
        return instances.isEmpty();
    }

    // ---------------------------------------------------------------- saving

    /** The messages that rebuild this scene, without what it no longer uses. */
    public List<Message> snapshot() {
        List<Message> out = new ArrayList<>();
        out.add(Message.of(Message.json("reset")));
        List<String> usedMaterials = java.util.stream.Stream.concat(meshes.values().stream().flatMap(m -> m.ranges.stream()).map(Range::material),
                animation == null ? java.util.stream.Stream.empty() : animation.books.values().stream().flatMap(b -> b.materials().stream())).distinct().toList();
        List<String> usedTextures = new ArrayList<>();
        for (String id : usedMaterials) {
            Material material = materials.get(id);
            for (String image : material == null ? List.<String>of() : material.images()) {
                if (!usedTextures.contains(image)) {
                    usedTextures.add(image);
                }
            }
        }
        if (water != null) {
            for (String id : List.of(water.texture, water.textureB)) {
                if (!id.isEmpty() && !usedTextures.contains(id)) {
                    usedTextures.add(id);
                }
            }
        }
        usedTextures.forEach(id -> {
            if (textures.containsKey(id)) {
                out.add(textures.get(id).source);
            }
        });
        usedMaterials.forEach(id -> {
            if (materials.containsKey(id)) {
                out.add(materials.get(id).source);
            }
        });
        meshes.values().forEach(m -> out.add(m.source));
        JsonObject objects = Message.json("objects");
        JsonArray items = new JsonArray();
        ByteBuffer matrices = ByteBuffer.allocate(instances.size() * 64).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (Instance instance : instances.values()) {
            JsonArray item = new JsonArray();
            item.add(instance.key);
            item.add(instance.mesh);
            item.add(instance.solid);
            items.add(item);
            for (float f : instance.matrix) {
                matrices.putFloat(f);
            }
        }
        objects.add("items", items);
        out.add(Message.of(objects, matrices.array()));
        if (animation != null) {
            out.add(animation.source);
        }
        if (scripts != null && !scripts.empty()) {
            out.add(scripts.source);
        }
        if (!lamps().isEmpty()) {
            out.add(lamps);
        }
        if (water != null) {
            out.add(water.message());
        }
        if (!speakers().isEmpty()) {
            for (var speaker : speakers()) {
                Message sound = sounds.get(speaker.getAsJsonArray().get(3).getAsString());
                if (sound != null && !out.contains(sound)) {
                    out.add(sound);
                }
            }
            out.add(speakers);
        }
        out.addAll(extras.values());
        JsonObject commit = Message.json("commit");
        commit.addProperty("frame", frame);
        out.add(Message.of(commit));
        return out;
    }

    public static void write(List<Message> messages, OutputStream out) throws IOException {
        try (OutputStream zip = new BufferedOutputStream(new GZIPOutputStream(out, 1 << 16) {
            {
                def.setLevel(Deflater.BEST_SPEED);
            }
        }, 1 << 16)) {
            for (Message message : messages) {
                message.write(zip);
            }
        }
    }

    public static byte[] toBytes(List<Message> messages) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            write(messages, out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    public static List<Message> messages(InputStream in) throws IOException {
        List<Message> out = new ArrayList<>();
        try (InputStream zip = new BufferedInputStream(new GZIPInputStream(in, 1 << 16), 1 << 16)) {
            for (Message m = Message.read(zip); m != null; m = Message.read(zip)) {
                out.add(m.type().equals("texture") ? blendermine.core.link.Packer.keep(m) : m);
            }
        }
        return out;
    }

    public static SceneModel read(InputStream in) throws IOException {
        SceneModel scene = new SceneModel();
        try {
            messages(in).forEach(scene::apply);
        } catch (RuntimeException e) {
            throw new IOException("Damaged scene", e);
        }
        return scene;
    }

    // ---------------------------------------------------------------- math

    /** Blender (X right, Y forward, Z up) to Minecraft (X east, Y up, Z south): a matrix, row by row. */
    public static float[] toMinecraft(float[] m) {
        float[] out = new float[16];
        System.arraycopy(m, 0, out, 0, 4);
        System.arraycopy(m, 8, out, 4, 4);
        for (int i = 0; i < 4; i++) {
            out[8 + i] = -m[4 + i];
        }
        System.arraycopy(m, 12, out, 12, 4);
        return out;
    }

    static float[] floats(JsonObject json, String name) {
        JsonArray array = json.getAsJsonArray(name);
        float[] out = new float[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsFloat();
        }
        return out;
    }

    @Override
    public String toString() {
        return instances.size() + " objects, " + meshes.size() + " meshes, " + materials.size() + " materials, " + textures.size() + " textures"
                + (animation == null ? "" : ", " + animation.frames + " frames");
    }
}
