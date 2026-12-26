package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.Creations;
import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Scenes that are the look of an item, held, worn, on the ground or in the inventory ({@code item:} wearers). They go
 * through the entity pipelines of the game, so shader packs draw them as any held item or piece of armour.
 */
public final class SceneItems {
    public static final String PREFIX = "item:";
    /** Beyond this, a scene is too heavy to be written again at every frame. */
    private static final int MAX_CORNERS = 60_000;
    /** Blender (x, y, z) to the space of an item: its middle at (0.5, 0.5, 0.5), the front of Blender (-Y) towards +Z. */
    public static final Matrix4f ITEM = new Matrix4f(1, 0, 0, 0, 0, 0, -1, 0, 0, 1, 0, 0, 0.5F, 0.5F, 0.5F, 1);
    /** Blender to a part of a model of the game (y down, front -Z): see {@code HumanoidArmorLayerMixin}. */
    public static final Matrix4f PART = new Matrix4f(1, 0, 0, 0, 0, 0, 1, 0, 0, -1, 0, 0, 0, 0, 0, 1);
    private static final Map<String, Identifier> textures = new HashMap<>();
    private static final Map<String, Identifier> white = new HashMap<>();
    /** For the tests. */
    public static int drawn;

    private SceneItems() {}

    /** The scene that stands for this item, or null. */
    public static ClientScene scene(ItemStack stack) {
        Studio studio = BlenderMineClient.studio();
        if (studio == null || stack.isEmpty()) {
            return null;
        }
        Creations.Creation creation = Creations.of(stack.getItem());
        if (creation != null) {
            return creation(creation);
        }
        ClientScene weapon = weapon(studio, stack);
        if (weapon != null) {
            return weapon;
        }
        String wearer = PREFIX + BuiltInRegistries.ITEM.getKey(stack.getItem());
        for (ClientScene scene : studio.scenes()) {
            if (wearer.equals(scene.entry().wearer()) && !scene.entry().hidden() && scene.model() != null) {
                return scene;
            }
        }
        return null;
    }

    /** Of a weapon (see {@code Weapons} of the server): the hand of the game holds the origin, and what goes up in Blender goes away from it. */
    private static final Matrix4f HAND = new Matrix4f().translation(0.2F, 0.2F, 0.5F).rotateZ((float) (-Math.PI / 4)).mul(new Matrix4f(1, 0, 0, 0, 0, 0, -1, 0, 0, 1, 0, 0, 0, 0, 0, 1));
    private static final Map<SceneModel, Matrix4f> icons = new java.util.WeakHashMap<>();

    private static ClientScene weapon(Studio studio, ItemStack stack) {
        var data = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        String id = data == null ? null : data.copyTag().getString("blendermine_scene").orElse(null);
        ClientScene scene = id == null ? null : studio.scene(id);
        return scene != null && scene.model() != null && scene.model().extra("weapon") != null ? scene : null;
    }

    private static final Map<SceneModel, java.util.Set<String>> hidden = new java.util.WeakHashMap<>();
    private static final Map<SceneModel, blendermine.core.link.Message> hiddenOf = new java.util.WeakHashMap<>();

    /** The objects that a weapon or a boss shoots: seen neither in the hand nor on the creature. */
    static java.util.Set<String> shot(SceneModel model) {
        var weapon = model.extra("weapon") != null ? model.extra("weapon") : model.extra("boss");
        if (weapon == null) {
            return java.util.Set.of();
        }
        if (hiddenOf.get(model) != weapon) {
            java.util.Set<String> found = new java.util.HashSet<>();
            found.add(weapon.string("shot"));
            if (weapon.json.has("attacks")) {
                weapon.json.getAsJsonArray("attacks").forEach(a -> {
                    if (a.getAsJsonObject().has("shot")) {
                        found.add(a.getAsJsonObject().get("shot").getAsString());
                    }
                });
            }
            hidden.put(model, found);
            hiddenOf.put(model, weapon);
        }
        return hidden.get(model);
    }

