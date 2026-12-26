package blendermine.client.bridge;

import blendermine.client.mixin.SpriteContentsAccessor;
import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Blocks of the world as a mesh for Blender: the very quads of their models (resource packs included), hidden faces
 * left out, and one image with the textures they use. Water and lava come as the game draws them; chests, signs, beds,
 * banners and heads as the game draws them too, with their lid, patterns and skins, and the texts of signs apart. Each
 * face knows the block it comes from: once it is deleted in Blender, that block is dug out of the world.
 */
public final class BlockExport {
    public static final int MAX_BLOCKS = 64 * 64 * 64;

    private record Corner(float x, float y, float z, float u, float v, int color) {}

    /**
     * @param sprite a {@link TextureAtlasSprite}, or the name of a texture of {@link #pictures}
     * @param block  the name of the block it belongs to: the material it gets in Blender, and the block it becomes again
     * @param cell   where that block is, from the corner of the box
     */
    private record Quad(Object sprite, Corner[] corners, String block, int[] cell) {}

    /** The textures of what block entities draw, by name: sprites or images of their own. */
    private static final Map<String, Object> pictures = new LinkedHashMap<>();
    /** The texts of signs: from the corner of the box, where they start, one pixel of the font to the right and down; the text; the colour. */
    private static final List<Object[]> texts = new ArrayList<>();

    private static String id(BlockState state) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private BlockExport() {}

    public static long volume(BlockPos from, BlockPos to) {
        return (to.getX() - from.getX() + 1L) * (to.getY() - from.getY() + 1L) * (to.getZ() - from.getZ() + 1L);
    }

    /** The blocks of a box as an editable object, or null if there is nothing in it. Alone: the scene was made for them. */
    public static Message blocks(ClientLevel level, SceneEntry scene, BlockPos from, BlockPos to, boolean alone) {
        pictures.clear();
        texts.clear();
        List<Quad> quads = collect(level, from, to);
        if (quads.isEmpty()) {
            return null;
        }
        // where the corner of the box is in the scene, in Blender's axes
        Vector3f corner = new Matrix4f().translation((float) scene.x(), (float) scene.y(), (float) scene.z()).rotateY((float) Math.toRadians(-scene.yaw()))
                .scale(scene.scale()).invert().transformPosition(new Vector3f(from.getX(), from.getY(), from.getZ()));
        JsonObject json = Message.json("import_blocks");
        json.addProperty("name", "Minecraft");
        json.addProperty("alone", alone);
        JsonArray location = new JsonArray();
        location.add(corner.x);
        location.add(-corner.z);
        location.add(corner.y);
        json.add("location", location);
        JsonArray written = new JsonArray();
        for (Object[] text : texts) {
            Matrix4f m = (Matrix4f) text[0];
            float x = (float) text[1], y = (float) text[2];
            Vector3f at = m.transformPosition(new Vector3f(x, y, 0)), right = m.transformDirection(new Vector3f(1, 0, 0)), down = m.transformDirection(new Vector3f(0, 1, 0));
            JsonArray item = new JsonArray();
            for (Vector3f v : new Vector3f[] {at, right, down}) {
                item.add(v.x);
                item.add(-v.z);
                item.add(v.y);
            }
            item.add((String) text[3]);
            item.add((int) text[4] & 0xFFFFFF);
            written.add(item);
        }
        json.add("texts", written);
        return pack(json, quads);
    }

