package blendermine.core.scene;

import blendermine.core.world.SceneEntry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A scene as whole blocks of the world: what a mesh encloses, and the blocks its surface goes through. */
public final class Voxels {
    /**
     * @param color    of the surface there, 0xRRGGBB
     * @param material its name in Blender, or ""
     */
    public record Voxel(int x, int y, int z, int color, String material) {}

    /** More than that is a mistake of scale. */
    public static final int MAX = 400_000;

    private record Look(int color, String material) {}

    private final Map<Long, Look> cells = new HashMap<>();
    private final SceneModel model;

    private Voxels(SceneModel model) {
        this.model = model;
    }

    /** Throws an {@link IllegalStateException} above {@link #MAX} blocks. */
    public static List<Voxel> of(SceneModel model, SceneEntry entry) {
        Voxels voxels = new Voxels(model);
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            if (mesh != null && mesh.corners() >= 3 && instance.matrix()[15] != 0) {
                voxels.add(mesh, instance.matrix(), entry);
            }
        }
        List<Voxel> out = new ArrayList<>(voxels.cells.size());
        voxels.cells.forEach((key, look) -> out.add(new Voxel(x(key), y(key), z(key), look.color, look.material)));
        return out;
    }

    /** The blocks imported into Blender and deleted there, in the world: they are dug out (see {@code extras.py}, "dig"). */
    public static List<int[]> dug(SceneModel model, SceneEntry entry) {
        blendermine.core.link.Message dig = model.extra("dig");
        List<int[]> out = new ArrayList<>();
        if (dig == null) {
            return out;
        }
        java.nio.ByteBuffer data = dig.blob();
        for (int i = 0; i + 12 <= data.capacity(); i += 12) {
            double[] p = blendermine.core.script.Motion.world(entry, new double[] {data.getFloat(i), data.getFloat(i + 4), data.getFloat(i + 8)});
            out.add(new int[] {(int) Math.floor(p[0]), (int) Math.floor(p[1]), (int) Math.floor(p[2])});
        }
        return out;
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | (y & 0xFFFL);
    }

    private static int x(long key) {
        return (int) (key >> 38);
    }

    private static int z(long key) {
        return (int) (key << 26 >> 38);
    }

    private static int y(long key) {
        return (int) (key << 52 >> 52);
    }

    private void put(int x, int y, int z, Look look) {
        cells.putIfAbsent(key(x, y, z), look);
        if (cells.size() > MAX) {
            throw new IllegalStateException("more than " + MAX + " blocks");
        }
    }

    private void add(SceneModel.Mesh mesh, float[] matrix, SceneEntry entry) {
        double[][] place = new double[mesh.corners()][];
        for (int i = 0; i < place.length; i++) {
            int o = i * SceneModel.CORNER;
            double px = mesh.data().getFloat(o), py = mesh.data().getFloat(o + 4), pz = mesh.data().getFloat(o + 8);
            double[] p = new double[3];
            for (int r = 0; r < 3; r++) {
                p[r] = matrix[r * 4] * px + matrix[r * 4 + 1] * py + matrix[r * 4 + 2] * pz + matrix[r * 4 + 3];
            }
            place[i] = blendermine.core.script.Motion.world(entry, p);
        }
        // the surface, seen from the three sides; and from above, where each column goes in and out
        Map<Long, TreeMap<Double, Look>> columns = new HashMap<>();
        for (SceneModel.Range range : mesh.ranges()) {
            SceneModel.Material material = model.material(range.material());
            SceneModel.Texture texture = material == null || material.texture().isEmpty() ? null : model.texture(material.texture());
            java.nio.ByteBuffer pixels = texture == null ? null : texture.pixels();
            for (int t = range.first(); t + 2 < range.first() + range.count(); t += 3) {
                for (int axis = 0; axis < 3; axis++) {
                    cut(mesh, place, t, axis, material, texture, pixels, columns);
                }
            }
        }
        columns.forEach((column, hits) -> {
            if (hits.size() % 2 != 0) {
                return; // not closed there: only its surface
            }
            Map.Entry<Double, Look> in = null;
            for (Map.Entry<Double, Look> hit : hits.entrySet()) {
                if (in == null) {
                    in = hit;
                    continue;
                }
                for (int y = (int) Math.ceil(in.getKey() - 0.5 - 1e-6); y + 0.5 <= hit.getKey() + 1e-6; y++) {
                    put(x(column), y, z(column), hit.getValue());
                }
                in = null;
            }
        });
    }

    /** The places where the lines through the middles of the blocks, along an axis, meet a triangle. */
    private void cut(SceneModel.Mesh mesh, double[][] place, int t, int axis, SceneModel.Material material, SceneModel.Texture texture,
                     java.nio.ByteBuffer pixels, Map<Long, TreeMap<Double, Look>> columns) {
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        double[] a = place[t], b = place[t + 1], c = place[t + 2];
        double area = (b[u] - a[u]) * (c[v] - a[v]) - (c[u] - a[u]) * (b[v] - a[v]);
        if (Math.abs(area) < 1e-9) {
            return;
        }
        // a hair aside: a line must not go through the edge of two triangles
        double du = 0.5 + 1.3e-5, dv = 0.5 + 2.7e-5;
        int u0 = (int) Math.ceil(Math.min(a[u], Math.min(b[u], c[u])) - du), u1 = (int) Math.floor(Math.max(a[u], Math.max(b[u], c[u])) - du);
        int v0 = (int) Math.ceil(Math.min(a[v], Math.min(b[v], c[v])) - dv), v1 = (int) Math.floor(Math.max(a[v], Math.max(b[v], c[v])) - dv);
        if ((long) (u1 - u0 + 1) * (v1 - v0 + 1) > 4L * MAX) {
            throw new IllegalStateException("more than " + MAX + " blocks");
        }
        // towards the inside: the block that the surface belongs to
        double inward = area > 0 ? -1 : 1;
        for (int i = u0; i <= u1; i++) {
            for (int j = v0; j <= v1; j++) {
                double pu = i + du, pv = j + dv;
                double wb = ((pu - a[u]) * (c[v] - a[v]) - (c[u] - a[u]) * (pv - a[v])) / area;
                double wc = ((b[u] - a[u]) * (pv - a[v]) - (pu - a[u]) * (b[v] - a[v])) / area;
                if (wb < 0 || wc < 0 || wb + wc > 1) {
                    continue;
                }
                double along = a[axis] + (b[axis] - a[axis]) * wb + (c[axis] - a[axis]) * wc;
                Look look = look(mesh, t, 1 - wb - wc, wb, wc, material, texture, pixels);
                int[] cell = new int[3];
                cell[u] = i;
                cell[v] = j;
                cell[axis] = (int) Math.floor(along + inward * 0.25);
                put(cell[0], cell[1], cell[2], look);
                if (axis == 1) {
                    columns.computeIfAbsent(key(cell[0], 0, cell[2]), k -> new TreeMap<>()).put(along, look);
                }
            }
        }
    }

    private static Look look(SceneModel.Mesh mesh, int t, double wa, double wb, double wc, SceneModel.Material material, SceneModel.Texture texture, java.nio.ByteBuffer pixels) {
        double[] weights = {wa, wb, wc};
        double r = 0, g = 0, b = 0, s = 0, q = 0;
        for (int k = 0; k < 3; k++) {
            int o = (t + k) * SceneModel.CORNER;
            s += weights[k] * mesh.data().getFloat(o + 12);
            q += weights[k] * mesh.data().getFloat(o + 16);
            r += weights[k] * (mesh.data().get(o + 24) & 255);
            g += weights[k] * (mesh.data().get(o + 25) & 255);
            b += weights[k] * (mesh.data().get(o + 26) & 255);
        }
        float[] color = material == null ? new float[] {0.8F, 0.8F, 0.8F} : material.color();
        r *= color[0];
        g *= color[1];
        b *= color[2];
        if (texture != null) {
            int x = Math.min(texture.width() - 1, (int) ((s - Math.floor(s)) * texture.width())), y = Math.min(texture.height() - 1, (int) ((q - Math.floor(q)) * texture.height()));
            int o = (y * texture.width() + x) * 4;
            r *= (pixels.get(o) & 255) / 255.0;
            g *= (pixels.get(o + 1) & 255) / 255.0;
            b *= (pixels.get(o + 2) & 255) / 255.0;
        }
        return new Look(clamp(r) << 16 | clamp(g) << 8 | clamp(b), material == null ? "" : material.id().split("\u001f", 2)[0]);
    }

    private static int clamp(double value) {
        return (int) Math.max(0, Math.min(255, Math.round(value)));
    }
}