    /** What is shown of an item: the frame of its animation or -1, and whether it is in the inventory. */
    public record Shown(ClientScene scene, float frame, boolean icon) {}

    /** @param holder who has it in the hand, or null */
    public static Shown shown(ClientScene scene, net.minecraft.world.entity.LivingEntity holder, boolean icon) {
        float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        return new Shown(scene, icon ? -1 : Worn.strike(scene, holder, partial), icon);
    }

    private static Matrix4f mapping(Shown shown) {
        SceneModel model = shown.scene.model();
        if (model == null || model.extra("weapon") == null) {
            return fitted.getOrDefault(shown.scene, ITEM);
        }
        return !shown.icon ? HAND : icons.computeIfAbsent(model, m -> { // all of it, across
            Vector3f low = new Vector3f(Float.MAX_VALUE), high = new Vector3f(-Float.MAX_VALUE);
            bounds(m, low, high);
            if (low.x > high.x) {
                return HAND;
            }
            float size = Math.max(high.x - low.x, Math.max(high.y - low.y, high.z - low.z)) * shown.scene.entry().scale();
            return new Matrix4f().translation(0.5F, 0.5F, 0.5F).rotateZ((float) (-Math.PI / 4)).mul(new Matrix4f(1, 0, 0, 0, 0, 0, -1, 0, 0, 1, 0, 0, 0, 0, 0, 1))
                    .scale(1.2F / Math.max(size, 1e-3F)).translate(-(low.x + high.x) / 2 * shown.scene.entry().scale(), -(low.y + high.y) / 2 * shown.scene.entry().scale(),
                            -(low.z + high.z) / 2 * shown.scene.entry().scale());
        });
    }

