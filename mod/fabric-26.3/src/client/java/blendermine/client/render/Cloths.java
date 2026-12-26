package blendermine.client.render;

import blendermine.core.link.Message;
import blendermine.core.physics.Cloth;
import blendermine.core.scene.SceneModel;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * The cloth and the hair of the scenes (extra "cloth", see {@code cloth.py}), as each player sees them: worked out here, with the
 * wind, the blocks, and the creatures that pass.
 */
public final class Cloths {
    static final Cloths INSTANCE = new Cloths();
    private static final double FAR = 72;

    private static final class Live {
        Cloth cloth;
        SceneModel.Mesh mesh;
        Message source;
        Vec3 origin = Vec3.ZERO;
        int points;
        /** From the point of a strand to each of the vertices around it. */
        float[] beside;
        float[] out;
        long used;
        float scale = 1;
    }

    private final Map<String, Live> all = new HashMap<>();
    /** Obstacles of this frame: the box of the blocks looked at (or null), and who is near. */
    private final Map<Long, AABB> blocks = new HashMap<>();
    private long frame = -1;
    /** For the tests. */
    public static int seen;

    private Cloths() {}

    static JsonObject item(SceneModel model, String mesh) {
        Message extra = model.extra("cloth");
        if (extra != null) {
            for (JsonElement e : extra.json.getAsJsonArray("items")) {
                if (e.getAsJsonObject().get("mesh").getAsString().equals(mesh)) {
                    return e.getAsJsonObject();
                }
            }
        }
        return null;
    }

    private static Live make(Message extra, JsonObject item, SceneModel.Mesh mesh) {
        Live live = new Live();
        live.source = extra;
        live.mesh = mesh;
        live.points = item.get("points").getAsInt();
        live.out = new float[mesh.vertices() * 3];
        float[] places = new float[mesh.vertices() * 3];
        for (int c = 0; c < mesh.corners(); c++) {
            for (int k = 0; k < 3; k++) {
                places[mesh.vertexOf(c) * 3 + k] = mesh.data().getFloat(c * SceneModel.CORNER + k * 4);
            }
        }
        if (live.points > 0) {
            int count = mesh.vertices() / 2;
            float[] rest = new float[count * 3], held = new float[count];
            live.beside = new float[mesh.vertices() * 3];
            for (int i = 0; i < count; i++) {
                for (int k = 0; k < 3; k++) {
                    rest[i * 3 + k] = (places[i * 6 + k] + places[i * 6 + 3 + k]) / 2;
                    live.beside[i * 6 + k] = places[i * 6 + k] - rest[i * 3 + k];
                    live.beside[i * 6 + 3 + k] = places[i * 6 + 3 + k] - rest[i * 3 + k];
                }
                held[i] = i % live.points == 0 ? 1 : 0;
            }
            live.cloth = new Cloth(rest, held, new int[0], live.points);
            return live;
        }
        int vertices = item.get("vertices").getAsInt(), offset = item.get("offset").getAsInt();
        if (vertices != mesh.vertices() || offset + vertices > extra.blob().capacity()) {
            return null; // edited since: the next message is on its way
        }
        float[] held = new float[vertices];
        for (int i = 0; i < vertices; i++) {
            held[i] = (extra.blob().get(offset + i) & 255) / 255F;
        }
        if (item.has("rest") && item.get("rest").getAsInt() + vertices * 12 <= extra.blob().capacity()) {
            for (int i = 0; i < vertices * 3; i++) {
                places[i] = extra.blob().getFloat(item.get("rest").getAsInt() + i * 4);
            }
        }
        int[] triangles = new int[mesh.corners()];
        for (int c = 0; c < triangles.length; c++) {
            triangles[c] = mesh.vertexOf(c);
        }
        live.cloth = new Cloth(places, held, triangles, 0);
        return live;
    }

