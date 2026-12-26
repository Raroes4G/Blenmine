package blendermine.core.solid;

import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.physics.Physical;
import blendermine.core.script.SceneScripts;
import blendermine.core.world.SceneEntry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** The solid objects of a scene. Belongs to one thread once it is made. */
public final class SolidScene {
    /** Larger meshes are prepared aside: one walks through them for a moment. */
    private static final int LARGE = 30_000;

    private final class Body {
        final String key;
        final float[] matrix;
        final CompletableFuture<SolidMesh> mesh;
        final SceneModel.ShapeTrack shape;
        final boolean moves;
        /** Nobody goes through it. Otherwise it is only there for the clicks on what has a script. */
        final boolean solid;
        final SceneModel.Instance instance;
        /** The two moments last asked for: where the object is, and where it was a tick before. */
        private final Pose[] poses = {new Pose(), new Pose()};
        private double shapedAt = Double.NaN;

        Body(SceneModel.Instance instance, CompletableFuture<SolidMesh> mesh, SceneModel.ShapeTrack shape, boolean moves) {
            this.instance = instance;
            this.solid = instance.solid();
            this.key = instance.key();
            this.matrix = instance.matrix();
            this.mesh = mesh;
            this.shape = shape;
            this.moves = moves;
        }

        /** Scripts say where it is. */
        boolean driven() {
            return motion != null && motion.drives(key);
        }

        /** @param back 0 at this time, 1 a tick before */
        Pose pose(double time, boolean plays, int back) {
            if (driven()) {
                Pose pose = poses[back];
                int breaks = motion.breaks();
                if (pose.time != time || pose.placement != placement || pose.breaks != breaks) {
                    pose.breaks = breaks;
                    float[] m = new float[16];
                    motion.matrix(instance, animation, 1 - back, plays ? frame(time - back) : -1, m);
                    pose.set(time, placement, m);
                }
                return pose;
            }
            time -= back;
            boolean animated = plays && moves;
            double when = animated ? time : Double.NEGATIVE_INFINITY;
            Pose pose = poses[animated ? (int) Math.floorMod((long) Math.floor(time), 2L) : 0];
            if (pose.time != when || pose.placement != placement) {
                float[] m = matrix;
                if (animated) {
                    float[] sampled = new float[16];
                    if (animation.matrix(key, frame(time), sampled)) {
                        m = sampled;
                    }
                }
                pose.set(when, placement, m);
            }
            return pose;
        }

        /** The triangles at this moment, or null while they are being prepared. */
        SolidMesh shaped(double time, boolean plays) {
            SolidMesh ready = mesh.getNow(null);
            float frame = shape == null || animation == null ? -1 : driven() ? motion.frame(key, 1, plays ? frame(time) : -1) : plays ? frame(time) : -1;
            if (ready != null && frame >= 0 && shapedAt != frame) {
                float[] positions = new float[shape.vertices() * 3];
                animation.shape(shape, frame, positions);
                ready.deform(positions);
                shapedAt = frame;
            }
            return ready;
        }
    }

    /** Where an object is: 3 rows of 4, to the world and back. */
    private static final class Pose {
        private double time = Double.NaN;
        private SceneEntry placement;
        private int breaks;
        final double[] out = new double[12], back = new double[12];
        boolean valid;

        void set(double time, SceneEntry placement, float[] blender) {
            this.time = time;
            this.placement = placement;
            float[] m = SceneModel.toMinecraft(blender);
            double angle = Math.toRadians(-placement.yaw()), cos = Math.cos(angle) * placement.scale(), sin = Math.sin(angle) * placement.scale();
            for (int k = 0; k < 4; k++) {
                out[k] = cos * m[k] + sin * m[8 + k];
                out[4 + k] = placement.scale() * m[4 + k];
                out[8 + k] = -sin * m[k] + cos * m[8 + k];
            }
            out[3] += placement.x();
            out[7] += placement.y();
            out[11] += placement.z();
            valid = blender[15] != 0 && invert();
        }

