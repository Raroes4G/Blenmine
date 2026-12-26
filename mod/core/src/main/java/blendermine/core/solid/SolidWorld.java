package blendermine.core.solid;

/** Everything solid that Blender put in a world, as one side (the client or the server) knows it. */
public interface SolidWorld {
    interface Visitor {
        /** @param playing its animation runs */
        void scene(SolidScene scene, boolean playing);
    }

    /** Calls the visitor with each scene of a dimension that has something solid. */
    void solids(String dimension, Visitor visitor);

    default boolean any(String dimension) {
        boolean[] found = new boolean[1];
        solids(dimension, (scene, playing) -> found[0] = true);
        return found[0];
    }

    /** The triangles near a box, or null if there are none. Time is in ticks. */
    default Triangles near(String dimension, double[] box, double time) {
        Triangles triangles = new Triangles();
        solids(dimension, (scene, playing) -> scene.collect(box, time, playing, triangles));
        return triangles.count() == 0 ? null : triangles;
    }

    /** The same, without what the simulation of the physics moves. */
    default Triangles nearStill(String dimension, double[] box, double time) {
        Triangles triangles = new Triangles();
        solids(dimension, (scene, playing) -> scene.collectStill(box, time, playing, triangles));
        return triangles.count() == 0 ? null : triangles;
    }

    /** The boxes of what an animation or a script moved during the tick that ends at this time. */
    default void movers(String dimension, double time, java.util.function.Consumer<double[]> into) {
        solids(dimension, (scene, playing) -> scene.movers(time, playing, into));
    }

    /** See {@link SolidScene#carried}. */
    default double[] carried(String dimension, double[] box, double time) {
        double[][] found = new double[1][];
        solids(dimension, (scene, playing) -> found[0] = found[0] != null ? found[0] : scene.carried(box, time, playing));
        return found[0];
    }

    /** See {@link SolidScene#breakable}. */
    default Pick breakable(String dimension, double[] from, double[] to, double time) {
        Pick[] found = new Pick[1];
        solids(dimension, (scene, playing) -> {
            Pick pick = scene.breakable(from, to, time, playing);
            if (pick != null && (found[0] == null || pick.along() < found[0].along())) {
                found[0] = pick;
            }
        });
        return found[0];
    }

    /** See {@link blendermine.core.script.Motion#seat}. */
    double[] seat(int entity);

    /** The scripted object a segment meets first: how far (0 to 1) and its name; or null. */
    record Pick(double along, SolidScene scene, String object) {}

    default Pick pick(String dimension, double[] from, double[] to, double time) {
        Pick[] found = new Pick[1];
        solids(dimension, (scene, playing) -> {
            Pick pick = scene.pick(from, to, time, playing);
            if (pick != null && (found[0] == null || pick.along() < found[0].along())) {
                found[0] = pick;
            }
        });
        return found[0];
    }

    /** See {@link SolidScene#carry}. */
    default double[] carry(String dimension, double[] box, double time) {
        double[][] found = new double[1][];
        solids(dimension, (scene, playing) -> {
            if (found[0] == null) {
                found[0] = scene.carry(box, time, playing);
            }
        });
        return found[0];
    }

    /** The first surface on a segment: how far (0 to 1) and its normal; or null. */
    default double[] ray(String dimension, double[] from, double[] to, double time, boolean wallsOnly) {
        double length = Math.sqrt((to[0] - from[0]) * (to[0] - from[0]) + (to[1] - from[1]) * (to[1] - from[1]) + (to[2] - from[2]) * (to[2] - from[2]));
        if (!(length < 1024)) {
            return null;
        }
        int pieces = Math.max(1, (int) Math.ceil(length / 4)); // the box around a long one would hold too much
        double[] normal = new double[3];
        for (int i = 0; i < pieces; i++) {
            double[] p = new double[3], q = new double[3], box = new double[6];
            for (int k = 0; k < 3; k++) {
                p[k] = from[k] + (to[k] - from[k]) * i / pieces;
                q[k] = from[k] + (to[k] - from[k]) * (i + 1) / pieces;
                box[k] = Math.min(p[k], q[k]);
                box[k + 3] = Math.max(p[k], q[k]);
            }
            Triangles triangles = near(dimension, box, time);
            double along = triangles == null ? Double.POSITIVE_INFINITY : triangles.ray(p, q, wallsOnly, normal);
            if (along <= 1) {
                return new double[] {(i + along) / pieces, normal[0], normal[1], normal[2]};
            }
        }
        return null;
    }

    default Triangles.Cell cell(String dimension, int x, int y, int z, double time) {
        return cell(dimension, x, y, z, time, 0.6);
    }

    /** @param width of the mob that looks for its way, in blocks */
    default Triangles.Cell cell(String dimension, int x, int y, int z, double time, double width) {
        Triangles triangles = near(dimension, new double[] {x, y - 0.005, z, x + 1, y + 1.005, z + 1}, time);
        return triangles == null ? Triangles.Cell.FREE : triangles.cell(x, y, z, width);
    }

    /** The highest place to stand on in the middle of a column, or NaN. */
    default double floor(String dimension, double x, double y0, double y1, double z, double time) {
        double[] box = {x - 0.05, y0, z - 0.05, x + 0.05, y1, z + 0.05};
        Triangles triangles = near(dimension, box, time);
        return triangles == null ? Double.NaN : triangles.ground(box);
    }
}
