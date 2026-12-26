package blendermine.core.solid;

import blendermine.core.scene.SceneModel;
import java.nio.ByteBuffer;

/** The triangles of a mesh and the tree that finds those of a box quickly. In the mesh's own axes (Blender's). */
final class SolidMesh {
    private static final int LEAF = 8;

    final int triangles;
    /** 9 per triangle, in the order of the tree. */
    private final float[] corners;
    /** Which triangle of the mesh each one is. */
    private final int[] order;
    /** Vertex of each corner of the mesh, for the shapes that move. */
    private final int[] vertices;
    /** Per node: its box (6 numbers), then the first child, or the first triangle of a leaf and how many. */
    private final float[] boxes;
    private final int[] first, count;
    private int nodes;

    SolidMesh(SceneModel.Mesh mesh) {
        triangles = mesh.corners() / 3;
        corners = new float[triangles * 9];
        order = new int[triangles];
        vertices = new int[triangles * 3];
        ByteBuffer data = mesh.data();
        float[] middles = new float[triangles * 3];
        for (int t = 0; t < triangles; t++) {
            order[t] = t;
            for (int c = 0; c < 3; c++) {
                vertices[t * 3 + c] = mesh.vertexOf(t * 3 + c);
                for (int k = 0; k < 3; k++) {
                    float value = data.getFloat((t * 3 + c) * SceneModel.CORNER + k * 4);
                    corners[t * 9 + c * 3 + k] = value;
                    middles[t * 3 + k] += value / 3;
                }
            }
        }
        int size = Math.max(1, 2 * triangles);
        boxes = new float[size * 6];
        first = new int[size];
        count = new int[size];
        if (triangles > 0) {
            nodes = 1;
            build(0, 0, triangles, middles, 0);
            float[] sorted = new float[corners.length];
            for (int i = 0; i < triangles; i++) {
                System.arraycopy(corners, order[i] * 9, sorted, i * 9, 9);
            }
            System.arraycopy(sorted, 0, corners, 0, sorted.length);
            refit();
        }
    }

    /** The box around all of it: x0, y0, z0, x1, y1, z1. */
    double[] box() {
        double[] box = new double[6];
        for (int k = 0; nodes > 0 && k < 6; k++) {
            box[k] = boxes[k];
        }
        return box;
    }

    private void build(int node, int from, int to, float[] middles, int depth) {
        float[] low = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, high = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = from; i < to; i++) {
            for (int k = 0; k < 3; k++) {
                low[k] = Math.min(low[k], middles[order[i] * 3 + k]);
                high[k] = Math.max(high[k], middles[order[i] * 3 + k]);
            }
        }
        int axis = 0;
        for (int k = 1; k < 3; k++) {
            if (high[k] - low[k] > high[axis] - low[axis]) {
                axis = k;
            }
        }
        if (to - from <= LEAF || depth > 40 || !(high[axis] > low[axis])) {
            first[node] = from;
            count[node] = to - from;
            return;
        }
        float split = (low[axis] + high[axis]) / 2;
        int i = from, j = to - 1;
        while (i <= j) {
            if (middles[order[i] * 3 + axis] < split) {
                i++;
            } else {
                int swap = order[i];
                order[i] = order[j];
                order[j--] = swap;
            }
        }
        if (i == from || i == to) {
            first[node] = from;
            count[node] = to - from;
            return;
        }
        int child = nodes;
        nodes += 2;
        first[node] = child;
        build(child, from, i, middles, depth + 1);
        build(child + 1, i, to, middles, depth + 1);
    }

    /** The boxes of the tree, from the triangles up: children always come after their parent. */
    private void refit() {
        for (int node = nodes - 1; node >= 0; node--) {
            int o = node * 6;
            for (int k = 0; k < 3; k++) {
                float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
                if (count[node] > 0) {
                    for (int i = first[node] * 9 + k, end = (first[node] + count[node]) * 9; i < end; i += 3) {
                        low = Math.min(low, corners[i]);
                        high = Math.max(high, corners[i]);
                    }
                } else {
                    int child = first[node] * 6;
                    low = Math.min(boxes[child + k], boxes[child + 6 + k]);
                    high = Math.max(boxes[child + 3 + k], boxes[child + 9 + k]);
                }
                boxes[o + k] = low;
                boxes[o + 3 + k] = high;
            }
        }
    }

    /** Moves the vertices: x, y, z of each. The triangles stay the same. */
    void deform(float[] positions) {
        for (int i = 0; i < triangles; i++) {
            for (int c = 0; c < 3; c++) {
                int vertex = vertices[order[i] * 3 + c];
                if (vertex * 3 + 2 < positions.length) {
                    System.arraycopy(positions, vertex * 3, corners, i * 9 + c * 3, 3);
                }
            }
        }
        refit();
    }

    interface Visitor {
        void triangle(float[] corners, int offset);
    }

    /** The triangles that may be in a box. */
    void visit(double[] box, Visitor visitor) {
        if (triangles > 0) {
            visit(0, box, visitor);
        }
    }

    private void visit(int node, double[] box, Visitor visitor) {
        int o = node * 6;
        for (int k = 0; k < 3; k++) {
            if (boxes[o + k] > box[k + 3] || boxes[o + 3 + k] < box[k]) {
                return;
            }
        }
        if (count[node] == 0) {
            visit(first[node], box, visitor);
            visit(first[node] + 1, box, visitor);
            return;
        }
        for (int i = first[node]; i < first[node] + count[node]; i++) {
            visitor.triangle(corners, i * 9);
        }
    }
}