    /** The vertices of a mesh that lives, in its own axes; or null when it does not. */
    float[] live(SceneModel model, SceneModel.Mesh mesh, String place, ClientLevel level, Matrix4f pose, Vec3 eyes, float partial) {
        JsonObject item = item(model, mesh.id());
        if (item == null) {
            return null;
        }
        Message extra = model.extra("cloth");
        Live live = all.get(place);
        if (live == null || live.source != extra || live.mesh != mesh) {
            Live made = make(extra, item, mesh);
            if (made == null) {
                return null;
            }
            all.put(place, live = made);
        }
        long time = level.getGameTime();
        if (frame != time) {
            frame = time;
            blocks.clear();
            all.values().removeIf(one -> one.used != 0 && time - one.used > 100);
        }
        live.used = time;
        Vector3f at = pose.getTranslation(new Vector3f());
        Vec3 where = eyes.add(at.x, at.y, at.z), origin = new Vec3(Math.floor(where.x), Math.floor(where.y), Math.floor(where.z));
        if (origin.distanceToSqr(live.origin) > 0.01) {
            Vec3 by = live.origin.subtract(origin);
            if (by.lengthSqr() > 24 * 24) {
                live.cloth.reset();
            } else {
                live.cloth.shift((float) by.x, (float) by.y, (float) by.z);
            }
            live.origin = origin;
        }
        Vec3 from = live.origin;
        Matrix4f there = new Matrix4f().translation((float) (eyes.x - from.x), (float) (eyes.y - from.y), (float) (eyes.z - from.z)).mul(pose);
        float scale = pose.getScale(new Vector3f()).x;
        if (at.length() < FAR) {
            float[] rows = {there.m00(), there.m10(), there.m20(), there.m30(), there.m01(), there.m11(), there.m21(), there.m31(), there.m02(), there.m12(), there.m22(), there.m32()};
            Cloth.Fabric fabric = new Cloth.Fabric(item.get("wind").getAsFloat(), item.get("weight").getAsFloat(), item.get("stiff").getAsFloat(), item.get("keep").getAsFloat(),
                    item.get("damp").getAsFloat());
            live.cloth.move(Picture.clock(level::getGameTime, partial) / 20.0, rows, scale, fabric, wind(level, extra, pose, eyes, from), item.get("touch").getAsBoolean() ? around(level, from, where, live, scale, partial) : null);
            live.scale = scale;
            seen++;
        }
        Matrix4f back = there.invert();
        Vector3f p = new Vector3f();
        for (int i = 0; i < live.cloth.count; i++) {
            back.transformPosition(live.cloth.now[i * 3], live.cloth.now[i * 3 + 1], live.cloth.now[i * 3 + 2], p);
            if (live.points == 0) {
                live.out[i * 3] = p.x;
                live.out[i * 3 + 1] = p.y;
                live.out[i * 3 + 2] = p.z;
            } else {
                for (int v = 0; v < 2; v++) {
                    live.out[i * 6 + v * 3] = p.x + live.beside[i * 6 + v * 3];
                    live.out[i * 6 + v * 3 + 1] = p.y + live.beside[i * 6 + v * 3 + 1];
                    live.out[i * 6 + v * 3 + 2] = p.z + live.beside[i * 6 + v * 3 + 2];
                }
            }
        }
        return live.out;
    }

    /** The breeze of the scene, in gusts that go with it, stronger in bad weather; and the Wind force fields of Blender. */
    private static Cloth.Wind wind(ClientLevel level, Message extra, Matrix4f pose, Vec3 eyes, Vec3 origin) {
        float much = extra.number("breeze", 3) * (1 + level.getRainLevel(1) * 0.8F + level.getThunderLevel(1) * 1.4F), angle = (float) Math.toRadians(extra.number("breeze_from", 30));
        float dx = (float) Math.cos(angle), dz = (float) -Math.sin(angle);
        JsonArray fields = extra.json.getAsJsonArray("winds");
        List<float[]> blows = new ArrayList<>();
        for (JsonElement e : fields) {
            float[] f = new float[7];
            for (int i = 0; i < 7; i++) {
                f[i] = e.getAsJsonArray().get(i).getAsFloat();
            }
            blows.add(f);
        }
        double wx = origin.x, wz = origin.z;
        return (x, y, z, time, out) -> {
            double along = (wx + x) * dx + (wz + z) * dz, across = (wz + z) * dx - (wx + x) * dz;
            float gust = (float) (0.75 + 0.35 * Math.sin(time * 1.1 - along * 0.35) + 0.22 * Math.sin(time * 2.7 - along * 0.9 + across * 0.4) + 0.12 * Math.sin(time * 6.1 - along * 2.1 + y));
            float side = (float) (0.28 * Math.sin(time * 1.7 - along * 0.6 + across * 0.8) + 0.16 * Math.sin(time * 4.3 + across * 1.7 - along));
            out[0] += much * (dx * gust - dz * side);
            out[1] += much * 0.12F * (float) Math.sin(time * 3.1 - along * 1.3);
            out[2] += much * (dz * gust + dx * side);
            for (float[] f : blows) { // from the axes of Blender: those of a scene that is not turned
                out[0] += f[3] * gust;
                out[1] += f[5] * gust;
                out[2] += -f[4] * gust;
            }
        };
    }

