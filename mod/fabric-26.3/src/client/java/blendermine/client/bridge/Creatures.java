package blendermine.client.bridge;

import blendermine.BlenderMine;
import blendermine.client.Replay;
import blendermine.client.mixin.RenderSetupAccessor;
import blendermine.client.mixin.RenderTypeAccessor;
import blendermine.client.mixin.SpriteContentsAccessor;
import blendermine.client.render.Worn;
import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MeshView;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.FabricTextureAtlas;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * The mobs and players around, for Blender: the very models of the game in the pose of the moment, with their textures.
 * They are seen in the MC Viewport, and stop the lights of Blender. What they hold and wear, what lies on the ground and
 * the blocks that fall are there too. What is made of nothing like that is a box.
 */
final class Creatures {
    private static final int MAX = 64, MAX_QUADS = 12_000;
    private static final double REACH = 48;
    private static final String PLAIN = "";

    private record Piece(String texture, boolean self) {}

    private final Set<String> sent = new HashSet<>();
    /** What Blender has: a creature that only breathes is not worth starting an image again. */
    private String known = "";
    private float[] places = new float[0];
    private static final float STILL = 0.06F;
    private boolean warned;

    void forget() {
        sent.clear();
        known = "";
    }

    void update(Minecraft mc, Vec3 eyes, BlockPos origin, double reach, Consumer<Message> post) {
        double far = Math.min(REACH, Math.max(16, reach));
        List<Entity> near = new ArrayList<>();
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!entity.isRemoved() && !entity.isInvisible() && !entity.isSpectator() && entity.distanceToSqr(eyes) < far * far && !Replay.hides(entity)) {
                near.add(entity);
            }
        }
        near.sort(Comparator.comparingDouble(entity -> entity.distanceToSqr(eyes)));
        Map<Piece, List<float[]>> pieces = new LinkedHashMap<>();
        Map<String, Object> textures = new LinkedHashMap<>();
        int quads = 0;
        for (Entity entity : near.subList(0, Math.min(MAX, near.size()))) {
            boolean self = entity == mc.player;
            Map<String, Capture> shape = Worn.of(entity) == null ? shape(mc, entity, textures) : null;
            int count = shape == null ? 0 : shape.values().stream().mapToInt(c -> c.corners.size() / 4).sum();
            if (shape == null) {
                box(pieces.computeIfAbsent(new Piece(PLAIN, self), k -> new ArrayList<>()), entity);
                quads += 6;
                continue;
            }
            if (quads + count > MAX_QUADS) {
                break;
            }
            quads += count;
            shape.forEach((texture, capture) -> pieces.computeIfAbsent(new Piece(texture, self), k -> new ArrayList<>())
                    .addAll(capture.corners.subList(0, capture.corners.size() / 4 * 4)));
        }
        JsonArray items = new JsonArray();
        ByteBuffer blob = ByteBuffer.allocate(pieces.values().stream().mapToInt(List::size).sum() * 24).order(ByteOrder.LITTLE_ENDIAN);
        for (Map.Entry<Piece, List<float[]>> piece : pieces.entrySet()) {
            JsonArray item = new JsonArray();
            String texture = piece.getKey().texture;
            if (!texture.equals(PLAIN) && sent.add(texture)) {
                Message message = texture(mc, texture, textures.get(texture));
                if (message != null) {
                    post.accept(message);
                }
            }
            item.add(texture);
            item.add(piece.getValue().size() / 4);
            item.add(piece.getKey().self);
            items.add(item);
            for (float[] c : piece.getValue()) {
                // the world, from the corner of the first section, with the axes of Blender
                blob.putFloat(round(c[0])).putFloat(round(-c[2])).putFloat(round(c[1])).putFloat(c[3]).putFloat(1 - c[4]);
                int color = (int) c[5];
                blob.put((byte) (color >> 16)).put((byte) (color >> 8)).put((byte) color).put((byte) -1);
            }
        }
        Vec3 from = eyes.subtract(origin.getX(), origin.getY(), origin.getZ());
        float[] now = new float[blob.capacity() / 24 * 3];
        boolean moved = now.length != places.length || !items.toString().equals(known);
        for (int i = 0; i < now.length; i++) {
            now[i] = blob.getFloat(i / 3 * 24 + i % 3 * 4);
            moved = moved || Math.abs(now[i] - places[i]) > STILL;
        }
        if (!moved) {
            return;
        }
        known = items.toString();
        places = now;
        JsonObject json = Message.json("mc_entities");
        json.add("items", items);
        JsonArray eye = new JsonArray();
        eye.add(from.x);
        eye.add(-from.z);
        eye.add(from.y);
        json.add("eyes", eye);
        post.accept(Message.of(json, blob.array()));
    }

    private static float round(float v) {
        return Math.round(v * 256) / 256F;
    }

    // ---------------------------------------------------------------- shapes

    /** What the game draws for it, which may be nothing; or null if it cannot be known. */
    private Map<String, Capture> shape(Minecraft mc, Entity entity, Map<String, Object> textures) {
        Map<String, Capture> out = new LinkedHashMap<>();
        try {
            EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
            EntityRenderState state = dispatcher.extractEntity(entity, 1);
            state.shadowPieces.clear();
            state.displayFireAnimation = false;
            if (state instanceof ItemEntityRenderState) {
                state.ageInTicks = 0; // it would turn for ever, and no image would be finished
            }
            BlockPos origin = WorldFeed.INSTANCE.origin();
            SubmitNodeCollector[] collector = new SubmitNodeCollector[1];
            // only what is solid matters: the rest (names, leashes, particles) is answered with nothing
            collector[0] = collector(out, textures, null);
            dispatcher.submit(state, new CameraRenderState(), entity.getX() - origin.getX(), entity.getY() - origin.getY(), entity.getZ() - origin.getZ(),
                    new PoseStack(), collector[0]);
        } catch (Throwable e) {
            if (!warned) {
                warned = true;
                BlenderMine.LOG.warn("A creature ({}) goes to Blender as a box", entity.getType(), e);
            }
            return null;
        }
        return out;
    }

    /** Keeps what is solid, and the texts if a list is given; the rest (names, leashes, particles) is answered with nothing. */
    static SubmitNodeCollector collector(Map<String, Capture> out, Map<String, Object> textures, List<Object[]> texts) {
        return (SubmitNodeCollector) Proxy.newProxyInstance(Creatures.class.getClassLoader(), new Class<?>[] {SubmitNodeCollector.class},
                (proxy, method, arguments) -> answer(proxy, method, arguments, out, textures, texts));
    }

    /**
     * What the game draws for a chest, a sign, a bed, a banner or a head, placed at x, y, z; and its texts: the matrix of
     * the font, where it starts, the text, its colour. Null if it cannot be known.
     */
    static Map<String, Capture> blockEntity(Minecraft mc, net.minecraft.world.level.block.entity.BlockEntity entity, float x, float y, float z,
                                            Map<String, Object> textures, List<Object[]> texts) {
        Map<String, Capture> out = new LinkedHashMap<>();
        try {
            var dispatcher = mc.getBlockEntityRenderDispatcher();
            dispatcher.prepare(Vec3.atCenterOf(entity.getBlockPos()));
            var state = dispatcher.tryExtractRenderState(entity, 1, null, false);
            if (state == null) {
                return null;
            }
            PoseStack pose = new PoseStack();
            pose.translate(x, y, z);
            dispatcher.submit(state, pose, collector(out, textures, texts), new CameraRenderState());
        } catch (Throwable e) {
            BlenderMine.LOG.warn("A {} goes to Blender as its shape only", entity.getType(), e);
            return null;
        }
        return out;
    }

    private static Object answer(Object proxy, Method method, Object[] arguments, Map<String, Capture> out, Map<String, Object> textures, List<Object[]> texts)
            throws Throwable {
        if (method.getName().equals("order")) {
            return proxy;
        }
        if (texts != null && method.getName().equals("submitText") && arguments.length >= 7) {
            StringBuilder text = new StringBuilder();
            ((net.minecraft.util.FormattedCharSequence) arguments[3]).accept((index, style, code) -> {
                text.appendCodePoint(code);
                return true;
            });
            if (!text.toString().isBlank()) {
                texts.add(new Object[] {new org.joml.Matrix4f(((PoseStack) arguments[0]).last().pose()), arguments[1], arguments[2], text.toString(), arguments[6]});
            }
            return null;
        }
        if (method.getName().equals("submitModel") && arguments.length == 9 && arguments[3] instanceof RenderType) {
            model(arguments, out, textures);
            return null;
        }
        switch (method.getName()) {
            case "submitItem" -> {
                quads((PoseStack) arguments[0], ((ItemQuads) arguments[6]).all(), (int[]) arguments[5], out, textures);
                mesh(arguments, (int[]) arguments[5], out, textures);
                return null;
            }
            case "submitBlockModel" -> {
                // Fabric has its own variant, with more arguments, where a mesh may stand for the parts
                int[] tints = new int[0];
                for (Object argument : arguments) {
                    tints = argument instanceof int[] found ? found : tints;
                }
                for (Object argument : arguments) {
                    if (argument instanceof List<?> parts) {
                        for (Object part : parts) {
                            part((PoseStack) arguments[0], (BlockStateModelPart) part, tints, out, textures);
                        }
                    }
                }
                mesh(arguments, tints, out, textures);
                return null;
            }
            case "submitMovingBlock" -> {
                MovingBlockRenderState moving = (MovingBlockRenderState) arguments[1];
                List<BlockStateModelPart> parts = new ArrayList<>();
                Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(moving.blockState)
                        .collectParts(RandomSource.create(moving.blockState.getSeed(moving.randomSeedPos)), parts);
                for (BlockStateModelPart part : parts) {
                    part((PoseStack) arguments[0], part, new int[0], out, textures);
                }
                return null;
            }
            case "submitCustomGeometry" -> { // a scene of Blender in the hand, for one
                RenderType type = (RenderType) arguments[1];
                if (type.pipeline().getLocation().getPath().contains("entity")) {
                    ((SubmitNodeCollector.CustomGeometryRenderer) arguments[2]).render(((PoseStack) arguments[0]).last(), capture(texture(type), out, textures));
                }
                return null;
            }
            default -> {}
        }
        if (method.isDefault()) {
            return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, arguments);
        }
        return switch (method.getName()) {
            case "toString" -> "Blenmine";
            case "hashCode" -> 0;
            case "equals" -> proxy == arguments[0];
            default -> null;
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void model(Object[] a, Map<String, Capture> out, Map<String, Object> textures) {
        RenderType type = (RenderType) a[3];
        String name = type.pipeline().getLocation().getPath();
        // what shines over the same surface (eyes, charged creepers, enchantments) would only fight with it
        if (name.contains("eyes") || name.contains("swirl") || name.contains("glint") || name.contains("outline")) {
            return;
        }
        UvMapping mapping = (UvMapping) a[7];
        // a part of a larger image (shields, chests): only that part goes to Blender
        boolean sprite = mapping instanceof TextureAtlasSprite;
        Capture capture = capture(sprite ? mapping : texture(type), out, textures);
        Model model = (Model) a[0];
        model.setupAnim(a[1]);
        model.renderToBuffer((PoseStack) a[2], mapping == null || sprite ? capture : mapping.wrap(capture), 0, 0, (int) a[6]);
    }

    /** The image of a kind of surface, or null. */
    private static Identifier texture(RenderType type) {
        return ((RenderSetupAccessor) (Object) ((RenderTypeAccessor) type).blendermine$state()).blendermine$textures().entrySet().stream()
                .filter(e -> e.getKey().equals("Sampler0")).map(e -> location(e.getValue())).findFirst().orElse(null);
    }

    /** @param texture an {@link Identifier}, a {@link TextureAtlasSprite}, or null */
    private static Capture capture(Object texture, Map<String, Capture> out, Map<String, Object> textures) {
        String name = texture == null ? PLAIN : texture instanceof TextureAtlasSprite sprite ? sprite.atlasLocation() + "#" + sprite.contents().name() : texture.toString();
        if (texture != null) {
            textures.put(name, texture);
        }
        return out.computeIfAbsent(name, k -> new Capture());
    }

    /** The faces that go through the meshes of Fabric, if there are. */
    private static void mesh(Object[] arguments, int[] tints, Map<String, Capture> out, Map<String, Object> textures) {
        for (Object argument : arguments) {
            if (argument instanceof MeshView mesh) {
                List<BakedQuad> quads = new ArrayList<>();
                mesh.forEach(quad -> {
                    var atlas = Minecraft.getInstance().getTextureManager().getTexture(quad.atlas().getTextureLocation());
                    quads.add(quad.toBakedQuad(((FabricTextureAtlas) atlas).spriteFinder().find(quad)));
                });
                quads((PoseStack) arguments[0], quads, tints, out, textures);
            }
        }
    }

    private static void part(PoseStack pose, BlockStateModelPart part, int[] tints, Map<String, Capture> out, Map<String, Object> textures) {
        for (int side = 0; side <= 6; side++) {
            quads(pose, part.getQuads(side == 6 ? null : Direction.from3DDataValue(side)), tints, out, textures);
        }
    }

    /** Two faces at the same place, as the grass over the dirt, are black in EEVEE: the second goes a little out. */
    private static void quads(PoseStack pose, List<BakedQuad> quads, int[] tints, Map<String, Capture> out, Map<String, Object> textures) {
        Map<Object, Integer> places = new HashMap<>();
        for (BakedQuad quad : quads) {
            int before = places.merge(List.of(quad.direction(), middle(quad)), 1, Integer::sum) - 1;
            quad(pose, quad, before * 0.004F, tints, out, textures);
        }
    }

    private static Vector3f middle(BakedQuad quad) {
        Vector3f sum = new Vector3f();
        for (int i = 0; i < 4; i++) {
            sum.add(quad.position(i));
        }
        return sum.mul(256).round(); // of 1/1024 of a block
    }

    /** A face of an item or of a block, with the coordinates of its own image rather than of the large one. */
    private static void quad(PoseStack pose, BakedQuad quad, float rise, int[] tints, Map<String, Capture> out, Map<String, Object> textures) {
        TextureAtlasSprite sprite = quad.materialInfo().sprite();
        Capture capture = capture(sprite, out, textures);
        int tint = quad.materialInfo().tintIndex(), color = tint >= 0 && tint < tints.length ? tints[tint] : -1;
        for (int i = 0; i < 4; i++) {
            long uv = quad.packedUV(i);
            capture.addVertex(pose.last(), new Vector3f(quad.direction().getUnitVec3f()).mul(rise).add(quad.position(i))).setColor(color).setUv((UVPair.unpackU(uv) - sprite.getU0()) / (sprite.getU1() - sprite.getU0()),
                    (UVPair.unpackV(uv) - sprite.getV0()) / (sprite.getV1() - sprite.getV0()));
        }
    }

    private static Identifier location(Object binding) {
        try {
            Method method = binding.getClass().getDeclaredMethod("location");
            method.setAccessible(true);
            return (Identifier) method.invoke(binding);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static void box(List<float[]> out, Entity entity) {
        BlockPos origin = WorldFeed.INSTANCE.origin();
        AABB b = entity.getBoundingBox().move(-origin.getX(), -origin.getY(), -origin.getZ());
        float color = entity instanceof ItemEntity ? 0xE8C547 : 0x9A9A9A;
        float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ, x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
        float[][][] faces = {
                {{x0, y1, z0}, {x0, y1, z1}, {x1, y1, z1}, {x1, y1, z0}}, {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}},
                {{x1, y1, z0}, {x1, y0, z0}, {x0, y0, z0}, {x0, y1, z0}}, {{x0, y1, z1}, {x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}},
                {{x0, y1, z0}, {x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}}, {{x1, y1, z1}, {x1, y0, z1}, {x1, y0, z0}, {x1, y1, z0}}};
        for (float[][] face : faces) {
            for (float[] p : face) {
                out.add(new float[] {p[0], p[1], p[2], 0, 0, color});
            }
        }
    }

    // ---------------------------------------------------------------- textures

    /** RGBA8, bottom row first; or null if its pixels are only on the graphics card. */
    private static Message texture(Minecraft mc, String name, Object source) {
        try {
            if (source instanceof TextureAtlasSprite sprite) {
                return texture(name, ((SpriteContentsAccessor) sprite.contents()).blendermine$image(), sprite.contents().width(), sprite.contents().height());
            }
            Identifier location = (Identifier) source;
            var resource = mc.getResourceManager().getResource(location);
            if (resource.isPresent()) {
                try (InputStream in = resource.get().open(); NativeImage image = NativeImage.read(in)) {
                    return texture(name, image, image.getWidth(), image.getHeight());
                }
            }
            if (mc.getTextureManager().getTexture(location) instanceof DynamicTexture dynamic && dynamic.getPixels() != null) {
                return texture(name, dynamic.getPixels(), dynamic.getPixels().getWidth(), dynamic.getPixels().getHeight());
            }
        } catch (java.io.IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The texture {} cannot go to Blender", name, e);
        }
        return null;
    }

    /** The image of a texture, as message "mc_entity_texture" (RGBA8, bottom row first); null if it cannot be read. */
    static Message image(Minecraft mc, Identifier texture) {
        return texture(mc, texture.toString(), texture);
    }

    /** Of an image that is animated, the first frame, which is at the top. */
    private static Message texture(String name, NativeImage image, int w, int h) {
        byte[] out = new byte[w * h * 4];
        for (int y = 0, i = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = image.getPixel(x, h - 1 - y);
                out[i++] = (byte) (argb >> 16);
                out[i++] = (byte) (argb >> 8);
                out[i++] = (byte) argb;
                out[i++] = (byte) (argb >> 24);
            }
        }
        JsonObject json = Message.json("mc_entity_texture");
        json.addProperty("name", name);
        json.addProperty("width", w);
        json.addProperty("height", h);
        return Message.of(json, out);
    }
}