        private boolean invert() {
            double a = out[0], b = out[1], c = out[2], d = out[4], e = out[5], f = out[6], g = out[8], h = out[9], i = out[10];
            double determinant = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
            if (!(Math.abs(determinant) > 1e-12)) {
                return false; // flattened: there is no way back
            }
            double s = 1 / determinant;
            double[] r = {(e * i - f * h) * s, (c * h - b * i) * s, (b * f - c * e) * s, (f * g - d * i) * s, (a * i - c * g) * s, (c * d - a * f) * s,
                    (d * h - e * g) * s, (b * g - a * h) * s, (a * e - b * d) * s};
            for (int row = 0; row < 3; row++) {
                System.arraycopy(r, row * 3, back, row * 4, 3);
                back[row * 4 + 3] = -(r[row * 3] * out[3] + r[row * 3 + 1] * out[7] + r[row * 3 + 2] * out[11]);
            }
            return true;
        }
    }

    private static double determinant(double[] m) {
        return m[0] * (m[5] * m[10] - m[6] * m[9]) - m[1] * (m[4] * m[10] - m[6] * m[8]) + m[2] * (m[4] * m[9] - m[5] * m[8]);
    }

    private static double row(double[] m, int row, double x, double y, double z) {
        return m[row * 4] * x + m[row * 4 + 1] * y + m[row * 4 + 2] * z + m[row * 4 + 3];
    }

    /** The box around a box (grown by a margin) once it is transformed. */
    private static double[] around(double[] m, double[] box, double margin) {
        double[] out = new double[6];
        for (int k = 0; k < 3; k++) {
            out[k] = out[k + 3] = m[k * 4 + 3];
            for (int j = 0; j < 3; j++) {
                double p = m[k * 4 + j] * (box[j] - margin), q = m[k * 4 + j] * (box[j + 3] + margin);
                out[k] += Math.min(p, q);
                out[k + 3] += Math.max(p, q);
            }
        }
        return out;
    }

    private SceneEntry placement;
    private Motion motion;
    private List<Body> bodies = List.of();
    private SceneModel.Animation animation;
    private SceneModel model;
    private int changes = -1;
    /** Mesh id -> the mesh it was made of, and the result. */
    private final Map<String, Map.Entry<SceneModel.Mesh, CompletableFuture<SolidMesh>>> meshes = new HashMap<>();

    /** A scene as it is saved. What is not solid is not kept. */
    public static SolidScene of(SceneModel model) {
        SolidScene scene = new SolidScene();
        scene.update(model);
        scene.model = null;
        scene.meshes.clear();
        return scene;
    }

    /** Follows a scene that changes. Cheap when it did not. */
    public void update(SceneModel model) {
        if (model == this.model && model.changes() == changes) {
            return;
        }
        this.model = model;
        changes = model.changes();
        animation = model.animation();
        SceneScripts scripts = model.scripts();
        Physical physical = model.physical();
        List<Body> found = new ArrayList<>();
        // a scene made to be placed as an item may be solid as a whole (see gameplay.py, "item")
        boolean all = model.extra("item") != null && model.extra("item").flag("solid");
        // what breaks blocks is looked for in them, and one goes through a portal
        java.util.Set<String> wreckers = names(model, "wreckers", "objects", "keys"), tight = names(model, "tight", "walls", "keys"), portals = names(model, "portals", "items", "object");
        for (SceneModel.Instance instance : model.instances()) {
            if (portals.contains(instance.key())) {
                continue;
            }
            SceneModel.Mesh mesh = all || instance.solid() || wreckers.contains(instance.key()) || tight.contains(instance.key()) || scripts != null && scripts.scripted(instance.key()) != null
                    || physical != null && physical.whole(instance.key()) != null ? model.mesh(instance.mesh()) : null;
            if (mesh == null || mesh.corners() < 3) {
                continue;
            }
            SceneModel.ShapeTrack shape = animation == null ? null : animation.meshes.get(mesh.id());
            CompletableFuture<SolidMesh> solid;
            if (shape != null) {
                solid = prepare(mesh); // not shared: it changes with the time
            } else {
                Map.Entry<SceneModel.Mesh, CompletableFuture<SolidMesh>> known = meshes.get(mesh.id());
                if (known == null || known.getKey() != mesh) {
                    known = Map.entry(mesh, prepare(mesh));
                    meshes.put(mesh.id(), known);
                }
                solid = known.getValue();
            }
            found.add(new Body(instance, solid, shape, animation != null && animation.objects.containsKey(instance.key())));
        }
        meshes.keySet().removeIf(id -> model.mesh(id) == null);
        bodies = found;
    }