    private static List<Quad> collect(ClientLevel level, BlockPos from, BlockPos to) {
        Minecraft mc = Minecraft.getInstance();
        BlockStateModelSet models = mc.getModelManager().getBlockStateModelSet();
        List<Quad> out = new ArrayList<>();
        List<BlockStateModelPart> parts = new ArrayList<>();
        RandomSource random = RandomSource.create();
        BlockPos.MutableBlockPos near = new BlockPos.MutableBlockPos();
        for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
            BlockState state = level.getBlockState(pos);
            net.minecraft.world.level.material.FluidState fluid = state.getFluidState();
            if (!fluid.isEmpty()) {
                fluid(mc, level, pos, state, fluid, from, out);
            }
            int[] cell = {pos.getX() - from.getX(), pos.getY() - from.getY(), pos.getZ() - from.getZ()};
            if (state.getRenderShape() != RenderShape.MODEL) {
                if (state.hasBlockEntity() && !drawn(mc, level, pos, state, cell, out)) { // drawn apart by the game
                    shape(level, pos, state, models.getParticleMaterial(state).sprite(), cell[0], cell[1], cell[2], cell, out);
                }
                continue;
            }
            int before = out.size();
            parts.clear();
            random.setSeed(state.getSeed(pos));
            models.get(state).collectParts(random, parts);
            Vec3 offset = state.getOffset(pos);
            float x = (float) (pos.getX() - from.getX() + offset.x), y = (float) (pos.getY() - from.getY() + offset.y),
                    z = (float) (pos.getZ() - from.getZ() + offset.z);
            for (BlockStateModelPart part : parts) {
                add(mc, level, pos, state, part.getQuads(null), x, y, z, cell, out);
                for (Direction side : Direction.values()) {
                    near.setWithOffset(pos, side);
                    boolean edge = near.getX() < from.getX() || near.getY() < from.getY() || near.getZ() < from.getZ() || near.getX() > to.getX()
                            || near.getY() > to.getY() || near.getZ() > to.getZ();
                    // what is cut out of the world is closed where it was cut
                    if (edge || Block.shouldRenderFace(state, level.getBlockState(near), side)) {
                        add(mc, level, pos, state, part.getQuads(side), x, y, z, cell, out);
                    }
                }
            }
            if (state.hasBlockEntity()) { // drawn apart by the game, sometimes over a model
                int now = out.size();
                if (!drawn(mc, level, pos, state, cell, out) && now == before) {
                    shape(level, pos, state, models.getParticleMaterial(state).sprite(), x, y, z, cell, out);
                }
            }
        }
        return out;
    }

    /** Water and lava, as the game draws them: their surface follows the flow. */
    private static void fluid(Minecraft mc, ClientLevel level, BlockPos pos, BlockState state, net.minecraft.world.level.material.FluidState fluid, BlockPos from,
                              List<Quad> out) {
        var model = mc.getModelManager().getFluidStateModelSet().get(fluid);
        List<TextureAtlasSprite> sprites = new ArrayList<>();
        for (var material : new net.minecraft.client.resources.model.sprite.Material.Baked[] {model.stillMaterial(), model.flowingMaterial(), model.overlayMaterial()}) {
            if (material != null) {
                sprites.add(material.sprite());
            }
        }
        float dx = pos.getX() - from.getX() - (pos.getX() & 15), dy = pos.getY() - from.getY() - (pos.getY() & 15), dz = pos.getZ() - from.getZ() - (pos.getZ() & 15);
        Capture capture = new Capture();
        new net.minecraft.client.renderer.block.FluidRenderer(mc.getModelManager().getFluidStateModelSet()).tesselate(level, pos, layer -> capture, state, fluid);
        for (int q = 0; q + 3 < capture.corners.size(); q += 4) {
            float[] first = capture.corners.get(q);
            TextureAtlasSprite sprite = sprites.stream().filter(s -> first[3] >= s.getU0() - 1e-6 && first[3] <= s.getU1() + 1e-6 && first[4] >= s.getV0() - 1e-6
                    && first[4] <= s.getV1() + 1e-6).findFirst().orElse(sprites.getFirst());
            Corner[] corners = new Corner[4];
            for (int i = 0; i < 4; i++) {
                float[] c = capture.corners.get(q + i);
                corners[i] = new Corner(c[0] + dx, c[1] + dy, c[2] + dz, (c[3] - sprite.getU0()) / (sprite.getU1() - sprite.getU0()),
                        (c[4] - sprite.getV0()) / (sprite.getV1() - sprite.getV0()), (int) c[5] & 0xFFFFFF);
            }
            out.add(new Quad(sprite, corners, id(fluid.createLegacyBlock()), new int[] {pos.getX() - from.getX(), pos.getY() - from.getY(), pos.getZ() - from.getZ()}));
        }
    }

    /** What the game draws for a block entity, as it draws it: false if it cannot be known. */
    private static boolean drawn(Minecraft mc, ClientLevel level, BlockPos pos, BlockState state, int[] cell, List<Quad> out) {
        var entity = level.getBlockEntity(pos);
        if (entity == null) {
            return false;
        }
        Map<String, Object> textures = new LinkedHashMap<>();
        Map<String, Capture> shapes = Creatures.blockEntity(mc, entity, cell[0], cell[1], cell[2], textures, texts);
        if (shapes == null) {
            return false;
        }
        int before = out.size();
        shapes.forEach((name, capture) -> {
            Object picture = textures.get(name);
            if (picture == null) {
                return;
            }
            pictures.putIfAbsent(name, picture);
            for (int q = 0; q + 3 < capture.corners.size(); q += 4) {
                Corner[] corners = new Corner[4];
                for (int i = 0; i < 4; i++) {
                    float[] c = capture.corners.get(q + i);
                    corners[i] = new Corner(c[0], c[1], c[2], c[3], c[4], (int) c[5] & 0xFFFFFF);
                }
                out.add(new Quad(picture instanceof TextureAtlasSprite sprite ? sprite : name, corners, id(state), cell));
            }
        });
        return out.size() > before;
    }

    /** Blocks the game draws apart, when what it draws cannot be known: only their shape, with the texture of their particles. */
    private static void shape(ClientLevel level, BlockPos pos, BlockState state, TextureAtlasSprite sprite, float x, float y, float z, int[] cell, List<Quad> out) {
        for (net.minecraft.world.phys.AABB b : state.getShape(level, pos).toAabbs()) {
            float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ, x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
            float[][][] faces = {
                    {{x0, y1, z0}, {x0, y1, z1}, {x1, y1, z1}, {x1, y1, z0}},
                    {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}},
                    {{x1, y1, z0}, {x1, y0, z0}, {x0, y0, z0}, {x0, y1, z0}},
                    {{x0, y1, z1}, {x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}},
                    {{x0, y1, z0}, {x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}},
                    {{x1, y1, z1}, {x1, y0, z1}, {x1, y0, z0}, {x1, y1, z0}}};
            for (int f = 0; f < 6; f++) {
                Corner[] corners = new Corner[4];
                for (int i = 0; i < 4; i++) {
                    float[] p = faces[f][i];
                    float u = f < 2 ? p[0] : f < 4 ? p[0] : p[2], v = f < 2 ? p[2] : 1 - p[1];
                    corners[i] = new Corner(x + p[0], y + p[1], z + p[2], u, v, 0xFFFFFF);
                }
                out.add(new Quad(sprite, corners, id(state), cell));
            }
        }
    }

    private static void add(Minecraft mc, ClientLevel level, BlockPos pos, BlockState state, List<BakedQuad> quads, float x, float y, float z, int[] cell, List<Quad> out) {
        for (BakedQuad quad : quads) {
            int color = 0xFFFFFF;
            if (quad.materialInfo().isTinted()) {
                BlockTintSource tint = mc.getBlockColors().getTintSource(state, quad.materialInfo().tintIndex());
                if (tint != null) {
                    color = tint.colorInWorld(state, level, pos);
                }
            }
            TextureAtlasSprite sprite = quad.materialInfo().sprite();
            Corner[] corners = new Corner[4];
            for (int i = 0; i < 4; i++) {
                Vector3fc p = quad.position(i);
                float u = (UVPair.unpackU(quad.packedUV(i)) - sprite.getU0()) / (sprite.getU1() - sprite.getU0());
                float v = (UVPair.unpackV(quad.packedUV(i)) - sprite.getV0()) / (sprite.getV1() - sprite.getV0());
                corners[i] = new Corner(x + p.x(), y + p.y(), z + p.z(), u, v, color);
            }
            out.add(new Quad(sprite, corners, id(state), cell));
        }
    }

    /** The pixels of a texture: ARGB at x, y from the top. */
    private record Picture(NativeImage image, int width, int height, boolean owned) {}

    private static Picture picture(Object key) {
        if (key instanceof TextureAtlasSprite sprite) {
            SpriteContents contents = sprite.contents();
            return new Picture(((SpriteContentsAccessor) contents).blendermine$image(), contents.width(), contents.height(), false);
        }
        Object source = pictures.get((String) key);
        if (source instanceof TextureAtlasSprite sprite) {
            return picture(sprite);
        }
        Minecraft mc = Minecraft.getInstance();
        try {
            net.minecraft.resources.Identifier location = (net.minecraft.resources.Identifier) source;
            var resource = mc.getResourceManager().getResource(location);
            if (resource.isPresent()) {
                try (java.io.InputStream in = resource.get().open()) {
                    NativeImage image = NativeImage.read(in);
                    return new Picture(image, image.getWidth(), image.getHeight(), true);
                }
            }
            if (mc.getTextureManager().getTexture(location) instanceof net.minecraft.client.renderer.texture.DynamicTexture dynamic && dynamic.getPixels() != null) {
                return new Picture(dynamic.getPixels(), dynamic.getPixels().getWidth(), dynamic.getPixels().getHeight(), false);
            }
        } catch (java.io.IOException | RuntimeException e) {
            blendermine.BlenderMine.LOG.warn("The texture {} cannot go to Blender", key, e);
        }
        NativeImage white = new NativeImage(1, 1, false);
        white.setPixel(0, 0, -1);
        return new Picture(white, 1, 1, true);
    }

    private static Message pack(JsonObject json, List<Quad> quads) {
        Map<Object, Integer> cells = new LinkedHashMap<>();
        Map<Object, Picture> images = new LinkedHashMap<>();
        int cell = 1;
        for (Quad quad : quads) {
            if (cells.putIfAbsent(quad.sprite, cells.size()) == null) {
                Picture picture = picture(quad.sprite);
                images.put(quad.sprite, picture);
                cell = Math.max(cell, Math.max(picture.width(), picture.height()));
            }
        }
        cell = Math.min(cell, 256);
        int columns = Math.max(1, (int) Math.ceil(Math.sqrt(cells.size()))), rows = Math.max(1, (cells.size() + columns - 1) / columns);
        int width = columns * cell, height = rows * cell;
        ByteBuffer blob = ByteBuffer.allocate(width * height * 4 + quads.size() * 4 * 24 + quads.size() * 2 + quads.size() * 12).order(ByteOrder.LITTLE_ENDIAN);
        for (Map.Entry<Object, Integer> entry : cells.entrySet()) {
            Picture picture = images.get(entry.getKey());
            int left = entry.getValue() % columns * cell, bottom = entry.getValue() / columns * cell;
            for (int py = 0; py < cell; py++) {
                for (int px = 0; px < cell; px++) {
                    // the first frame of an animated texture; a small sprite is enlarged to its cell
                    int argb = picture.image().getPixel(px * picture.width() / cell, picture.height() - 1 - py * picture.height() / cell);
                    blob.putInt(((bottom + py) * width + left + px) * 4, argb & 0xFF00FF00 | (argb & 0xFF) << 16 | argb >> 16 & 0xFF);
                }
            }
        }
        images.values().stream().filter(Picture::owned).forEach(picture -> picture.image().close());
        blob.position(width * height * 4);
        for (Quad quad : quads) {
            int index = cells.get(quad.sprite);
            for (Corner c : quad.corners) {
                blob.putFloat(c.x).putFloat(-c.z).putFloat(c.y);
                blob.putFloat((index % columns + c.u) / columns).putFloat((index / columns + 1 - c.v) / rows);
                blob.put((byte) (c.color >> 16)).put((byte) (c.color >> 8)).put((byte) c.color).put((byte) -1);
            }
        }
        Map<String, Integer> blocks = new LinkedHashMap<>();
        for (Quad quad : quads) {
            blob.putShort((short) (int) blocks.computeIfAbsent(quad.block, b -> blocks.size()));
        }
        for (Quad quad : quads) {
            blob.putInt(quad.cell[0]).putInt(quad.cell[1]).putInt(quad.cell[2]);
        }
        json.addProperty("cells", true);
        JsonArray names = new JsonArray();
        blocks.keySet().forEach(names::add);
        json.add("blocks", names);
        json.addProperty("texture", "Minecraft Blocks");
        json.addProperty("width", width);
        json.addProperty("height", height);
        json.addProperty("quads", quads.size());
        return Message.of(json, blob.array());
    }
}
