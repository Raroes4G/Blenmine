package blendermine.client.render;

import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

/**
 * One placed object in the vertices of entities as Iris extends them, so that the shader pack draws it as it draws a
 * creature: its colours, light and shadows. The colour of each material and the light of the place are in the
 * vertices; written again only when one of them, or the shape, changes. Where the light is not the same everywhere, large
 * triangles are cut in smaller ones: a shader pack knows the light at the corners only.
 */
final class ShadedBuffer implements AutoCloseable {
    private static final int CORNER = SceneModel.CORNER;
    /** The side of a triangle, in blocks, and how many corners the cuts may make. */
    private static final float SIDE = 1.5F;
    private static final int MAX_CUTS = 24, MAX_CORNERS = 300_000;
    /** An object that moves this far has its light written again. */
    private static final double MOVED = 0.2;

    private GpuBuffer buffer;
    private int capacity;
    private Object shownMesh, shownModel;
    private int shownVersion = -1, shownLight = -1, shownField = -1;
    private final Matrix4f shownPose = new Matrix4f();
    private double shownX, shownY, shownZ;
    private final Map<SceneModel.Range, int[]> ranges = new HashMap<>();

    // while it is written
    private ByteBuffer data, out;
    private int stride, position, color, uv0, uv1, uv2, normal, entity, middle, tangent, at;
    private LightField field;
    private Matrix4f pose;
    private double ox, oy, oz;
    private short block, sky;
    private final float[] light = new float[2];
    private final Vector3f place = new Vector3f(), away = new Vector3f();
    private final float[][] corners = new float[3][12];
    private final float[] mixed = new float[12];

    GpuBuffer buffer() {
        return buffer;
    }

    int first(SceneModel.Range range) {
        int[] found = ranges.get(range);
        return found == null ? range.first() : found[0];
    }

    int count(SceneModel.Range range) {
        int[] found = ranges.get(range);
        return found == null ? range.count() : found[1];
    }

    /** @param pose the object from (ox, oy, oz), the camera, in the axes of the world */
    void update(MeshBuffer source, SceneModel model, int alone, SceneModel.Material plain, LightField field, Matrix4f pose, double ox, double oy, double oz) {
        boolean same = source == shownMesh && source.version == shownVersion && model == shownModel && alone == shownLight && buffer != null;
        if (same && field.version == shownField && (field.even() || !moved(pose, ox, oy, oz))) {
            return;
        }
        VertexFormat format = IrisLink.entityFormat();
        SceneModel.Mesh mesh = source.mesh();
        data = source.current();
        this.field = field;
        this.pose = pose;
        this.ox = ox;
        this.oy = oy;
        this.oz = oz;
        stride = format.getVertexSize();
        position = format.getElement("Position").offset();
        color = format.getElement("Color").offset();
        uv0 = format.getElement("UV0").offset();
        uv1 = format.getElement("UV1").offset();
        uv2 = format.getElement("UV2").offset();
        normal = format.getElement("Normal").offset();
        entity = format.getElement("iris_Entity").offset();
        middle = format.getElement("mc_midTexCoord").offset();
        tangent = format.getElement("at_tangent").offset();
        block = (short) (LightCoordsUtil.block(alone) * 16);
        sky = (short) (LightCoordsUtil.sky(alone) * 16);
        boolean cut = !field.even() && !source.deformed(); // a shape that changes at every frame has no time for it
        int total = 0;
        for (int i = 0; cut && i + 2 < mesh.corners(); i += 3) {
            int n = cuts(i);
            total += 3 * n * n;
            cut = total <= MAX_CORNERS;
        }
        total = cut ? total : mesh.corners();
        out = MemoryUtil.memCalloc(Math.max(1, total * stride)).order(ByteOrder.nativeOrder());
        at = 0;
        ranges.clear();
        try {
            int done = 0;
            for (SceneModel.Range range : mesh.ranges()) {
                SceneModel.Material material = model.material(range.material());
                int from = at;
                write(range.first(), range.first() + range.count(), material == null ? plain : material, cut);
                ranges.put(range, new int[] {from, at - from});
                done = Math.max(done, range.first() + range.count());
            }
            int size = at * stride;
            out.position(0).limit(size);
            if (size > 0 && (buffer == null || capacity != size)) {
                close();
                buffer = RenderSystem.getDevice().createBuffer(() -> "Blender object for shaders", GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, out);
                capacity = size;
            } else if (size > 0) {
                RenderSystem.getDevice().createCommandEncoder().writeToBuffer(buffer.slice(), out);
            }
        } finally {
            MemoryUtil.memFree(out);
            out = data = null;
            this.field = null;
            this.pose = null;
        }
        shownMesh = source;
        shownVersion = source.version;
        shownModel = model;
        shownLight = alone;
        shownField = field.version;
        shownPose.set(pose);
        shownX = ox;
        shownY = oy;
        shownZ = oz;
    }

