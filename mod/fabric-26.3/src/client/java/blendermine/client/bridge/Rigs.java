package blendermine.client.bridge;

import blendermine.BlenderMine;
import blendermine.client.mixin.ModelPartAccessor;
import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * A creature of the game as a model with its skeleton, for Blender: one bone for each part of the model of the game, at
 * its pivot, and its boxes weighted to it. The same parts, at each tick, are what motion capture records.
 *
 * <p>The rig stands at the origin, looking along -Y, in Blender's axes; one block is one unit.
 */
public final class Rigs {
    private Rigs() {}

    /** From the space of a model to that of the rig: as the game does for living things, then turned to Blender's axes. */
    private static final Matrix4f BASE = new Matrix4f(-1, 0, 0, 0, 0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 1) // (x, y, z) -> (-x, z, y)
            .mul(new Matrix4f().scale(-1, -1, 1).translate(0, -1.501F, 0));

    private record Part(String name, int parent, Matrix4f matrix) {}

    /** The model of a living thing and its state of now; null for what is not drawn as one. */
    private static Object[] model(Minecraft mc, Entity entity, float partial) {
        EntityRenderer<?, ?> renderer = mc.getEntityRenderDispatcher().getRenderer(entity);
        if (!(renderer instanceof LivingEntityRenderer<?, ?, ?> living)) {
            return null;
        }
        EntityRenderState state = mc.getEntityRenderDispatcher().extractEntity(entity, partial);
        return new Object[] {living.getModel(), state, living};
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Part> parts(Model model, Object state, boolean rest, List<float[]> corners) {
        if (rest) {
            model.resetPose();
        } else {
            ((Model) model).setupAnim(state);
        }
        List<Part> out = new ArrayList<>();
        PoseStack pose = new PoseStack();
        pose.last().pose().set(BASE);
        walk(model.root(), "root", -1, pose, out, corners);
        return out;
    }

    private static void walk(ModelPart part, String name, int parent, PoseStack pose, List<Part> out, List<float[]> corners) {
        pose.pushPose();
        part.translateAndRotate(pose);
        int index = out.size();
        out.add(new Part(name, parent, new Matrix4f(pose.last().pose())));
        ModelPartAccessor access = (ModelPartAccessor) (Object) part;
        if (corners != null && part.visible) {
            Vector3f p = new Vector3f();
            for (ModelPart.Cube cube : access.blendermine$cubes()) {
                for (ModelPart.Polygon polygon : cube.polygons) {
                    for (ModelPart.Vertex vertex : polygon.vertices()) {
                        pose.last().pose().transformPosition(vertex.x() / 16F, vertex.y() / 16F, vertex.z() / 16F, p);
                        corners.add(new float[] {p.x, p.y, p.z, vertex.u(), 1 - vertex.v(), index});
                    }
                }
            }
        }
        for (Map.Entry<String, ModelPart> child : access.blendermine$children().entrySet()) {
            walk(child.getValue(), child.getKey(), index, pose, out, corners);
        }
        pose.popPose();
    }

    private static JsonArray rows(Matrix4f m) {
        JsonArray out = new JsonArray();
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                out.add(Math.round(m.get(c, r) * 1e5) / 1e5);
            }
        }
        return out;
    }

    /** The rig of a creature as message "mc_rig": bones, then the image, then the corners of its faces. Null if it has none. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Message rig(Minecraft mc, Entity entity, String purpose) {
        try {
            Object[] found = model(mc, entity, 1);
            if (found == null) {
                return null;
            }
            List<float[]> corners = new ArrayList<>();
            List<Part> parts = parts((Model) found[0], found[1], true, corners);
            JsonObject json = Message.json("mc_rig");
            json.addProperty("purpose", purpose);
            json.addProperty("name", entity.getName().getString());
            json.addProperty("entity", net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
            JsonArray bones = new JsonArray();
            for (Part part : parts) {
                JsonArray bone = new JsonArray();
                bone.add(part.name);
                bone.add(part.parent);
                bone.add(rows(part.matrix));
                bones.add(bone);
            }
            json.add("bones", bones);
            Identifier texture = ((LivingEntityRenderer) found[2]).getTextureLocation((net.minecraft.client.renderer.entity.state.LivingEntityRenderState) found[1]);
            Message image = texture == null ? null : Creatures.image(mc, texture);
            int width = image == null ? 1 : image.integer("width"), height = image == null ? 1 : image.integer("height");
            json.addProperty("width", width);
            json.addProperty("height", height);
            json.addProperty("texture", texture == null ? "" : texture.toString());
            json.addProperty("corners", corners.size());
            ByteBuffer blob = ByteBuffer.allocate(width * height * 4 + corners.size() * 24).order(ByteOrder.LITTLE_ENDIAN);
            if (image != null) {
                blob.put(image.blob().duplicate());
            } else {
                blob.putInt(-1);
            }
            for (float[] c : corners) {
                blob.putFloat(c[0]).putFloat(c[1]).putFloat(c[2]).putFloat(c[3]).putFloat(c[4]).putInt((int) c[5]);
            }
            return Message.of(json, blob.array());
        } catch (RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("The skeleton of a {} cannot go to Blender", entity.getType(), e);
            return null;
        }
    }

    /** The creature looked at; or the nearest living thing within 16 blocks; or the player ("self" asks for the player). */
    public static Entity target(Minecraft mc, String which) {
        if (mc.player == null || mc.level == null) {
            return null;
        }
        if ("self".equals(which)) {
            return mc.player;
        }
        if (mc.crosshairPickEntity instanceof net.minecraft.world.entity.LivingEntity looked) {
            return looked;
        }
        Entity best = null;
        double nearest = 16 * 16;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity != mc.player && entity instanceof net.minecraft.world.entity.LivingEntity && entity.distanceToSqr(mc.player) < nearest) {
                nearest = entity.distanceToSqr(mc.player);
                best = entity;
            }
        }
        return best != null ? best : mc.player;
    }

    /** Where each part of the rig is now, 16 numbers each (rows), in the order of {@link #rig}; null if it cannot be known. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static float[] pose(Minecraft mc, Entity entity, float partial) {
        try {
            Object[] found = model(mc, entity, partial);
            if (found == null) {
                return null;
            }
            List<Part> parts = parts((Model) found[0], found[1], false, null);
            float[] out = new float[parts.size() * 16];
            for (int i = 0; i < parts.size(); i++) {
                Matrix4f m = parts.get(i).matrix;
                for (int r = 0; r < 4; r++) {
                    for (int c = 0; c < 4; c++) {
                        out[i * 16 + r * 4 + c] = m.get(c, r);
                    }
                }
            }
            return out;
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }
}
