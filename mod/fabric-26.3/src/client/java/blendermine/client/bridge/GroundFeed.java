package blendermine.client.bridge;

import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import blendermine.net.ScenePayload;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** The natural ground, for {@code ground.py}: which blocks are earth and stone, and what they look like. What is made of it goes to the server. */
public final class GroundFeed {
    private GroundFeed() {}

    public static boolean receive(Studio studio, Message message) {
        ClientScene scene = studio.current();
        ClientLevel level = Minecraft.getInstance().level;
        if (scene == null || level == null) {
            return true;
        }
        switch (message.type()) {
            case "ground_get" -> studio.post(ground(level, scene.entry(), message));
            case "ground_place" -> {
                JsonObject json = Message.json("mc_ground_place");
                json.add("matrix", matrix(scene.entry()));
                studio.post(Message.of(json));
            }
            case "ground_edit" -> {
                JsonObject json = message.json.deepCopy();
                json.addProperty("type", "scene_ground");
                json.addProperty("id", scene.entry().id());
                json.addProperty("dimension", level.dimension().identifier().toString());
                if (ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
                    ClientPlayNetworking.send(new ScenePayload(Message.of(json, message.bytes())));
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** From the world to the scene, in the axes of Blender: 3 rows of 4. */
    private static JsonArray matrix(SceneEntry entry) {
        double[] zero = Motion.turnToScene(entry, new double[] {-entry.x(), -entry.y(), -entry.z()});
        double[][] axes = {Motion.turnToScene(entry, new double[] {1, 0, 0}), Motion.turnToScene(entry, new double[] {0, 1, 0}), Motion.turnToScene(entry, new double[] {0, 0, 1})};
        JsonArray out = new JsonArray();
        for (int row = 0; row < 3; row++) {
            for (double[] axis : axes) {
                out.add(axis[row]);
            }
            out.add(zero[row]);
        }
        return out;
    }

    private static Message ground(ClientLevel level, SceneEntry entry, Message message) {
        JsonArray at = message.json.getAsJsonArray("at"), size = message.json.getAsJsonArray("size");
        double[] middle = Motion.world(entry, new double[] {at.get(0).getAsDouble(), at.get(1).getAsDouble(), at.get(2).getAsDouble()});
        boolean turned = Math.abs(Math.sin(Math.toRadians(entry.yaw()))) > 0.7;
        int nx = Math.clamp((int) (size.get(turned ? 1 : 0).getAsInt() * entry.scale()), 4, 160), nz = Math.clamp((int) (size.get(turned ? 0 : 1).getAsInt() * entry.scale()), 4, 160),
                ny = Math.clamp((int) (size.get(2).getAsInt() * entry.scale()), 4, 160);
        int x0 = (int) Math.floor(middle[0]) - nx / 2, z0 = (int) Math.floor(middle[2]) - nz / 2, y0 = Math.max(level.getMinY(), (int) Math.floor(middle[1]) - ny / 2);
        ny = Math.min(ny, level.getMaxY() + 1 - y0);
        int count = nx * ny * nz;
        byte[] bits = new byte[(count + 7) / 8 + count * 3];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0, i = 0; z < nz; z++) {
            for (int y = 0; y < ny; y++) {
                for (int x = 0; x < nx; x++, i++) {
                    BlockState state = level.getBlockState(pos.set(x0 + x, y0 + y, z0 + z));
                    if (blendermine.server.Grounds.natural(state)) {
                        bits[i >> 3] |= (byte) (1 << (i & 7));
                        int color = state.getMapColor(level, pos).col, o = (count + 7) / 8 + i * 3;
                        bits[o] = (byte) (color >> 16);
                        bits[o + 1] = (byte) (color >> 8);
                        bits[o + 2] = (byte) color;
                    }
                }
            }
        }
        JsonObject json = Message.json("mc_ground");
        JsonArray from = new JsonArray(), sizes = new JsonArray();
        from.add(x0);
        from.add(y0);
        from.add(z0);
        sizes.add(nx);
        sizes.add(ny);
        sizes.add(nz);
        json.add("from", from);
        json.add("size", sizes);
        json.add("matrix", matrix(entry));
        return Message.of(json, bits);
    }

    /** The server has changed the blocks: Blender sees them again even if the world waits. */
    public static void done(Message message) {
        BlenderMineClient.tell(false, "ground_done", message.integer("removed"), message.integer("added"));
    }
}
