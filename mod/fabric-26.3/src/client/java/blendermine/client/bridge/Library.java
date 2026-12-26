package blendermine.client.bridge;

import blendermine.BlenderMine;
import blendermine.client.mixin.SpriteContentsAccessor;
import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Every block, item and creature of the game, for an asset library of Blender (see {@code library.py}): blocks and items as
 * the meshes the game draws, with one image of all their textures; creatures as skeletons (see {@link Rigs}). Asked once;
 * it takes a few seconds. The resource packs in use are those of the textures.
 */
public final class Library {
    private Library() {}

    private record Asset(String kind, String name, List<float[]> corners, List<Object> sprites) {}

    /** Posts everything to Blender, then "mc_library_done". */
    public static void send(Minecraft mc, int request, Consumer<Message> post) {
        List<Asset> assets = new ArrayList<>();
        RandomSource random = RandomSource.create(0);
        int blocks = 0, items = 0, creatures = 0;
        for (var block : BuiltInRegistries.BLOCK) {
            BlockState state = block.defaultBlockState();
            if (state.getRenderShape() != RenderShape.MODEL) {
                continue;
            }
            try {
                List<BlockStateModelPart> parts = new ArrayList<>();
                random.setSeed(0);
                mc.getModelManager().getBlockStateModelSet().get(state).collectParts(random, parts);
                Asset asset = new Asset("block", BuiltInRegistries.BLOCK.getKey(block).toString(), new ArrayList<>(), new ArrayList<>());
                for (BlockStateModelPart part : parts) {
                    for (int side = 0; side <= 6; side++) {
                        for (BakedQuad quad : part.getQuads(side == 6 ? null : Direction.from3DDataValue(side))) {
                            int color = 0xFFFFFF;
                            if (quad.materialInfo().isTinted()) {
                                var tint = mc.getBlockColors().getTintSource(state, quad.materialInfo().tintIndex());
                                color = tint == null ? 0x7CBD6B : tint.color(state) & 0xFFFFFF;
                            }
                            TextureAtlasSprite sprite = quad.materialInfo().sprite();
                            for (int i = 0; i < 4; i++) {
                                var p = quad.position(i);
                                long uv = quad.packedUV(i);
                                asset.corners.add(new float[] {p.x() - 0.5F, p.y(), p.z() - 0.5F, (UVPair.unpackU(uv) - sprite.getU0()) / (sprite.getU1() - sprite.getU0()),
                                        (UVPair.unpackV(uv) - sprite.getV0()) / (sprite.getV1() - sprite.getV0()), color});
                            }
                            asset.sprites.add(sprite);
                        }
                    }
                }
                if (!asset.corners.isEmpty()) {
                    assets.add(asset);
                    blocks++;
                }
            } catch (RuntimeException e) {
                // a block that cannot be drawn alone
            }
        }
        for (var item : BuiltInRegistries.ITEM) {
            try {
                ItemStack stack = new ItemStack(item);
                if (stack.isEmpty()) {
                    continue;
                }
                ItemStackRenderState state = new ItemStackRenderState();
                mc.getItemModelResolver().updateForTopItem(state, stack, ItemDisplayContext.FIXED, mc.level, null, 0);
                Map<String, Capture> shapes = new LinkedHashMap<>();
                Map<String, Object> textures = new LinkedHashMap<>();
                state.submit(new PoseStack(), Creatures.collector(shapes, textures, null), 0xF000F0, 0, 0);
                Asset asset = new Asset("item", BuiltInRegistries.ITEM.getKey(item).toString(), new ArrayList<>(), new ArrayList<>());
                shapes.forEach((name, capture) -> {
                    Object picture = textures.get(name);
                    if (picture == null) {
                        return;
                    }
                    for (int q = 0; q + 3 < capture.corners.size(); q += 4) {
                        for (int i = 0; i < 4; i++) {
                            float[] c = capture.corners.get(q + i);
                            asset.corners.add(new float[] {c[0] - 0.5F, c[1], c[2] - 0.5F, c[3], c[4], (int) c[5] & 0xFFFFFF});
                        }
                        asset.sprites.add(picture);
                    }
                });
                if (!asset.corners.isEmpty() && asset.corners.size() < 40_000) {
                    assets.add(asset);
                    items++;
                }
            } catch (RuntimeException e) {
                // an item drawn by something that needs a world
            }
        }
        post.accept(pack(assets, request));
        for (var type : BuiltInRegistries.ENTITY_TYPE) {
            try {
                Entity entity = type.create(mc.level, EntitySpawnReason.LOAD);
                if (entity instanceof LivingEntity) {
                    entity.setId(-1_000_000 - creatures); // never added to the world: it needs a number all the same
                    entity.setPos(mc.player.getX(), mc.player.getY() - 400, mc.player.getZ());
                    Message rig = Rigs.rig(mc, entity, "library");
                    if (rig != null) {
                        // a message is written when it is made: what is added goes into a new one
                        JsonObject json = rig.json.deepCopy();
                        json.addProperty("name", BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath());
                        json.addProperty("request", request);
                        byte[] blob = new byte[rig.blob().capacity()];
                        rig.blob().get(0, blob);
                        post.accept(Message.of(json, blob));
                        creatures++;
                    }
                }
            } catch (RuntimeException | LinkageError e) {
                // a creature that needs more than a world to exist
            }
        }
        JsonObject done = Message.json("mc_library_done");
        done.addProperty("request", request);
        done.addProperty("blocks", blocks);
        done.addProperty("items", items);
        done.addProperty("creatures", creatures);
        post.accept(Message.of(done));
        BlenderMine.LOG.info("Library for Blender: {} blocks, {} items, {} creatures", blocks, items, creatures);
    }