    private static java.util.Set<String> names(SceneModel model, String kind, String list, String field) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (model.extra(kind) != null) {
            for (com.google.gson.JsonElement element : model.extra(kind).json.getAsJsonArray(list)) {
                com.google.gson.JsonElement names = element.getAsJsonObject().get(field);
                if (names.isJsonArray()) {
                    names.getAsJsonArray().forEach(name -> out.add(name.getAsString()));
                } else {
                    out.add(names.getAsString());
                }
            }
        }
        return out;
    }

    /** Whether an object is between two places. */
    public boolean between(String key, double[] from, double[] to, double time, boolean playing) {
        boolean plays = playing && animation != null;
        for (Body body : bodies) {
            if (body.key.equals(key)) {
                double[] box = new double[6];
                for (int k = 0; k < 3; k++) {
                    box[k] = Math.min(from[k], to[k]);
                    box[k + 3] = Math.max(from[k], to[k]);
                }
                Triangles near = new Triangles();
                collect(body, box, time, plays, 0, near);
                return near.count() > 0 && near.ray(from, to, false, new double[3]) <= 1;
            }
        }
        return false;
    }

    /** A block of the world. */
    public interface Cells {
        void cell(int x, int y, int z);
    }

    /**
     * The blocks that the surface of an object goes through during the tick that ends at this time.
     *
     * @param most places looked at: a mesh with more is looked at less finely
     * @return how fast its middle goes, in blocks per second, or null if it does not move
     */
    public double[] sweep(String key, double time, boolean playing, int most, Cells into) {
        boolean plays = playing && animation != null;
        for (Body body : bodies) {
            if (!body.key.equals(key) || !(plays && body.moves) && !body.driven()) {
                continue;
            }
            Pose old = body.pose(time, plays, 1), now = body.pose(time, plays, 0);
            SolidMesh mesh = now.valid && old.valid ? body.shaped(time, plays) : null;
            if (mesh == null) {
                return null;
            }
            double[] box = mesh.box(), a = around(old.out, box, 0), b = around(now.out, box, 0);
            double moved = 0;
            for (int k = 0; k < 6; k++) {
                moved = Math.max(moved, Math.abs(a[k] - b[k]));
            }
            double[] speed = new double[3];
            for (int k = 0; k < 3; k++) {
                speed[k] = (b[k] + b[k + 3] - a[k] - a[k + 3]) / 2 * 20;
            }
            double turned = 0;
            for (int i = 0; i < 12; i++) {
                turned = Math.max(turned, i % 4 == 3 ? 0 : Math.abs(old.out[i] - now.out[i]));
            }
            if (moved > 16 || moved < 1e-4 && turned < 1e-5) {
                return null; // it jumped, or it is still
            }
            int steps = Math.clamp((int) Math.ceil(moved / 0.6), 1, 8);
            double[] m = new double[12];
            for (int step = 1; step <= steps; step++) {
                double t = (double) step / steps;
                for (int i = 0; i < 12; i++) {
                    m[i] = old.out[i] + (now.out[i] - old.out[i]) * t;
                }
                mesh.visit(new double[] {-1e30, -1e30, -1e30, 1e30, 1e30, 1e30}, (c, o) -> {
                    double[] p = new double[9];
                    double longest = 0;
                    for (int corner = 0; corner < 3; corner++) {
                        for (int axis = 0; axis < 3; axis++) {
                            p[corner * 3 + axis] = row(m, axis, c[o + corner * 3], c[o + corner * 3 + 1], c[o + corner * 3 + 2]);
                        }
                    }
                    for (int axis = 0; axis < 3; axis++) {
                        longest = Math.max(longest, Math.max(p[axis], Math.max(p[3 + axis], p[6 + axis])) - Math.min(p[axis], Math.min(p[3 + axis], p[6 + axis])));
                    }
                    int parts = Math.clamp((int) Math.ceil(longest / 0.45), 1, 64);
                    for (int i = 0; i <= parts; i++) {
                        for (int j = 0; j <= parts - i; j++) {
                            double u = (double) i / parts, v = (double) j / parts, w = 1 - u - v;
                            into.cell((int) Math.floor(p[0] * w + p[3] * u + p[6] * v), (int) Math.floor(p[1] * w + p[4] * u + p[7] * v), (int) Math.floor(p[2] * w + p[5] * u + p[8] * v));
                        }
                    }
                });
            }
            return speed;
        }
        return null;
    }

    private static CompletableFuture<SolidMesh> prepare(SceneModel.Mesh mesh) {
        return mesh.corners() > LARGE * 3 ? CompletableFuture.supplyAsync(() -> new SolidMesh(mesh)) : CompletableFuture.completedFuture(new SolidMesh(mesh));
    }

    public void place(SceneEntry placement) {
        this.placement = placement;
    }

    /** Where its scripts put its objects, or null. */
    public void motion(Motion motion) {
        this.motion = motion;
    }

    public SceneEntry placement() {
        return placement;
    }

    public boolean empty() {
        return bodies.isEmpty();
    }

    private float frame(double time) {
        return (float) (time / 20 * animation.fps % animation.frames);
    }

    /** Adds the triangles near a box. Time is in ticks. */
    void collect(double[] box, double time, boolean playing, Triangles into) {
        for (Body body : bodies) {
            if (body.solid) {
                collect(body, box, time, playing && animation != null, 0, into);
            }
        }
    }

    private static void collect(Body body, double[] box, double time, boolean plays, int back, Triangles into) {
        collect(body, body.pose(time, plays, back), box, time, plays, back, into);
    }

    private static void collect(Body body, Pose pose, double[] box, double time, boolean plays, int back, Triangles into) {
        SolidMesh mesh = pose.valid ? body.shaped(time - back, plays) : null;
        if (mesh == null) {
            return;
        }
        double[] m = pose.out;
        double[] p = new double[9];
        boolean mirrored = determinant(m) < 0; // the outside must stay outside
        mesh.visit(around(pose.back, box, 0.01), (c, o) -> {
            for (int axis = 0; axis < 3; axis++) {
                double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
                for (int corner = 0; corner < 3; corner++) {
                    double value = row(m, axis, c[o + corner * 3], c[o + corner * 3 + 1], c[o + corner * 3 + 2]);
                    p[corner * 3 + axis] = value;
                    low = Math.min(low, value);
                    high = Math.max(high, value);
                }
                if (low > box[axis + 3] + 0.01 || high < box[axis] - 0.01) {
                    return;
                }
            }
            if (mirrored) {
                into.add(p[0], p[1], p[2], p[6], p[7], p[8], p[3], p[4], p[5]);
            } else {
                into.add(p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8]);
            }
        });
    }

    /** What does not fall: the ground of the bodies that do. */
    void collectStill(double[] box, double time, boolean playing, Triangles into) {
        for (Body body : bodies) {
            if (body.solid && (motion == null || !motion.falls(body.key))) {
                double[] before = before(body, time, playing && animation != null);
                into.moving(before, playing && animation != null && body.moves || body.driven() ? placement.id() + "|" + body.key : null); // even while it waits
                collect(body, box, time, playing && animation != null, 0, into);
            }
        }
        into.moving(null, null);
    }

    /** From where a place of an object is to where it was a tick before: 3 rows of 4. Null if it did not move, or jumped. */
    private static double[] before(Body body, double time, boolean plays) {
        if (!(plays && body.moves) && !body.driven()) {
            return null;
        }
        Pose old = body.pose(time, plays, 1), now = body.pose(time, plays, 0);
        if (!old.valid || !now.valid) {
            return null;
        }
        double[] out = new double[12];
        double most = 0;
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 4; c++) {
                out[r * 4 + c] = old.out[r * 4] * now.back[c] + old.out[r * 4 + 1] * now.back[4 + c] + old.out[r * 4 + 2] * now.back[8 + c] + (c == 3 ? old.out[r * 4 + 3] : 0);
            }
            double moved = old.out[r * 4 + 3] - now.out[r * 4 + 3];
            most += moved * moved;
        }
        double turned = 0;
        for (int i = 0; i < 12; i++) {
            turned = Math.max(turned, i % 4 == 3 ? 0 : Math.abs(out[i] - (i % 5 == 0 ? 1 : 0)));
        }
        return most > 4 || turned > 0.8 || most < 1e-12 && turned < 1e-9 ? null : out;
    }

    /**
     * How what lies in a box, as the scene stands in Blender, is carried to where it is a tick before this time: by the object
     * under it, if that moves in the world. 3 rows of 4, or null.
     */
    double[] carried(double[] box, double time, boolean playing) {
        boolean plays = playing && animation != null;
        double[] feet = {box[0], box[1] - 0.12, box[2], box[3], box[1] + 0.12, box[5]};
        for (Body body : bodies) {
            if (!body.solid || !(plays && body.moves) && !body.driven() || motion != null && motion.falls(body.key)) {
                continue;
            }
            Pose rest = new Pose(), now = body.pose(time, plays, 1);
            rest.set(time, placement, body.matrix);
            if (!rest.valid || !now.valid) {
                continue;
            }
            Triangles under = new Triangles();
            collect(body, rest, feet, time, plays, 1, under);
            if (under.touches(feet)) {
                double[] out = new double[12];
                for (int r = 0; r < 3; r++) {
                    for (int c = 0; c < 4; c++) {
                        out[r * 4 + c] = now.out[r * 4] * rest.back[c] + now.out[r * 4 + 1] * rest.back[4 + c] + now.out[r * 4 + 2] * rest.back[8 + c]
                                + (c == 3 ? now.out[r * 4 + 3] : 0);
                    }
                }
                return out;
            }
        }
        return null;
    }

    /** The boxes of what moved during the tick that ends at this time, but for what falls. */
    void movers(double time, boolean playing, java.util.function.Consumer<double[]> into) {
        boolean plays = playing && animation != null;
        for (Body body : bodies) {
            if (body.solid && (plays && body.moves || body.driven()) && (motion == null || !motion.falls(body.key)) && before(body, time, plays) != null) {
                SolidMesh mesh = body.shaped(time, plays);
                if (mesh != null) {
                    into.accept(around(body.pose(time, plays, 0).out, mesh.box(), 0));
                }
            }
        }
    }

    /** The breakable object a segment meets first: how far (0 to 1) and its name; or null. */
    SolidWorld.Pick breakable(double[] from, double[] to, double time, boolean playing) {
        Physical physical = motion == null ? null : motion.physical();
        if (physical == null || physical.breakables().isEmpty()) {
            return null;
        }
        double[] box = new double[6], normal = new double[3];
        for (int k = 0; k < 3; k++) {
            box[k] = Math.min(from[k], to[k]);
            box[k + 3] = Math.max(from[k], to[k]);
        }
        SolidWorld.Pick best = null;
        for (Body body : bodies) {
            Physical.Breakable whole = physical.whole(body.key);
            if (whole == null || motion.isBroken(whole.name())) {
                continue;
            }
            Triangles triangles = new Triangles();
            collect(body, box, time, playing && animation != null, 0, triangles);
            double along = triangles.count() == 0 ? 2 : triangles.ray(from, to, false, normal);
            if (along <= 1 && (best == null || along < best.along())) {
                best = new SolidWorld.Pick(along, this, whole.name());
            }
        }
        return best;
    }

    /** What has a script, on a segment that is not long. */
    SolidWorld.Pick pick(double[] from, double[] to, double time, boolean playing) {
        SceneScripts scripts = motion == null ? null : motion.scripts();
        Physical physical = motion == null ? null : motion.physical();
        if (scripts == null && (physical == null || physical.rides().isEmpty())) {
            return null;
        }
        double[] box = new double[6], normal = new double[3];
        for (int k = 0; k < 3; k++) {
            box[k] = Math.min(from[k], to[k]);
            box[k + 3] = Math.max(from[k], to[k]);
        }
        SolidWorld.Pick best = null;
        for (Body body : bodies) {
            SceneScripts.Item item = scripts == null ? null : scripts.scripted(body.key);
            Physical.Part part = item != null || physical == null ? null : physical.part(body.key);
            String name = item != null ? item.name() : part != null && physical.rides().containsKey(part.body()) ? physical.bodies().get(part.body()).name() : null;
            if (name == null) {
                continue;
            }
            Triangles triangles = new Triangles();
            collect(body, box, time, playing && animation != null, 0, triangles);
            double along = triangles.count() == 0 ? 2 : triangles.ray(from, to, false, normal);
            if (along <= 1 && (best == null || along < best.along())) {
                best = new SolidWorld.Pick(along, this, name);
            }
        }
        return best;
    }

    /**
     * What an animated object does to something in the world during the tick that ends at this time: it takes along
     * what stands on it and pushes what it enters. Returns the movement and the turn in degrees, or null.
     */
    double[] carry(double[] box, double time, boolean playing) {
        boolean plays = playing && animation != null;
        if (!plays && motion == null) {
            return null;
        }
        // the clocks of the client and of the server differ by a tick at times: the feet may be a little off
        double[] feet = {box[0], box[1] - 0.2, box[2], box[3], box[1] + 0.2, box[5]};
        double[] inside = {box[0] + 0.02, box[1] + 0.02, box[2] + 0.02, box[3] - 0.02, box[4] - 0.02, box[5] - 0.02};
        double[] both = {box[0], box[1] - 0.2, box[2], box[3], box[4], box[5]};
        for (Body body : bodies) {
            if (!body.solid || !(plays && body.moves) && !body.driven()) {
                continue;
            }
            Triangles before = new Triangles();
            collect(body, both, time, plays, 1, before);
            boolean carried = before.touches(feet);
            if (!carried) {
                Triangles now = new Triangles();
                collect(body, inside, time, plays, 0, now);
                if (!now.touches(inside) || before.touches(inside)) {
                    continue;
                }
            }
            Pose old = body.pose(time, plays, 1), next = body.pose(time, plays, 0);
            if (!old.valid || !next.valid) {
                continue;
            }
            double x = (box[0] + box[3]) / 2, y = box[1], z = (box[2] + box[5]) / 2;
            double lx = row(old.back, 0, x, y, z), ly = row(old.back, 1, x, y, z), lz = row(old.back, 2, x, y, z);
            double[] moved = {row(next.out, 0, lx, ly, lz) - x, row(next.out, 1, lx, ly, lz) - y, row(next.out, 2, lx, ly, lz) - z,
                    carried ? turn(old.out, next.out) : 0};
            if (moved[0] * moved[0] + moved[1] * moved[1] + moved[2] * moved[2] > 4) {
                continue; // the animation starts again, or the object jumps: nobody can follow
            }
            return moved;
        }
        return null;
    }

    /** How much the object turned around the vertical, in degrees of Minecraft. */
    private static double turn(double[] old, double[] next) {
        int best = 0;
        double longest = -1;
        for (int k = 0; k < 3; k++) { // the axis of the object that is the most level
            double length = old[k] * old[k] + old[8 + k] * old[8 + k];
            if (length > longest) {
                longest = length;
                best = k;
            }
        }
        double turn = Math.toDegrees(Math.atan2(next[8 + best], next[best]) - Math.atan2(old[8 + best], old[best]));
        return turn > 180 ? turn - 360 : turn < -180 ? turn + 360 : turn;
    }
}
