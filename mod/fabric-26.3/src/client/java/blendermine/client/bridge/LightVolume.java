package blendermine.client.bridge;

import blendermine.core.client.ClientScene;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;

/**
 * The light Minecraft worked out around the objects of a scene, block by block: what comes from torches, lava and other
 * lamps, and how much of the sky is seen. Blender gives it to EEVEE, which knows neither: to it a torch is a texture that
 * shines, and the sky lights the inside of a cave.
 */
final class LightVolume {
    /** Blocks along each side, at most: EEVEE keeps 16 MB for all the volumes of a scene. */
    static final int MAX = 48;
    private static final int MARGIN = 2, STEP = 8, REACH = 14;

    private final Map<SceneModel.Mesh, float[]> bounds = new IdentityHashMap<>();
    private int hash;
    private boolean empty = true;

    void forget() {
        hash = 0;
        empty = true;
        bounds.clear();
    }

    /** The light around the scene if it is not what Blender already has, or null. */
    Message update(ClientLevel level, ClientScene scene, Matrix4d sceneToWorld, BlockPos origin, Vec3 eyes) {
        int[] box = scene == null || scene.model() == null ? null : box(scene.model(), sceneToWorld, eyes);
        if (box == null) {
            if (empty) {
                return null;
            }
            forget();
            JsonObject json = Message.json("mc_light");
            json.add("size", ints(0, 0, 0));
            return Message.of(json);
        }
        int nx = box[3], ny = box[4], nz = box[5];
        byte[] data = new byte[nx * ny * nz * 2];
        byte[] own = lampless(level, scene, sceneToWorld, box);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int i = 0;
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++, i += 2) {
                    pos.set(box[0] + x, box[1] + y, box[2] + z);
                    BlockState state = level.getBlockState(pos);
                    if (state.isSolidRender()) {
                        data[i + 1] = 1; // inside of a block there is no light to show
                        continue;
                    }
                    int light = LightCoordsUtil.getLightCoords(level, pos);
                    int block = own == null ? LightCoordsUtil.block(light) : own[i / 2];
                    data[i] = (byte) (LightCoordsUtil.sky(light) << 4 | block);
                }
            }
        }
        int now = 31 * Arrays.hashCode(data) + Arrays.hashCode(box);
        if (now == hash && !empty) {
            return null;
        }
        hash = now;
        empty = false;
        JsonObject json = Message.json("mc_light");
        json.add("size", ints(nx, ny, nz));
        json.add("from", ints(box[0] - origin.getX(), box[1] - origin.getY(), box[2] - origin.getZ()));
        json.addProperty("sky", level.dimensionType().hasSkyLight());
        return Message.of(json, data);
    }

    /** Where the objects are, with some room around: x, y, z, and how many blocks on each side. */
    private int[] box(SceneModel model, Matrix4d sceneToWorld, Vec3 eyes) {
        Vector3d low = new Vector3d(Double.MAX_VALUE), high = new Vector3d(-Double.MAX_VALUE), at = new Vector3d();
        if (bounds.size() > model.meshes().size() + 64) {
            bounds.clear(); // of meshes that are no longer
        }
        boolean any = false;
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            if (mesh == null || mesh.corners() == 0 || instance.matrix()[15] == 0) {
                continue;
            }
            float[] b = bounds.computeIfAbsent(mesh, LightVolume::measure);
            float[] m = instance.matrix();
            Matrix4d place = new Matrix4d(sceneToWorld).mul(new Matrix4d(new Matrix4f(m[0], m[4], m[8], m[12], m[1], m[5], m[9], m[13], m[2], m[6], m[10], m[14], m[3], m[7],
                    m[11], m[15])));
            for (int c = 0; c < 8; c++) {
                place.transformPosition(at.set(b[(c & 1) == 0 ? 0 : 3], b[(c & 2) == 0 ? 1 : 4], b[(c & 4) == 0 ? 2 : 5]));
                low.min(at);
                high.max(at);
            }
            any = true;
        }
        if (!any || !low.isFinite() || !high.isFinite()) {
            return null;
        }
        int[] out = new int[6];
        double[] eye = {eyes.x, eyes.y, eyes.z};
        for (int k = 0; k < 3; k++) {
            int from = (int) Math.floor(low.get(k)) - MARGIN, to = (int) Math.floor(high.get(k)) + MARGIN;
            if (to - from + 1 > MAX) { // a large scene: the part around the player, moved by steps
                int middle = Math.floorDiv((int) Math.floor(eye[k]), STEP) * STEP + STEP / 2;
                from = Math.clamp(middle - MAX / 2, from, to - MAX + 1);
                to = from + MAX - 1;
            }
            out[k] = from;
            out[k + 3] = to - from + 1;
        }
        return out;
    }

    private static float[] measure(SceneModel.Mesh mesh) {
        float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < mesh.corners(); i++) {
            for (int k = 0; k < 3; k++) {
                float v = mesh.data().getFloat(i * SceneModel.CORNER + k * 4);
                b[k] = Math.min(b[k], v);
                b[k + 3] = Math.max(b[k + 3], v);
            }
        }
        return b;
    }

    /**
     * The lamps of Blender light the blocks through invisible blocks of light. EEVEE already has the lamps themselves: near
     * them, the light is worked out again without those blocks. Null when there are none: the light of the game is right.
     */
    private static byte[] lampless(ClientLevel level, ClientScene scene, Matrix4d sceneToWorld, int[] box) {
        JsonArray lamps = scene.model().lamps();
        if (lamps.isEmpty()) {
            return null;
        }
        Vector3d[] at = new Vector3d[lamps.size()];
        boolean near = false;
        for (int i = 0; i < at.length; i++) {
            JsonArray lamp = lamps.get(i).getAsJsonArray();
            at[i] = sceneToWorld.transformPosition(new Vector3d(lamp.get(0).getAsDouble(), lamp.get(1).getAsDouble(), lamp.get(2).getAsDouble()));
            near |= at[i].x > box[0] - REACH && at[i].x < box[0] + box[3] + REACH && at[i].y > box[1] - REACH && at[i].y < box[1] + box[4] + REACH
                    && at[i].z > box[2] - REACH && at[i].z < box[2] + box[5] + REACH;
        }
        if (!near) {
            return null;
        }
        int wx = box[3] + 2 * REACH, wy = box[4] + 2 * REACH, wz = box[5] + 2 * REACH;
        byte[] light = new byte[wx * wy * wz], cost = new byte[light.length];
        int[] queue = new int[light.length];
        int[][] levels = new int[16][0];
        int[] counts = new int[16];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int i = 0;
        for (int y = 0; y < wy; y++) {
            for (int z = 0; z < wz; z++) {
                for (int x = 0; x < wx; x++, i++) {
                    BlockState state = level.getBlockState(pos.set(box[0] - REACH + x, box[1] - REACH + y, box[2] - REACH + z));
                    cost[i] = (byte) Math.max(1, state.getLightDampening());
                    int emission = state.getLightEmission();
                    if (emission > 0 && !(state.is(Blocks.LIGHT) && isLamp(at, pos))) {
                        if (counts[emission] == levels[emission].length) {
                            levels[emission] = Arrays.copyOf(levels[emission], Math.max(64, counts[emission] * 2));
                        }
                        levels[emission][counts[emission]++] = i;
                    }
                }
            }
        }
        int layer = wx * wz;
        int[] steps = {1, -1, wx, -wx, layer, -layer};
        // the brightest first: each place is then settled the first time it is reached
        for (int value = 15; value > 0; value--) {
            int size = 0;
            for (int k = 0; k < counts[value]; k++) {
                if (light[levels[value][k]] < value) {
                    light[levels[value][k]] = (byte) value;
                }
                queue[size++] = levels[value][k];
            }
            for (int k = 0; k < size; k++) {
                int from = queue[k];
                if (light[from] != value) {
                    continue;
                }
                int x = from % wx, z = from / wx % wz, y = from / layer;
                for (int s = 0; s < 6; s++) {
                    if (s == 0 && x == wx - 1 || s == 1 && x == 0 || s == 2 && z == wz - 1 || s == 3 && z == 0 || s == 4 && y == wy - 1 || s == 5 && y == 0) {
                        continue;
                    }
                    int to = from + steps[s], left = value - cost[to];
                    if (left > light[to]) {
                        light[to] = (byte) left;
                        if (counts[left] == levels[left].length) {
                            levels[left] = Arrays.copyOf(levels[left], Math.max(64, counts[left] * 2));
                        }
                        levels[left][counts[left]++] = to;
                    }
                }
            }
        }
        byte[] out = new byte[box[3] * box[4] * box[5]];
        i = 0;
        for (int y = 0; y < box[4]; y++) {
            for (int z = 0; z < box[5]; z++) {
                for (int x = 0; x < box[3]; x++) {
                    out[i++] = light[((y + REACH) * wz + z + REACH) * wx + x + REACH];
                }
            }
        }
        return out;
    }

    private static boolean isLamp(Vector3d[] lamps, BlockPos pos) {
        for (Vector3d lamp : lamps) {
            if (lamp.distanceSquared(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) < 9) {
                return true;
            }
        }
        return false;
    }

    private static JsonArray ints(int... values) {
        JsonArray out = new JsonArray();
        for (int v : values) {
            out.add(v);
        }
        return out;
    }
}