    /** One image of all the textures, and each asset as quads: position 3f, uv 2f (in the image), colour 4B. */
    private static Message pack(List<Asset> assets, int request) {
        Map<Object, Integer> cells = new LinkedHashMap<>();
        for (Asset asset : assets) {
            asset.sprites.forEach(sprite -> cells.putIfAbsent(key(sprite), cells.size()));
        }
        int cell = 32;
        int columns = Math.max(1, (int) Math.ceil(Math.sqrt(cells.size()))), rows = Math.max(1, (cells.size() + columns - 1) / columns);
        int width = columns * cell, height = rows * cell;
        int corners = assets.stream().mapToInt(a -> a.corners.size()).sum();
        ByteBuffer blob = ByteBuffer.allocate(width * height * 4 + corners * 24).order(ByteOrder.LITTLE_ENDIAN);
        Map<Object, Object> sources = new LinkedHashMap<>();
        for (Asset asset : assets) {
            asset.sprites.forEach(sprite -> sources.putIfAbsent(key(sprite), sprite));
        }
        for (Map.Entry<Object, Integer> entry : cells.entrySet()) {
            Object source = sources.get(entry.getKey());
            NativeImage image = null;
            boolean owned = false;
            int w = 1, h = 1;
            try {
                if (source instanceof TextureAtlasSprite sprite) {
                    SpriteContents contents = sprite.contents();
                    image = ((SpriteContentsAccessor) contents).blendermine$image();
                    w = contents.width();
                    h = contents.height();
                } else if (source instanceof Identifier location) {
                    var resource = Minecraft.getInstance().getResourceManager().getResource(location);
                    if (resource.isPresent()) {
                        try (var in = resource.get().open()) {
                            image = NativeImage.read(in);
                            owned = true;
                            w = image.getWidth();
                            h = image.getHeight();
                        }
                    }
                }
            } catch (java.io.IOException | RuntimeException e) {
                image = null;
            }
            int left = entry.getValue() % columns * cell, bottom = entry.getValue() / columns * cell;
            for (int py = 0; py < cell; py++) {
                for (int px = 0; px < cell; px++) {
                    int argb = image == null ? 0xFFFF00FF : image.getPixel(px * w / cell, h - 1 - py * h / cell);
                    blob.putInt(((bottom + py) * width + left + px) * 4, argb & 0xFF00FF00 | (argb & 0xFF) << 16 | argb >> 16 & 0xFF);
                }
            }
            if (owned) {
                image.close();
            }
        }
        blob.position(width * height * 4);
        JsonArray list = new JsonArray();
        for (Asset asset : assets) {
            JsonArray item = new JsonArray();
            item.add(asset.kind);
            item.add(asset.name);
            item.add(asset.corners.size());
            item.add(cells.get(key(asset.sprites.getFirst())));
            list.add(item);
            for (int i = 0; i < asset.corners.size(); i++) {
                float[] c = asset.corners.get(i);
                int index = cells.get(key(asset.sprites.get(i / 4)));
                blob.putFloat(c[0]).putFloat(-c[2]).putFloat(c[1]);
                blob.putFloat((index % columns + c[3]) / columns).putFloat((index / columns + 1 - c[4]) / rows);
                int color = (int) c[5];
                blob.put((byte) (color >> 16)).put((byte) (color >> 8)).put((byte) color).put((byte) -1);
            }
        }
        JsonObject json = Message.json("mc_library");
        json.addProperty("request", request);
        json.add("assets", list);
        json.addProperty("width", width);
        json.addProperty("height", height);
        json.addProperty("cell", cell);
        json.addProperty("columns", columns);
        return Message.of(json, blob.array());
    }

    private static Object key(Object sprite) {
        return sprite instanceof TextureAtlasSprite s ? s.atlasLocation() + "#" + s.contents().name() : sprite instanceof String ? sprite : String.valueOf(sprite);
    }
}
