package blendermine.core.water;

import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The inside of what is closed among the objects of a scene: a car with its doors and its windows shut, a submarine, a
 * house. No water is in it, wherever it goes. Found from the triangles that one sees, not from what is solid: space is cut
 * in small cubes, and what cannot be reached from outside is inside. An open door, or a window without glass, and nothing is
 * inside any more: the water comes in.
 *
 * <p>Objects that touch are looked at together, in the axes of the largest: as long as they move together, nothing is worked
 * out again. Belongs to one thread.
 */
public final class Hulls {
    /** The cubes are this large, in blocks, unless there would be too many. */
    private static final double FINE = 0.1;
    private static final int MOST = 112, OBJECTS = 2000;
    /** Larger than this is a landscape, not something closed; a flat thing is a ground from this size. In blocks. */
    private static final double HUGE = 110, GROUND = 24;
    /** What is smaller than this, in cubic blocks, is the inside of a wall. */
    private static final double SMALL = 0.04;
    /** Once open, it is full after so many seconds. */
    private static final double FILLS = 2.5;

    /** Cubes in the axes of an object: {@link #OUT}, {@link #WALL} or {@link #IN}; rows along x, then y, then z. */
    public static final class Grid {
        public static final byte OUT = 0, WALL = 1, IN = 2;
        static final Grid NONE = new Grid(0, 0, 0, new double[3], new double[3], new byte[0]);
        public final int nx, ny, nz;
        /** The corner of the first cube, and the sides of one. */
        public final double[] from, side;
        public final byte[] cubes;

        Grid(int nx, int ny, int nz, double[] from, double[] side, byte[] cubes) {
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
            this.from = from;
            this.side = side;
            this.cubes = cubes;
        }

        public byte at(int x, int y, int z) {
            return x < 0 || y < 0 || z < 0 || x >= nx || y >= ny || z >= nz ? OUT : cubes[(z * ny + y) * nx + x];
        }

        /** 1 inside, 0 outside, between both in what is around it. */
        double inside(double x, double y, double z) {
            double gx = (x - from[0]) / side[0] - 0.5, gy = (y - from[1]) / side[1] - 0.5, gz = (z - from[2]) / side[2] - 0.5, sum = 0;
            int ix = (int) Math.floor(gx), iy = (int) Math.floor(gy), iz = (int) Math.floor(gz);
            for (int i = 0; i < 8; i++) {
                int dx = i & 1, dy = i >> 1 & 1, dz = i >> 2;
                sum += at(ix + dx, iy + dy, iz + dz) * Math.abs(1 - dx - gx + ix) * Math.abs(1 - dy - gy + iy) * Math.abs(1 - dz - gz + iz);
            }
            return sum / IN;
        }
    }

    /**
     * Something closed, where it is now.
     *
     * @param key     of the object whose axes are used
     * @param toWorld 3 rows of 4, from these axes; and back
     * @param water   the height of the water that has come in since it is open; {@link Double#NEGATIVE_INFINITY} for none
     * @param box     around it, in the world
     */
    public record Hull(String key, double[] toWorld, double[] toLocal, Grid grid, double water, double[] box) {
        public boolean dry(double x, double y, double z) {
            return y > water && x > box[0] && y > box[1] && z > box[2] && x < box[3] && y < box[4] && z < box[5]
                    && grid.inside(row(toLocal, 0, x, y, z), row(toLocal, 1, x, y, z), row(toLocal, 2, x, y, z)) > 0.5;
        }
    }

