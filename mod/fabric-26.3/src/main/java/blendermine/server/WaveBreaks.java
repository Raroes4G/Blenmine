package blendermine.server;

import blendermine.core.physics.Physical;
import blendermine.core.water.Water.Key;
import blendermine.core.water.WaterState;
import blendermine.core.world.SceneServer;
import blendermine.water.Waters;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * High waves break the objects of Blender that can be: one of glass as they break the glass of the world, one of wood as its wood, one
 * of stone only by the highest. When the timeline of the water starts again, they are whole again, as the blocks are.
 */
final class WaveBreaks {
    /** Scene and object -> where the story of its water was, in seconds. */
    private static final Map<String, Double> broken = new HashMap<>();

    private WaveBreaks() {}

    static void clear() {
        broken.clear();
    }

    /** How high a wave has to be for an object of this strength (1 glass, 3 wood, 10 stone), in blocks. */
    static double need(double strength) {
        return 3 + strength * 1.7;
    }

    static void tick(MinecraftServer server, SceneServer scenes) {
        if (server.getTickCount() % 5 != 0) {
            return;
        }
        scenes.extras("breakable", (entry, model) -> {
            Physical physical = model.physical();
            ServerLevel level = null;
            for (ServerLevel one : server.getAllLevels()) {
                level = entry.shownIn(one.dimension().identifier().toString()) ? one : level;
            }
            if (physical == null || level == null || Waters.states(level).stream().noneMatch(state -> state.story != null)) {
                return;
            }
            for (Physical.Breakable one : physical.breakables().values()) {
                String key = entry.id() + "|" + one.name();
                Double since = broken.get(key);
                if (since != null) {
                    WaterState state = Waters.at(level, entry.x(), entry.z());
                    if (!scenes.physics().broken(entry.id()).contains(one.name())) {
                        broken.remove(key);
                    } else if (state == null || state.story == null || state.clock < since - 0.25) {
                        broken.remove(key);
                        scenes.physics().mend(entry.id(), one.name());
                    }
                    continue;
                }
                double[] box = scenes.physics().whole(entry.id(), one.name());
                if (box == null) {
                    continue;
                }
                double x = (box[0] + box[3]) / 2, z = (box[2] + box[5]) / 2;
                WaterState state = Waters.at(level, x, z);
                if (state == null || state.get(Key.WAVE_HEIGHT) * state.get(Key.BREAK) < need(one.strength())) {
                    continue;
                }
                Waters.Surface surface = Waters.surface(level, x, box[1] + 0.2, z);
                if (surface != null && surface.y() - box[1] > Math.max(0.4, (box[4] - box[1]) * 0.25)
                        && state.get(Key.WAVE_HEIGHT) * state.get(Key.BREAK) * surface.open() >= need(one.strength()) && scenes.physics().smash(entry.id(), one.name(), null)) {
                    broken.put(key, state.clock);
                }
            }
        });
    }
}
