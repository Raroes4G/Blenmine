package blendermine.client.render;

import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.system.MemoryUtil;

/** A mesh of a scene on the GPU. One that deforms is written again for each frame of its animation. */
final class MeshBuffer implements AutoCloseable {
    private static final int CORNER = SceneModel.CORNER, NORMAL = 20;

    private SceneModel.Mesh mesh;
    private GpuBuffer buffer;
    private int capacity;
    /** Middle and radius, in Blender's axes. */
    final float[] center = new float[3], half = new float[3];
    float radius;

    // deformation
    private float[] positions, normals;
    private boolean[] flat;
    private ByteBuffer staging;
    private float shownFrame = -1;
    /** When a page of a book was last shown (see Book.java); 0 for a mesh of the scene. */
    long used;
    /** Counts what was written to the GPU. */
    int version;

    SceneModel.Mesh mesh() {
        return mesh;
    }

    GpuBuffer buffer() {
        return buffer;
    }

    void update(SceneModel.Mesh next) {
        if (mesh != null && mesh.revision() == next.revision()) {
            return;
        }
        mesh = next;
        flat = null;
        shownFrame = -1;
        if (next.corners() == 0) {
            return;
        }
        bounds();
        restore();
    }

    private void bounds() {
        float[] low = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, high = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        ByteBuffer data = mesh.data();
        for (int i = 0; i < mesh.corners(); i++) {
            for (int k = 0; k < 3; k++) {
                float v = data.getFloat(i * CORNER + k * 4);
                low[k] = Math.min(low[k], v);
                high[k] = Math.max(high[k], v);
            }
        }
        bounds(low, high);
    }

    private void bounds(float[] low, float[] high) {
        float sum = 0;
        for (int k = 0; k < 3; k++) {
            center[k] = (low[k] + high[k]) / 2;
            half[k] = (high[k] - low[k]) / 2;
            sum += half[k] * half[k];
        }
        radius = (float) Math.sqrt(sum);
    }

    /** What the GPU holds, as the bridge packs it. */
    ByteBuffer current() {
        return staging != null && shownFrame >= 0 ? staging : mesh.data();
    }

    private void write(ByteBuffer data) {
        version++;
        int size = mesh.corners() * CORNER;
        if (buffer == null || capacity != size) {
            if (buffer != null) {
                buffer.close();
            }
            buffer = RenderSystem.getDevice().createBuffer(() -> "Blender mesh", GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, data);
            capacity = size;
        } else {
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(buffer.slice(), data);
        }
    }

    private ByteBuffer staging() {
        int size = mesh.corners() * CORNER;
        if (staging == null || staging.capacity() != size) {
            freeStaging();
            staging = MemoryUtil.memAlloc(size).order(ByteOrder.nativeOrder());
        }
        staging.clear();
        staging.put(mesh.data().slice(0, size));
        return staging.flip();
    }

    private void freeStaging() {
        if (staging != null) {
            MemoryUtil.memFree(staging);
            staging = null;
        }
    }

    /** The shape Blender sent. */
    void restore() {
        write(staging());
        freeStaging();
        if (shownFrame >= 0) {
            shownFrame = -1;
            bounds();
        }
    }

    boolean deformed() {
        return shownFrame >= 0;
    }

    void deform(SceneModel.Animation animation, SceneModel.ShapeTrack track, float frame) {
        if (frame == shownFrame || track.vertices() != mesh.vertices()) {
            return; // edited since the bake: it keeps its shape until the next one
        }
        if (flat == null || positions.length != mesh.vertices() * 3) {
            analyse();
        }
        animation.shape(track, frame, positions);
        shape();
        shownFrame = frame;
        bounds(track.min(), new float[] {track.min()[0] + track.size()[0], track.min()[1] + track.size()[1], track.min()[2] + track.size()[2]});
    }

    /** Another shape: x, y, z of each vertex. */
    void show(float[] places) {
        if (flat == null || positions.length != mesh.vertices() * 3) {
            analyse();
        }
        java.util.Arrays.fill(flat, false);
        System.arraycopy(places, 0, positions, 0, positions.length);
        shape();
        shownFrame = 0;
        float[] low = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, high = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < places.length; i++) {
            low[i % 3] = Math.min(low[i % 3], places[i]);
            high[i % 3] = Math.max(high[i % 3], places[i]);
        }
        bounds(low, high);
    }

    private void shape() {
        int corners = mesh.corners();
        java.util.Arrays.fill(normals, 0);
        float[] faces = new float[corners]; // three corners, one normal
        for (int i = 0; i + 2 < corners; i += 3) {
            int a = mesh.vertexOf(i) * 3, b = mesh.vertexOf(i + 1) * 3, c = mesh.vertexOf(i + 2) * 3;
            normal(positions, a, b, c, faces, i);
            for (int k = 0; k < 3; k++) {
                normals[a + k] += faces[i + k];
                normals[b + k] += faces[i + k];
                normals[c + k] += faces[i + k];
            }
        }
        ByteBuffer out = staging == null ? staging() : staging;
        for (int i = 0; i < corners; i++) {
            int v = mesh.vertexOf(i) * 3, o = i * CORNER;
            out.putFloat(o, positions[v]).putFloat(o + 4, positions[v + 1]).putFloat(o + 8, positions[v + 2]);
            float[] source = flat[i] ? faces : normals;
            int s = flat[i] ? i - i % 3 : v;
            float x = source[s], y = source[s + 1], z = source[s + 2];
            float scale = 127 / Math.max(1e-12F, (float) Math.sqrt(x * x + y * y + z * z));
            out.put(o + NORMAL, (byte) Math.round(x * scale)).put(o + NORMAL + 1, (byte) Math.round(y * scale)).put(o + NORMAL + 2, (byte) Math.round(z * scale));
        }
        out.position(0).limit(corners * CORNER);
        write(out);
    }

    private static void normal(float[] p, int a, int b, int c, float[] out, int at) {
        float ux = p[b] - p[a], uy = p[b + 1] - p[a + 1], uz = p[b + 2] - p[a + 2];
        float vx = p[c] - p[a], vy = p[c + 1] - p[a + 1], vz = p[c + 2] - p[a + 2];
        out[at] = uy * vz - uz * vy;
        out[at + 1] = uz * vx - ux * vz;
        out[at + 2] = ux * vy - uy * vx;
    }

    /** Which corners are shaded flat in the original: they stay so when the mesh deforms. */
    private void analyse() {
        int corners = mesh.corners();
        positions = new float[mesh.vertices() * 3];
        normals = new float[mesh.vertices() * 3];
        flat = new boolean[corners];
        ByteBuffer data = mesh.data();
        float[] p = new float[9], n = new float[3];
        for (int i = 0; i + 2 < corners; i += 3) {
            for (int k = 0; k < 9; k++) {
                p[k] = data.getFloat((i + k / 3) * CORNER + k % 3 * 4);
            }
            normal(p, 0, 3, 6, n, 0);
            float length = (float) Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]) * 127;
            for (int k = 0; k < 3; k++) {
                int o = (i + k) * CORNER + NORMAL;
                float dot = n[0] * data.get(o) + n[1] * data.get(o + 1) + n[2] * data.get(o + 2);
                flat[i + k] = dot > 0.998F * length;
            }
        }
    }

    @Override
    public void close() {
        if (buffer != null) {
            buffer.close();
            buffer = null;
        }
        freeStaging();
    }
}
