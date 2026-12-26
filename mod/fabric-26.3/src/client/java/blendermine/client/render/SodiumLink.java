package blendermine.client.render;

import blendermine.BlenderMine;
import java.lang.reflect.Method;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ClientLevel;

/** With Sodium, a chunk is drawn once it is told that its light has come. The game tells it for its own world: {@link Realm} for the others. */
final class SodiumLink {
    private static boolean there = FabricLoader.getInstance().isModLoaded("sodium");
    private static Method tracker, added;

    private SodiumLink() {}

    static void lit(ClientLevel level, int x, int z) {
        if (!there) {
            return;
        }
        try {
            if (added == null) {
                Class<?> holder = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTrackerHolder");
                tracker = holder.getMethod("get", ClientLevel.class);
                added = tracker.getReturnType().getMethod("onChunkStatusAdded", int.class, int.class, int.class);
            }
            added.invoke(tracker.invoke(null, level), x, z, 2);
        } catch (ReflectiveOperationException | LinkageError e) {
            BlenderMine.LOG.warn("This version of Sodium does not show what is behind a portal to another place", e);
            there = false;
        }
    }
}
