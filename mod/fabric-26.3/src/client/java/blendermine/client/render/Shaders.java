package blendermine.client.render;

import blendermine.BlenderMine;
import java.lang.reflect.Method;
import net.fabricmc.loader.api.FabricLoader;

/**
 * The shader packs of Iris replace the same rendering as Blender does: they wait while Blender draws. Through the public
 * interface of Iris, by name, since the mod does without it.
 */
public final class Shaders {
    private static final boolean IRIS = FabricLoader.getInstance().isModLoaded("iris");
    private static boolean paused;

    private Shaders() {}

    /** A shader pack of Iris draws the game. */
    public static boolean active() {
        return IRIS && Boolean.TRUE.equals(call(false, "areShadersEnabled"));
    }

    static void pause() {
        if (!paused && active()) {
            call(true, "setShadersEnabledAndApply", false);
            paused = true;
        }
    }

    static void resume() {
        if (paused) {
            call(true, "setShadersEnabledAndApply", true);
            paused = false;
        }
    }

    private static Object call(boolean loud, String name, Object... arguments) {
        try {
            Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object config = type.getMethod("getConfig").invoke(type.getMethod("getInstance").invoke(null));
            for (Method method : Class.forName("net.irisshaders.iris.api.v0.IrisApiConfig").getMethods()) {
                if (method.getName().equals(name)) {
                    return method.invoke(config, arguments);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (loud) {
                BlenderMine.LOG.warn("The shaders of Iris cannot be switched", e);
            }
        }
        return null;
    }
}
