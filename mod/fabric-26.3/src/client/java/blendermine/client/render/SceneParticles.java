package blendermine.client.render;

import blendermine.client.BlenderMineClient;
import blendermine.client.bridge.WorldFeed;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import org.joml.Matrix4d;
import org.joml.Vector3d;

/**
 * Particle systems of Blender as particles of Minecraft (extra "particles", see {@code gameplay.py}): from places on the
 * surface of their emitter, as many a second as Blender emits, along its normal and at random, during the frames of the
 * system; again with each loop of the timeline. The game moves them as its own.
 */
public final class SceneParticles {
    private static final double NEAR = 96;
    private static final int MOST = 300;
    private static final Map<String, Double> owed = new HashMap<>();
    private static final RandomSource random = RandomSource.create();
    /** For the tests: particles made since the start. */
    public static int made;

    private SceneParticles() {}

    public static void tick(Minecraft mc) {
        Studio studio = BlenderMineClient.studio();
        if (studio == null || mc.level == null || mc.player == null || mc.isPaused()) {
            return;
        }
        String dimension = mc.level.dimension().identifier().toString();
        int budget = MOST;
        for (ClientScene scene : studio.scenes()) {
            SceneModel model = scene.model();
            Message particles = model == null ? null : model.extra("particles");
            if (particles == null || !scene.entry().shownIn(dimension) || scene.entry().hidden()
                    || scene.entry().distanceTo(mc.player.getX(), mc.player.getY(), mc.player.getZ()) > NEAR) {
                continue;
            }
            Matrix4d toWorld = WorldFeed.sceneToWorld(scene.entry());
            SceneModel.Animation animation = model.animation();
            double seconds = mc.level.getGameTime() / 20.0;
            for (JsonElement element : particles.json.getAsJsonArray("emitters")) {
                JsonObject emitter = element.getAsJsonObject();
                double end = emitter.get("end").getAsDouble(), start = emitter.get("start").getAsDouble();
                double loop = animation != null ? animation.seconds() : Math.max(end, 1);
                double now = emitter.get("loop").getAsBoolean() || animation != null ? seconds % Math.max(loop, 0.05) : seconds;
                if (now < start || now > end + 0.05 && !(start <= 0 && end >= loop - 0.1)) {
                    continue;
                }
                String key = scene.entry().id() + "/" + emitter.get("object").getAsString() + "/" + emitter.get("particle").getAsString();
                double count = owed.getOrDefault(key, 0.0) + emitter.get("rate").getAsDouble() / 20;
                int whole = (int) Math.min(Math.floor(count), budget);
                owed.put(key, count - Math.floor(count));
                ParticleOptions options = options(emitter);
                if (options == null || whole <= 0) {
                    continue;
                }
                JsonArray places = emitter.getAsJsonArray("places"), normals = emitter.getAsJsonArray("normals");
                int points = places.size() / 3;
                double normalSpeed = emitter.get("normal").getAsDouble(), randomSpeed = emitter.get("random").getAsDouble();
                for (int i = 0; i < whole && points > 0; i++) {
                    int p = random.nextInt(points);
                    Vector3d at = toWorld.transformPosition(new Vector3d(places.get(p * 3).getAsDouble(), places.get(p * 3 + 1).getAsDouble(), places.get(p * 3 + 2).getAsDouble()));
                    Vector3d n = toWorld.transformDirection(new Vector3d(normals.get(p * 3).getAsDouble(), normals.get(p * 3 + 1).getAsDouble(), normals.get(p * 3 + 2).getAsDouble()));
                    n.normalize().mul(normalSpeed).add(random.nextGaussian() * randomSpeed, random.nextGaussian() * randomSpeed, random.nextGaussian() * randomSpeed);
                    mc.level.addParticle(options, at.x, at.y, at.z, n.x / 20, n.y / 20, n.z / 20);
                    made++;
                }
                budget -= whole;
            }
        }
    }

    private static final Map<String, ParticleOptions> known = new HashMap<>();

    private static ParticleOptions options(JsonObject emitter) {
        String id = emitter.get("particle").getAsString();
        if (id.equals("minecraft:dust")) {
            JsonArray c = emitter.getAsJsonArray("color");
            int rgb = (int) (Math.clamp(c.get(0).getAsDouble(), 0, 1) * 255) << 16 | (int) (Math.clamp(c.get(1).getAsDouble(), 0, 1) * 255) << 8
                    | (int) (Math.clamp(c.get(2).getAsDouble(), 0, 1) * 255);
            return new DustParticleOptions(rgb, (float) Math.clamp(emitter.get("size").getAsDouble() * 10, 0.1, 4));
        }
        return known.computeIfAbsent(id, key -> {
            Identifier location = Identifier.tryParse(key);
            var type = location == null ? null : BuiltInRegistries.PARTICLE_TYPE.getValue(location);
            return type instanceof SimpleParticleType simple ? simple : null;
        });
    }
}