    public interface Wet {
        /** There may be water in this box of the world: x, y, z twice. */
        boolean may(double[] box);
    }

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Blenmine hulls");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY + 1);
        return thread;
    });

    /** An object at a moment. */
    private static final class Body {
        SceneModel.Instance instance;
        SceneModel.Mesh mesh;
        double[] toWorld, box;
        double volume;
        float frame;
        int group;
    }

    private final Map<Long, CompletableFuture<Grid>> grids = new LinkedHashMap<>(64, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, CompletableFuture<Grid>> eldest) {
            return size() > 300;
        }
    };
    private final Map<SceneModel.Mesh, float[]> sizes = new HashMap<>();
    /** For each closed thing, what it was at the frames that were seen. */
    private final Map<String, TreeMap<Float, Grid>> seen = new HashMap<>();
    private final Map<String, Grid> last = new HashMap<>();
    private SceneModel model;
    private SceneEntry entry;
    private int changes;
    private float at = Float.NaN, gap;
    private List<Hull> found = List.of();
    private boolean waiting;

    /**
     * @param animation what plays, or null
     * @param frame     of it, or of the timeline of Blender when nothing plays
     * @param fps       frames a second
     * @param partial   for what scripts move: between the last tick and this one
     * @param gap       holes this narrow are closed, in blocks
     */
    public List<Hull> at(SceneEntry entry, SceneModel model, SceneModel.Animation animation, float frame, float fps, Motion motion, float partial, float gap, Wet wet) {
        boolean same = model == this.model && model.changes() == changes && entry.equals(this.entry) && gap == this.gap;
        if (same && !waiting && motion == null && (frame == at || animation == null)) {
            return found;
        }
        if (!same) {
            if (model != this.model) {
                sizes.clear();
                last.clear();
            }
            if (model != this.model || animation != null) {
                seen.clear();
            }
            sizes.keySet().removeIf(mesh -> model.mesh(mesh.id()) != mesh);
        }
        this.model = model;
        this.entry = entry;
        this.gap = gap;
        changes = model.changes();
        at = frame;
        waiting = false;
        found = find(bodies(animation, frame, motion, partial), animation, frame, fps, wet);
        return found;
    }

    /** Looks again, even if nothing moved: water may have come. */
    public void refresh() {
        waiting = true;
    }

    private List<Body> bodies(SceneModel.Animation animation, float frame, Motion motion, float partial) {
        List<Body> bodies = new ArrayList<>();
        if (model.instances().size() > OBJECTS) {
            return bodies;
        }
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            if (mesh == null || mesh.corners() < 3) {
                continue;
            }
            float[] m = instance.matrix();
            boolean driven = motion != null && motion.drives(instance.key());
            if (driven) {
                m = new float[16];
                motion.matrix(instance, model.animation(), partial, animation == null ? -1 : frame, m);
            } else if (animation != null) {
                float[] sampled = new float[16];
                m = animation.matrix(instance.key(), frame, sampled) ? sampled : m;
            }
            if (m[15] == 0) {
                continue; // not there now
            }
            Body body = new Body();
            body.instance = instance;
            body.mesh = mesh;
            body.frame = animation != null && animation.meshes.containsKey(mesh.id()) ? Math.round(frame) : -1;
            body.toWorld = world(entry, m);
            float[] size = sizes.computeIfAbsent(mesh, Hulls::size);
            body.box = new double[6];
            for (int k = 0; k < 3; k++) {
                body.box[k] = body.box[k + 3] = body.toWorld[k * 4 + 3];
                for (int j = 0; j < 3; j++) {
                    double p = body.toWorld[k * 4 + j] * size[j], q = body.toWorld[k * 4 + j] * size[j + 3];
                    body.box[k] += Math.min(p, q);
                    body.box[k + 3] += Math.max(p, q);
                }
            }
            double x = body.box[3] - body.box[0], y = body.box[4] - body.box[1], z = body.box[5] - body.box[2], long_ = Math.max(x, Math.max(y, z));
            if (long_ > HUGE || long_ > GROUND && Math.min(x, Math.min(y, z)) < 0.03 * long_) {
                continue;
            }
            body.volume = (x + 0.01) * (y + 0.01) * (z + 0.01);
            bodies.add(body);
        }
        return bodies;
    }

    /** x, y, z of Blender to the world: 3 rows of 4. */
    public static double[] world(SceneEntry entry, float[] blender) {
        float[] m = SceneModel.toMinecraft(blender);
        double angle = Math.toRadians(-entry.yaw()), cos = Math.cos(angle) * entry.scale(), sin = Math.sin(angle) * entry.scale();
        double[] out = new double[12];
        for (int k = 0; k < 4; k++) {
            out[k] = cos * m[k] + sin * m[8 + k];
            out[4 + k] = entry.scale() * m[4 + k];
            out[8 + k] = -sin * m[k] + cos * m[8 + k];
        }
        out[3] += entry.x();
        out[7] += entry.y();
        out[11] += entry.z();
        return out;
    }

    static double row(double[] m, int row, double x, double y, double z) {
        return m[row * 4] * x + m[row * 4 + 1] * y + m[row * 4 + 2] * z + m[row * 4 + 3];
    }

    /** Null if it is flattened. */
    static double[] inverse(double[] m) {
        double a = m[0], b = m[1], c = m[2], d = m[4], e = m[5], f = m[6], g = m[8], h = m[9], i = m[10];
        double determinant = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
        if (!(Math.abs(determinant) > 1e-12)) {
            return null;
        }
        double s = 1 / determinant;
        double[] r = {(e * i - f * h) * s, (c * h - b * i) * s, (b * f - c * e) * s, (f * g - d * i) * s, (a * i - c * g) * s, (c * d - a * f) * s, (d * h - e * g) * s,
                (b * g - a * h) * s, (a * e - b * d) * s}, out = new double[12];
        for (int row = 0; row < 3; row++) {
            System.arraycopy(r, row * 3, out, row * 4, 3);
            out[row * 4 + 3] = -(r[row * 3] * m[3] + r[row * 3 + 1] * m[7] + r[row * 3 + 2] * m[11]);
        }
        return out;
    }

    private static float[] size(SceneModel.Mesh mesh) {
        float[] size = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int c = 0; c < mesh.corners(); c++) {
            for (int k = 0; k < 3; k++) {
                float v = mesh.data().getFloat(c * SceneModel.CORNER + k * 4);
                size[k] = Math.min(size[k], v);
                size[k + 3] = Math.max(size[k + 3], v);
            }
        }
        return size;
    }

    // ---------------------------------------------------------------- what is closed

    private static int root(List<Body> bodies, int i) {
        while (bodies.get(i).group != i) {
            i = bodies.get(i).group = bodies.get(bodies.get(i).group).group;
        }
        return i;
    }

    private List<Hull> find(List<Body> bodies, SceneModel.Animation animation, float frame, float fps, Wet wet) {
        bodies.sort((a, b) -> Double.compare(a.box[0], b.box[0]));
        for (int i = 0; i < bodies.size(); i++) {
            bodies.get(i).group = i;
        }
        for (int i = 0; i < bodies.size(); i++) {
            double[] a = bodies.get(i).box;
            for (int k = i + 1; k < bodies.size() && bodies.get(k).box[0] <= a[3] + FINE; k++) {
                double[] b = bodies.get(k).box;
                if (a[1] <= b[4] + FINE && b[1] <= a[4] + FINE && a[2] <= b[5] + FINE && b[2] <= a[5] + FINE) {
                    bodies.get(root(bodies, k)).group = root(bodies, i);
                }
            }
        }
        Map<Integer, List<Body>> groups = new LinkedHashMap<>();
        for (int i = 0; i < bodies.size(); i++) {
            groups.computeIfAbsent(root(bodies, i), key -> new ArrayList<>()).add(bodies.get(i));
        }
        List<Hull> hulls = new ArrayList<>();
        for (List<Body> group : groups.values()) {
            double[] box = {1e9, 1e9, 1e9, -1e9, -1e9, -1e9};
            Body main = null;
            for (Body body : group) {
                for (int k = 0; k < 3; k++) {
                    box[k] = Math.min(box[k], body.box[k]);
                    box[k + 3] = Math.max(box[k + 3], body.box[k + 3]);
                }
                if (main == null || body.volume > main.volume * 1.001 || body.volume > main.volume * 0.999 && body.instance.key().compareTo(main.instance.key()) < 0) {
                    main = body;
                }
            }
            double longest = Math.max(box[3] - box[0], Math.max(box[4] - box[1], box[5] - box[2])), thin = Math.min(box[3] - box[0], Math.min(box[4] - box[1], box[5] - box[2]));
            if (thin < 0.3 || longest > HUGE || !wet.may(box)) {
                continue;
            }
            double[] back = inverse(main.toWorld);
            if (back == null) {
                continue;
            }
            group.sort((a, b) -> a.instance.key().compareTo(b.instance.key()));
            Grid grid = grid(group, main, back, longest, animation);
            hull(main, back, box, grid, frame, fps, hulls);
        }
        return hulls;
    }

    private void hull(Body main, double[] back, double[] box, Grid grid, float frame, float fps, List<Hull> hulls) {
        String key = main.instance.key();
        if (grid == null) { // not worked out yet: what it was just before
            waiting = true;
            grid = last.get(key);
            if (grid == null) {
                return;
            }
        } else {
            last.put(key, grid);
            seen.computeIfAbsent(key, k -> new TreeMap<>()).put(Math.round(frame * 4) / 4F, grid);
        }
        if (grid != Grid.NONE) {
            hulls.add(new Hull(key, main.toWorld, back, grid, Double.NEGATIVE_INFINITY, box));
            return;
        }
        // open: since when?
        TreeMap<Float, Grid> times = seen.get(key);
        for (Map.Entry<Float, Grid> before = times == null ? null : times.lowerEntry(frame); before != null; before = times.lowerEntry(before.getKey())) {
            double since = (frame - before.getKey()) / fps;
            if (since >= FILLS) {
                return;
            }
            if (before.getValue() != Grid.NONE) {
                hulls.add(new Hull(key, main.toWorld, back, before.getValue(), box[1] + (box[4] - box[1]) * since / FILLS, box));
                return;
            }
        }
    }

    /** Null while it is being worked out. */
    private Grid grid(List<Body> group, Body main, double[] back, double longest, SceneModel.Animation animation) {
        double side = Math.max(FINE, longest / MOST);
        int holes = (int) Math.ceil(gap / side / 2 - 0.25);
        long key = holes;
        double[][] matrices = new double[group.size()][];
        for (int i = 0; i < matrices.length; i++) {
            Body body = group.get(i);
            double[] m = new double[12];
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 4; column++) {
                    m[row * 4 + column] = back[row * 4] * body.toWorld[column] + back[row * 4 + 1] * body.toWorld[4 + column] + back[row * 4 + 2] * body.toWorld[8 + column]
                            + (column == 3 ? back[row * 4 + 3] : 0);
                    key = key * 0x5DEECE66DL + Math.round(m[row * 4 + column] * 100) + 11;
                    key ^= key >>> 29;
                }
            }
            key = (key + body.mesh.revision() * 31L + body.mesh.id().hashCode()) * 0x5DEECE66DL + (long) body.frame;
            matrices[i] = m;
        }
        double[] scale = new double[3];
        for (int k = 0; k < 3; k++) {
            scale[k] = Math.sqrt(main.toWorld[k] * main.toWorld[k] + main.toWorld[4 + k] * main.toWorld[4 + k] + main.toWorld[8 + k] * main.toWorld[8 + k]);
            key = key * 31 + Math.round(scale[k] * 100);
        }
        CompletableFuture<Grid> grid = grids.get(key);
        if (grid == null) {
            SceneModel.Mesh[] meshes = new SceneModel.Mesh[matrices.length];
            float[] frames = new float[matrices.length];
            for (int i = 0; i < meshes.length; i++) {
                meshes[i] = group.get(i).mesh;
                frames[i] = group.get(i).frame;
            }
            double[] sides = {side / scale[0], side / scale[1], side / scale[2]};
            grid = CompletableFuture.supplyAsync(() -> make(meshes, frames, matrices, animation, sides, side, holes), WORKER).exceptionally(e -> Grid.NONE);
            grids.put(key, grid);
        }
        return grid.getNow(null);
    }

    /** The triangles of a mesh, as they are at a frame: 9 numbers each. */
    static float[] triangles(SceneModel.Mesh mesh, SceneModel.Animation animation, float frame) {
        int corners = mesh.corners() / 3 * 3;
        float[] out = new float[corners * 3];
        SceneModel.ShapeTrack shape = frame < 0 || animation == null ? null : animation.meshes.get(mesh.id());
        float[] moved = null;
        if (shape != null && shape.vertices() == mesh.vertices()) {
            moved = new float[shape.vertices() * 3];
            animation.shape(shape, frame, moved);
        }
        for (int c = 0; c < corners; c++) {
            int vertex = moved == null ? 0 : mesh.vertexOf(c);
            for (int k = 0; k < 3; k++) {
                out[c * 3 + k] = moved == null ? mesh.data().getFloat(c * SceneModel.CORNER + k * 4) : moved[vertex * 3 + k];
            }
        }
        return out;
    }

    private static Grid make(SceneModel.Mesh[] meshes, float[] frames, double[][] matrices, SceneModel.Animation animation, double[] side, double size, int holes) {
        List<double[]> all = new ArrayList<>();
        double[] low = {1e18, 1e18, 1e18}, high = {-1e18, -1e18, -1e18};
        for (int i = 0; i < meshes.length; i++) {
            float[] from = triangles(meshes[i], animation, frames[i]);
            double[] to = new double[from.length];
            for (int p = 0; p < from.length; p += 3) {
                for (int k = 0; k < 3; k++) { // counted in cubes
                    to[p + k] = row(matrices[i], k, from[p], from[p + 1], from[p + 2]) / side[k];
                    low[k] = Math.min(low[k], to[p + k]);
                    high[k] = Math.max(high[k], to[p + k]);
                }
            }
            all.add(to);
        }
        int[] n = new int[3];
        int margin = 2 + holes;
        for (int k = 0; k < 3; k++) {
            low[k] = Math.floor(low[k]) - margin;
            n[k] = (int) (Math.ceil(high[k]) - low[k]) + margin;
        }
        if ((long) n[0] * n[1] * n[2] > 6_000_000) {
            return Grid.NONE;
        }
        byte[] cubes = new byte[n[0] * n[1] * n[2]];
        for (double[] triangles : all) {
            for (int t = 0; t < triangles.length; t += 9) {
                wall(triangles, t, low, n, cubes);
            }
        }
        // what is reached from outside, if holes are closed
        boolean[] wall = new boolean[cubes.length];
        for (int i = 0; i < cubes.length; i++) {
            wall[i] = cubes[i] == Grid.WALL;
        }
        for (int i = 0; i < holes; i++) {
            wall = grow(wall, null, n);
        }
        boolean[] outside = new boolean[cubes.length];
        int[] queue = new int[cubes.length];
        int head = 0, tail = 0;
        outside[0] = true; // a margin is all around
        queue[tail++] = 0;
        int[] steps = {1, -1, n[0], -n[0], n[0] * n[1], -n[0] * n[1]};
        while (head < tail) {
            int cell = queue[head++], x = cell % n[0], y = cell / n[0] % n[1], z = cell / n[0] / n[1];
            for (int way = 0; way < 6; way++) {
                if (way == 0 && x == n[0] - 1 || way == 1 && x == 0 || way == 2 && y == n[1] - 1 || way == 3 && y == 0 || way == 4 && z == n[2] - 1 || way == 5 && z == 0) {
                    continue;
                }
                int next = cell + steps[way];
                if (!wall[next] && !outside[next]) {
                    outside[next] = true;
                    queue[tail++] = next;
                }
            }
        }
        for (int i = 0; i < holes; i++) { // back to the walls themselves
            boolean[] before = outside;
            outside = grow(outside, cubes, n);
            if (Arrays.equals(before, outside)) {
                break;
            }
        }
        int inside = 0;
        for (int i = 0; i < cubes.length; i++) {
            if (cubes[i] != Grid.WALL && !outside[i]) {
                cubes[i] = Grid.IN;
                inside++;
            }
        }
        return inside * size * size * size < SMALL ? Grid.NONE
                : new Grid(n[0], n[1], n[2], new double[] {low[0] * side[0], low[1] * side[1], low[2] * side[2]}, side, cubes);
    }

    private static boolean[] grow(boolean[] from, byte[] walls, int[] n) {
        boolean[] out = from.clone();
        for (int z = 0, i = 0; z < n[2]; z++) {
            for (int y = 0; y < n[1]; y++) {
                for (int x = 0; x < n[0]; x++, i++) {
                    if (!from[i] && (walls == null || walls[i] != Grid.WALL)) {
                        out[i] = x > 0 && from[i - 1] || x < n[0] - 1 && from[i + 1] || y > 0 && from[i - n[0]] || y < n[1] - 1 && from[i + n[0]]
                                || z > 0 && from[i - n[0] * n[1]] || z < n[2] - 1 && from[i + n[0] * n[1]];
                        // back into the corners: no wall is so thin that its cubes let one through there
                        for (int k = 0; walls != null && k < 27 && !out[i]; k++) {
                            int kx = x + k % 3 - 1, ky = y + k / 3 % 3 - 1, kz = z + k / 9 - 1;
                            out[i] = kx >= 0 && ky >= 0 && kz >= 0 && kx < n[0] && ky < n[1] && kz < n[2] && from[(kz * n[1] + ky) * n[0] + kx];
                        }
                    }
                }
            }
        }
        return out;
    }

    /** Every cube that a triangle touches is a wall. */
    private static void wall(double[] t, int o, double[] low, int[] n, byte[] cubes) {
        double[] a = new double[9];
        int[] from = new int[3], to = new int[3];
        for (int k = 0; k < 3; k++) {
            for (int c = 0; c < 3; c++) {
                a[c * 3 + k] = t[o + c * 3 + k] - low[k];
            }
            from[k] = Math.max(0, (int) Math.floor(Math.min(a[k], Math.min(a[3 + k], a[6 + k])) - 1e-6));
            to[k] = Math.min(n[k] - 1, (int) Math.floor(Math.max(a[k], Math.max(a[3 + k], a[6 + k])) + 1e-6));
        }
        double ux = a[3] - a[0], uy = a[4] - a[1], uz = a[5] - a[2], vx = a[6] - a[0], vy = a[7] - a[1], vz = a[8] - a[2];
        double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, reach = (Math.abs(nx) + Math.abs(ny) + Math.abs(nz)) / 2 + 1e-9;
        double at = nx * a[0] + ny * a[1] + nz * a[2];
        double[] edges = {ux, uy, uz, a[6] - a[3], a[7] - a[4], a[8] - a[5], -vx, -vy, -vz};
        for (int z = from[2]; z <= to[2]; z++) {
            for (int y = from[1]; y <= to[1]; y++) {
                for (int x = from[0]; x <= to[0]; x++) {
                    int cell = (z * n[1] + y) * n[0] + x;
                    if (cubes[cell] != Grid.WALL && Math.abs(nx * (x + 0.5) + ny * (y + 0.5) + nz * (z + 0.5) - at) <= reach && touches(a, edges, x + 0.5, y + 0.5, z + 0.5)) {
                        cubes[cell] = Grid.WALL;
                    }
                }
            }
        }
    }

    /** No edge of the triangle is apart from the cube around a point. */
    private static boolean touches(double[] a, double[] edges, double x, double y, double z) {
        for (int e = 0; e < 9; e += 3) {
            for (int axis = 0; axis < 3; axis++) {
                double wx = axis == 0 ? 0 : axis == 1 ? edges[e + 2] : -edges[e + 1], wy = axis == 0 ? -edges[e + 2] : axis == 1 ? 0 : edges[e],
                        wz = axis == 0 ? edges[e + 1] : axis == 1 ? -edges[e] : 0;
                double p = wx * (a[0] - x) + wy * (a[1] - y) + wz * (a[2] - z), q = wx * (a[3] - x) + wy * (a[4] - y) + wz * (a[5] - z),
                        r = wx * (a[6] - x) + wy * (a[7] - y) + wz * (a[8] - z), reach = (Math.abs(wx) + Math.abs(wy) + Math.abs(wz)) / 2 + 1e-9;
                if (Math.min(p, Math.min(q, r)) > reach || Math.max(p, Math.max(q, r)) < -reach) {
                    return false;
                }
            }
        }
        return true;
    }
}
