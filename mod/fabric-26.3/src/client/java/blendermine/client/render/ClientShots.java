package blendermine.client.render;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** Objects of scenes that fly (see {@code Shots} of the server): where one is depends only on when it left. */
public final class ClientShots {
    record Shot(String scene, String object, double[] way, double gravity, long since) {
        Vec3 at(double ticks) {
            double t = ticks / 20;
            return new Vec3(way[0] + way[3] * t, way[1] + way[4] * t - gravity * t * t / 2, way[2] + way[5] * t);
        }

        /** From the scene, in the axes of the game, to the world around the eyes: the middle of the object where it is now, its front ahead. */
        Matrix4f pose(double ticks, Vec3 eyes, SceneModel.Instance instance, float scale) {
            Vec3 at = at(ticks).subtract(eyes), speed = new Vec3(way[3], way[4] - gravity * ticks / 20, way[5]).normalize();
            float[] m = instance.matrix();
            return new Matrix4f().translation((float) at.x, (float) at.y, (float) at.z).rotateY((float) Math.atan2(speed.x, speed.z)).rotateX((float) -Math.asin(Math.clamp(speed.y, -1, 1)))
                    .scale(scale).translate(-m[3], -m[11], m[7]);
        }
    }

    private static final Map<Integer, Shot> shots = new LinkedHashMap<>();
    private static final Map<Integer, Integer> ends = new LinkedHashMap<>();
    /** Since the world was entered: for the tests. */
    public static int seen;

    private ClientShots() {}

    public static void receive(Message message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        if (message.type().equals("scene_shot")) {
            if (message.string("dimension").equals(mc.level.dimension().identifier().toString())) {
                double[] way = new double[6];
                for (int i = 0; i < 6; i++) {
                    way[i] = message.json.getAsJsonArray("way").get(i).getAsDouble();
                }
                shots.put(message.integer("n"), new Shot(message.string("id"), message.string("object"), way, message.real("gravity"), mc.level.getGameTime()));
            }
        } else if (shots.containsKey(message.integer("n"))) {
            ends.put(message.integer("n"), message.integer("ticks"));
        }
    }

    interface Draw {
        void draw(Shot shot, double ticks, int nth);
    }

    static void each(float partial, Draw draw) {
        long now = Minecraft.getInstance().level.getGameTime();
        shots.entrySet().removeIf(e -> {
            Integer end = ends.get(e.getKey());
            boolean gone = now - e.getValue().since() >= (end == null ? 220 : end);
            if (gone) {
                ends.remove(e.getKey());
            }
            return gone;
        });
        int nth = 0;
        for (Shot shot : shots.values()) {
            draw.draw(shot, Math.max(0, now - shot.since() + partial), ++nth);
            seen++;
        }
    }

    public static void clear() {
        shots.clear();
        ends.clear();
        seen = 0;
    }
}