    private static void bounds(SceneModel model, Vector3f low, Vector3f high) {
        Vector3f p = new Vector3f();
        java.util.Set<String> shot = shot(model);
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            float[] m = instance.matrix();
            for (int i = 0; mesh != null && m[15] != 0 && !shot.contains(instance.key()) && i < mesh.corners(); i++) {
                float x = mesh.data().getFloat(i * SceneModel.CORNER), y = mesh.data().getFloat(i * SceneModel.CORNER + 4), z = mesh.data().getFloat(i * SceneModel.CORNER + 8);
                p.set(m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]);
                low.min(p);
                high.max(p);
            }
        }
    }

    private static final Map<Creations.Creation, ClientScene> creations = new HashMap<>();
    /** The scenes of creations, whatever their size, in the space of an item. */
    private static final Map<ClientScene, Matrix4f> fitted = new HashMap<>();

    private static ClientScene creation(Creations.Creation creation) {
        return creations.computeIfAbsent(creation, one -> {
            SceneModel model = one.model();
            if (model == null) {
                return null;
            }
            Vector3f low = new Vector3f(Float.MAX_VALUE), high = new Vector3f(-Float.MAX_VALUE);
            bounds(model, low, high);
            ClientScene scene = ClientScene.still("mod" + Integer.toHexString(one.id.hashCode()), one.name, model);
            if (low.x <= high.x) {
                float size = Math.max(high.x - low.x, Math.max(high.y - low.y, high.z - low.z));
                fitted.put(scene, new Matrix4f(ITEM).scale(1 / Math.max(size, 1e-3F)).translate(-(low.x + high.x) / 2, -(low.y + high.y) / 2, -(low.z + high.z) / 2));
            }
            return scene;
        });
    }

    public static final SpecialModelRenderer<Shown> SPECIAL = new SpecialModelRenderer<>() {
        @Override
        public void submit(Shown shown, PoseStack pose, SubmitNodeCollector collector, int light, int overlay, boolean foil, int outline) {
            if (shown != null) {
                SceneItems.submit(shown.scene, pose, collector, light, overlay, mapping(shown), shown.frame);
            }
        }

        @Override
        public void getExtents(Consumer<Vector3fc> output) {
            output.accept(new Vector3f(0, 0, 0));
            output.accept(new Vector3f(1, 1, 1));
        }

        @Override
        public Shown extractArgument(ItemStack stack) {
            ClientScene scene = scene(stack);
            return scene == null ? null : shown(scene, null, false);
        }
    };

    /** A scene to draw as those of the world: where it is, around the eyes, from the axes of Blender. */
    record Held(ClientScene scene, Matrix4f pose, float frame) {}

    private static final int MOST = 64;

    /** A shader pack draws the hand in two times: what is solid, then what is not. */
    public static void beginHand() {
        hand = true;
    }
    /** Of this frame: in the hand of who plays, and elsewhere in the world. */
    static final List<Held> inHand = new ArrayList<>(), around = new ArrayList<>();
    /** The game is listing what it draws in the world, or in the hand. */
    public static boolean listing, hand;

    /** The scene, as it is at this moment of its animation, through {@code mapping} and the pose. In the world, with all its materials. */
    public static void submit(ClientScene scene, PoseStack pose, SubmitNodeCollector collector, int light, int overlay, Matrix4f mapping) {
        submit(scene, pose, collector, light, overlay, mapping, -1);
    }

    private static void submit(ClientScene scene, PoseStack pose, SubmitNodeCollector collector, int light, int overlay, Matrix4f mapping, float frame) {
        List<Held> list = hand ? inHand : listing ? around : null;
        if (list != null && list.size() < MOST && scene.model() != null) {
            list.add(new Held(scene, new Matrix4f(pose.last().pose()).mul(mapping).scale(scene.entry().scale()), frame));
            if (!hand || !Shaders.active()) { // the shader pack draws the hand by itself, and its materials come over it
                drawn++;
                return;
            }
        }
        write(scene, pose, collector, light, overlay, mapping, frame, scene.entry().scale());
    }

    /** Writes it as the game does its own items. */
    static void write(ClientScene scene, PoseStack pose, SubmitNodeCollector collector, int light, int overlay, Matrix4f mapping, float stride, float scale) {
        drawn++;
        SceneModel model = scene.model();
        if (model == null) {
            return;
        }
        SceneModel.Animation animation = scene.entry().playing() || stride >= 0 ? model.animation() : null;
        java.util.Set<String> shot = shot(model);
        float frame = 0;
        if (animation != null && Minecraft.getInstance().level != null) {
            frame = stride >= 0 ? stride : (float) (Minecraft.getInstance().level.getGameTime() / 20.0 * animation.fps % animation.frames);
        }
        Map<String, List<float[]>> byTexture = new HashMap<>(); // per texture and blending: the triangles, ready
        int corners = 0;
        float[] sampled = new float[16];
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            if (mesh == null || mesh.corners() == 0 || shot.contains(instance.key()) || (corners += mesh.corners()) > MAX_CORNERS) {
                continue;
            }
            float[] m = animation != null && animation.matrix(instance.key(), frame, sampled) ? sampled : instance.matrix();
            if (m[15] == 0) {
                continue;
            }
            Matrix4f place = new Matrix4f(mapping).scale(scale).mul(new Matrix4f(m[0], m[4], m[8], m[12], m[1], m[5], m[9], m[13], m[2], m[6], m[10], m[14],
                    m[3], m[7], m[11], m[15]));
            ByteBuffer data = mesh.data();
            for (SceneModel.Range range : mesh.ranges()) {
                SceneModel.Material material = model.material(range.material());
                String key = texture(scene, model, material) + (material != null && material.blend() ? "#blend" : "");
                List<float[]> list = byTexture.computeIfAbsent(key, k -> new ArrayList<>());
                float[] tint = material == null ? new float[] {0.8F, 0.8F, 0.8F, 1} : material.color();
                Vector3f p = new Vector3f(), n = new Vector3f();
                for (int i = range.first(); i < range.first() + range.count(); i++) {
                    int o = i * SceneModel.CORNER;
                    place.transformPosition(data.getFloat(o), data.getFloat(o + 4), data.getFloat(o + 8), p);
                    place.transformDirection(data.get(o + 20) / 127F, data.get(o + 21) / 127F, data.get(o + 22) / 127F, n).normalize();
                    int r = Math.round((data.get(o + 24) & 255) * tint[0]), g = Math.round((data.get(o + 25) & 255) * tint[1]);
                    int b = Math.round((data.get(o + 26) & 255) * tint[2]), a = Math.round((data.get(o + 27) & 255) * tint[3]);
                    list.add(new float[] {p.x, p.y, p.z, data.getFloat(o + 12), data.getFloat(o + 16), n.x, n.y, n.z,
                            Float.intBitsToFloat(Math.min(a, 255) << 24 | Math.min(r, 255) << 16 | Math.min(g, 255) << 8 | Math.min(b, 255))});
                }
            }
        }
        for (Map.Entry<String, List<float[]>> entry : byTexture.entrySet()) {
            boolean blend = entry.getKey().endsWith("#blend");
            Identifier texture = Identifier.parse(blend ? entry.getKey().substring(0, entry.getKey().length() - 6) : entry.getKey());
            RenderType type = blend ? RenderTypes.entityTranslucent(texture) : RenderTypes.entityCutout(texture);
            List<float[]> corners3 = entry.getValue();
            collector.submitCustomGeometry(pose, type, (at, buffer) -> corners(at, buffer, corners3, light, overlay));
        }
    }

    /** Triangles as the quads of entities: the last corner twice. */
    private static void corners(PoseStack.Pose pose, VertexConsumer buffer, List<float[]> corners, int light, int overlay) {
        for (int i = 0; i + 2 < corners.size(); i += 3) {
            for (int k = 0; k < 4; k++) {
                float[] c = corners.get(i + Math.min(k, 2));
                buffer.addVertex(pose, c[0], c[1], c[2]).setColor(Float.floatToRawIntBits(c[8])).setUv(c[3], c[4]).setOverlay(overlay).setLight(light)
                        .setNormal(pose, c[5], c[6], c[7]);
            }
        }
    }

    /** The image of a material as a texture of the game; plain white if it has none. */
    private static String texture(ClientScene scene, SceneModel model, SceneModel.Material material) {
        SceneModel.Texture image = material == null || material.texture().isEmpty() ? null : model.texture(material.texture());
        if (image == null) {
            return white.computeIfAbsent("white", k -> register("white", 1, 1, ByteBuffer.wrap(new byte[] {-1, -1, -1, -1}))).toString();
        }
        String key = scene.entry().id() + "/" + image.id() + "#" + image.revision();
        Identifier known = textures.get(key);
        if (known == null) {
            known = register("item/" + Integer.toHexString(key.hashCode()), image.width(), image.height(), image.pixels());
            textures.put(key, known);
        }
        return known.toString();
    }

    private static Identifier register(String name, int width, int height, ByteBuffer pixels) {
        Identifier id = BlenderMine.id("scene/" + name);
        NativeImage image = new NativeImage(width, height, false);
        for (int y = 0; y < height; y++) { // bottom row first, as the UV of Blender expect: v = 0 is the first row
            for (int x = 0; x < width; x++) {
                int at = (y * width + x) * 4;
                image.setPixel(x, y, (pixels.get(at + 3) & 255) << 24 | (pixels.get(at) & 255) << 16 | (pixels.get(at + 1) & 255) << 8 | pixels.get(at + 2) & 255);
            }
        }
        Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "Blender " + name, image));
        return id;
    }

    /** The world is left: the textures go. */
    public static void clear() {
        textures.values().forEach(id -> Minecraft.getInstance().getTextureManager().release(id));
        textures.clear();
        inHand.clear();
        around.clear();
    }
}