    private boolean moved(Matrix4f pose, double ox, double oy, double oz) {
        if (Math.abs(pose.m30() + ox - shownPose.m30() - shownX) + Math.abs(pose.m31() + oy - shownPose.m31() - shownY)
                + Math.abs(pose.m32() + oz - shownPose.m32() - shownZ) > MOVED) {
            return true;
        }
        float turned = Math.abs(pose.m00() - shownPose.m00()) + Math.abs(pose.m01() - shownPose.m01()) + Math.abs(pose.m02() - shownPose.m02())
                + Math.abs(pose.m10() - shownPose.m10()) + Math.abs(pose.m11() - shownPose.m11()) + Math.abs(pose.m12() - shownPose.m12());
        return turned > 0.05F;
    }

    /** In how many parts each side of a triangle goes. */
    private int cuts(int i) {
        float longest = 0;
        for (int k = 0; k < 3; k++) {
            int a = (i + k) * CORNER, b = (i + (k + 1) % 3) * CORNER;
            pose.transformDirection(data.getFloat(b) - data.getFloat(a), data.getFloat(b + 4) - data.getFloat(a + 4), data.getFloat(b + 8) - data.getFloat(a + 8), away);
            longest = Math.max(longest, away.length());
        }
        return Math.clamp((int) Math.ceil(longest / SIDE), 1, MAX_CUTS);
    }

    private void write(int from, int to, SceneModel.Material material, boolean cut) {
        for (int i = from; i + 2 < to; i += 3) {
            for (int k = 0; k < 3; k++) {
                read((i + k) * CORNER, corners[k]);
            }
            int n = cut ? cuts(i) : 1;
            if (n == 1) {
                for (float[] corner : corners) {
                    put(corner, material);
                }
                continue;
            }
            for (int row = 0; row < n; row++) {
                for (int column = 0; column < n - row; column++) {
                    put(row, column, n, material);
                    put(row + 1, column, n, material);
                    put(row, column + 1, n, material);
                    if (column < n - row - 1) {
                        put(row + 1, column, n, material);
                        put(row + 1, column + 1, n, material);
                        put(row, column + 1, n, material);
                    }
                }
            }
        }
    }

    private void read(int s, float[] to) {
        for (int k = 0; k < 5; k++) {
            to[k] = data.getFloat(s + k * 4);
        }
        for (int k = 0; k < 3; k++) {
            to[5 + k] = data.get(s + 20 + k);
        }
        for (int k = 0; k < 4; k++) {
            to[8 + k] = data.get(s + 24 + k) & 255;
        }
    }

    private void put(int b, int c, int n, SceneModel.Material material) {
        float wb = (float) b / n, wc = (float) c / n, wa = 1 - wb - wc;
        for (int k = 0; k < mixed.length; k++) {
            mixed[k] = corners[0][k] * wa + corners[1][k] * wb + corners[2][k] * wc;
        }
        put(mixed, material);
    }

    private void put(float[] c, SceneModel.Material material) {
        float[] tint = material.color(), glow = material.emission();
        boolean emits = Math.max(glow[0], Math.max(glow[1], glow[2])) > 0.05F;
        int o = at++ * stride;
        light[0] = block;
        light[1] = sky;
        if (!field.even()) { // on the side the surface looks at, as blocks do
            pose.transformPosition(c[0], c[1], c[2], place);
            pose.transformDirection(c[5], c[6], c[7], away).normalize(0.5F);
            if (away.isFinite()) {
                place.add(away);
            }
            field.sample(ox + place.x, oy + place.y, oz + place.z, light);
        }
        out.putFloat(o + position, c[0]).putFloat(o + position + 4, c[1]).putFloat(o + position + 8, c[2]);
        out.putFloat(o + uv0, c[3]).putFloat(o + uv0 + 4, c[4]);
        out.putFloat(o + middle, c[3]).putFloat(o + middle + 4, c[4]);
        for (int k = 0; k < 4; k++) {
            float channel = c[8 + k] * tint[k];
            if (k < 3 && emits) {
                channel = Math.min(255, channel + glow[k] * 255);
            }
            out.put(o + color + k, (byte) Math.clamp(Math.round(channel), 0, 255));
        }
        out.putShort(o + uv1, (short) 0).putShort(o + uv1 + 2, (short) 10); // no red flash
        out.putShort(o + uv2, emits ? 240 : (short) Math.round(light[0])).putShort(o + uv2 + 2, (short) Math.round(light[1]));
        out.put(o + normal, (byte) Math.round(c[5])).put(o + normal + 1, (byte) Math.round(c[6])).put(o + normal + 2, (byte) Math.round(c[7]));
        out.putShort(o + entity, (short) -1).putShort(o + entity + 2, (short) -1).putShort(o + entity + 4, (short) -1);
        out.put(o + tangent, (byte) 127).put(o + tangent + 3, (byte) 127);
    }

    @Override
    public void close() {
        if (buffer != null) {
            buffer.close();
            buffer = null;
        }
        capacity = 0;
        shownMesh = null;
    }
}
