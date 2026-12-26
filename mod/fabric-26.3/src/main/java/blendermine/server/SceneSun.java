package blendermine.server;

import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import blendermine.core.world.SunTime;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;

/**
 * A Sun lamp of Blender set to "Gives its time to the game": while a player is near the scene, the sun of the dimension is
 * where the lamp points, also along its animation. Further away, the day goes on as usual.
 */
public final class SceneSun {
    /** How near a player must be, in blocks. */
    private static final double NEAR = 160;

    private SceneSun() {}

    static void tick(MinecraftServer server, SceneServer scenes) {
        if (server.getTickCount() % 5 != 0) {
            return;
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (level.players().isEmpty() || level.dimensionType().defaultClock().isEmpty()) {
                continue;
            }
            String dimension = level.dimension().identifier().toString();
            SceneEntry[] best = {null};
            Message[] sun = {null};
            double[] nearest = {NEAR};
            double[] frame = {0};
            scenes.extras("sun", (entry, model) -> {
                if (!entry.shownIn(dimension)) {
                    return;
                }
                for (ServerPlayer player : level.players()) {
                    double distance = entry.distanceTo(player.getX(), player.getY(), player.getZ());
                    if (distance < nearest[0]) {
                        nearest[0] = distance;
                        best[0] = entry;
                        sun[0] = model.extra("sun");
                    }
                }
            });
            if (best[0] == null) {
                continue;
            }
            float fps = sun[0].number("fps", 24);
            int count = sun[0].json.getAsJsonArray("directions").size();
            if (best[0].playing() && count > 1) {
                frame[0] = level.getGameTime() / 20.0 * fps % count;
            }
            long wanted = SunTime.of(sun[0], best[0], frame[0]);
            if (wanted < 0) {
                continue;
            }
            Holder<WorldClock> clock = level.dimensionType().defaultClock().get();
            ServerClockManager clocks = server.clockManager();
            long total = clocks.getInstance(clock).totalTicks();
            long now = Math.floorMod(total, 24000L);
            if (Math.abs(now - wanted) > 2 && Math.abs(now - wanted) < 23998) {
                clocks.setTotalTicks(clock, total - now + wanted);
            }
        }
    }
}