    private Cloth.Obstacle around(ClientLevel level, Vec3 origin, Vec3 where, Live live, float scale, float partial) {
        List<float[]> bodies = new ArrayList<>();
        for (Entity entity : level.getEntities((Entity) null, new AABB(where, where).inflate(8), e -> e instanceof LivingEntity && !e.isSpectator() && e.isAlive())) {
            Vec3 at = entity.getPosition(partial).subtract(origin);
            bodies.add(new float[] {(float) at.x, (float) at.y, (float) at.z, Math.min(entity.getBbWidth() / 2, 1.5F) * 0.9F, entity.getBbHeight()});
        }
        return (p, i) -> {
            boolean touched = false;
            for (float[] b : bodies) {
                if (p[i + 1] < b[1] || p[i + 1] > b[1] + b[4]) {
                    continue;
                }
                float x = p[i] - b[0], z = p[i + 2] - b[2], away = x * x + z * z;
                if (away < b[3] * b[3]) {
                    float d = (float) Math.sqrt(Math.max(away, 1e-8F)), by = b[3] / d;
                    p[i] = b[0] + x * by;
                    p[i + 2] = b[2] + z * by;
                    touched = true;
                }
            }
            double x = origin.x + p[i], y = origin.y + p[i + 1], z = origin.z + p[i + 2];
            int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
            AABB box = blocks.computeIfAbsent(BlockPos.asLong(bx, by, bz), k -> {
                BlockPos pos = new BlockPos(bx, by, bz);
                VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
                return shape.isEmpty() ? NOTHING : shape.bounds().move(pos);
            });
            if (box != NOTHING && box.contains(x, y, z)) {
                double[] out = {x - box.minX, box.maxX - x, (y - box.minY) * 4, box.maxY - y, z - box.minZ, box.maxZ - z};
                int best = 3;
                for (int k = 0; k < 6; k++) {
                    best = out[k] < out[best] ? k : best;
                }
                switch (best) {
                    case 0 -> p[i] = (float) (box.minX - origin.x - 0.01);
                    case 1 -> p[i] = (float) (box.maxX - origin.x + 0.01);
                    case 2 -> p[i + 1] = (float) (box.minY - origin.y - 0.01);
                    case 3 -> p[i + 1] = (float) (box.maxY - origin.y + 0.02);
                    case 4 -> p[i + 2] = (float) (box.minZ - origin.z - 0.01);
                    default -> p[i + 2] = (float) (box.maxZ - origin.z + 0.01);
                }
                touched = true;
            }
            return touched;
        };
    }

    private static final AABB NOTHING = new AABB(0, 0, 0, 0, 0, 0);

    /** How much longer than at rest the longest link of a cloth is: for the tests. */
    public static float stretch(String mesh) {
        return INSTANCE.all.values().stream().filter(live -> live.mesh.id().equals(mesh)).map(live -> live.cloth.stretch(live.scale)).findFirst().orElse(0F);
    }

    /** Where the vertices of a cloth are in the world, or null: for the tests. */
    public static double[][] places(String mesh) {
        for (Live live : INSTANCE.all.values()) {
            if (live.mesh.id().equals(mesh)) {
                double[][] out = new double[live.cloth.count][];
                for (int i = 0; i < out.length; i++) {
                    out[i] = new double[] {live.origin.x + live.cloth.now[i * 3], live.origin.y + live.cloth.now[i * 3 + 1], live.origin.z + live.cloth.now[i * 3 + 2]};
                }
                return out;
            }
        }
        return null;
    }

    public static void clear() {
        INSTANCE.all.clear();
        INSTANCE.blocks.clear();
        seen = 0;
    }
}
