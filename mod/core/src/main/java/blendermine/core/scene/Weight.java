package blendermine.core.scene;

import blendermine.core.link.Message;
import java.util.HashSet;
import java.util.Set;

/**
 * How heavy a scene is for the game.
 *
 * @param triangles    drawn at each frame, at most
 * @param parts        that are drawn one by one: each material of each object
 * @param bytes        of its shapes, images and animation, on the graphics card and in memory
 * @param heaviest     the object with the most triangles, and how many
 * @param largest      the image that takes the most room, its size and its bytes
 * @param views        mirrors and screens: each draws the world once more
 */
public record Weight(int objects, long triangles, int parts, long bytes, String heaviest, long heaviestTriangles, String largest, int largestSize, long largestBytes,
                     long animation, int views, int emitters) {
    /** What to do about it, the most useful first. */
    public enum Advice {LIGHT, TRIANGLES, PARTS, IMAGES, ANIMATION, VIEWS, PARTICLES}

    public static Weight of(SceneModel model) {
        long triangles = 0, bytes = 0, heaviest = 0, largest = 0;
        int parts = 0, objects = 0, size = 0;
        String heavy = "", large = "";
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            if (mesh == null || mesh.corners() == 0) {
                continue;
            }
            objects++;
            parts += mesh.ranges().size();
            triangles += mesh.corners() / 3;
            if (mesh.corners() / 3 > heaviest) {
                heaviest = mesh.corners() / 3;
                heavy = instance.key();
            }
        }
        for (SceneModel.Mesh mesh : model.meshes()) {
            bytes += 2L * mesh.data().capacity(); // here, and on the graphics card
        }
        Set<String> seen = new HashSet<>();
        for (SceneModel.Material material : model.materials()) {
            for (String id : material.images()) {
                SceneModel.Texture image = !seen.add(id) ? null : model.texture(id);
                if (image != null) {
                    long one = (long) image.width() * image.height() * 4 * 4 / 3 + image.source().blob().capacity();
                    bytes += one;
                    if (one > largest) {
                        largest = one;
                        large = id;
                        size = Math.max(image.width(), image.height());
                    }
                }
            }
        }
        long animation = model.animation() == null ? 0 : model.animation().bytes();
        Message views = model.extra("views"), particles = model.extra("particles");
        return new Weight(objects, triangles, parts, bytes + animation, name(heavy), heaviest, name(large), size, largest, animation,
                views == null ? 0 : views.json.getAsJsonArray("views").size(), particles == null ? 0 : particles.json.getAsJsonArray("emitters").size());
    }

    /** As people call it: without what makes it unique here. */
    private static String name(String key) {
        String[] parts = key.split("\u001f");
        String last = parts[parts.length - 1];
        int bar = last.indexOf('|');
        return bar > 0 ? last.substring(0, bar) : last;
    }

    public Advice advice() {
        double[] much = {1, triangles / 150_000.0, parts / 250.0, largestBytes / 40e6, animation / 80e6, views * 1.2, emitters / 12.0};
        int most = 0;
        for (int i = 1; i < much.length; i++) {
            most = much[i] > much[most] ? i : most;
        }
        return Advice.values()[most];
    }
}
