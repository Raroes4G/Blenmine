package blendermine.client.render;

import blendermine.BlenderMine;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.joml.Matrix4f;

/**
 * What the public interface of Iris (v0) offers: own pipelines drawn by the programs of the shader pack, as entities
 * are, and a moment to draw into its shadows. By name, since the mod does without Iris.
 */
final class IrisLink {
    /** Called in the shadow pass: the view and projection of the sun, and the camera. */
    interface ShadowDrawer {
        void draw(Matrix4f modelView, Matrix4f projection, double x, double y, double z);
    }

    private static final boolean IRIS = FabricLoader.getInstance().isModLoaded("iris");
    private static Object api;
    private static VertexFormat entity;
    private static boolean tried, failed;

    private IrisLink() {}

    /** The vertices of entities as Iris extends them; null without Iris, or if it changed. */
    static VertexFormat entityFormat() {
        init();
        return entity;
    }

    static boolean available() {
        init();
        return !failed && entity != null;
    }

    private static void init() {
        if (tried) {
            return;
        }
        tried = true;
        if (!IRIS) {
            failed = true;
            return;
        }
        try {
            Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            api = type.getMethod("getInstance").invoke(null);
            entity = (VertexFormat) Class.forName("net.irisshaders.iris.vertices.IrisVertexFormats").getField("ENTITY").get(null);
            for (String name : new String[] {"Position", "Color", "UV0", "UV1", "UV2", "Normal", "iris_Entity", "mc_midTexCoord", "at_tangent"}) {
                if (entity.getElement(name) == null) {
                    throw new IllegalStateException("no " + name + " in the vertices of Iris");
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("Blender objects cannot use the shader pack of Iris: they are drawn after it", e);
            failed = true;
        }
    }

    /** @param program a value of IrisProgram, such as ENTITIES; shadow, of IrisShadowProgram */
    static void assign(RenderPipeline pipeline, String program, String shadow) {
        if (!available()) {
            return;
        }
        try {
            Class<?> main = Class.forName("net.irisshaders.iris.api.v0.IrisProgram"), cast = Class.forName("net.irisshaders.iris.api.v0.IrisShadowProgram");
            Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            type.getMethod("assignPipeline", RenderPipeline.class, main).invoke(api, pipeline, enumValue(main, program));
            type.getMethod("assignPipelineShadow", RenderPipeline.class, cast).invoke(api, pipeline, enumValue(cast, shadow));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("Blender objects cannot use the shader pack of Iris", e);
            failed = true;
        }
    }

    static void onShadows(ShadowDrawer drawer) {
        if (!available()) {
            return;
        }
        try {
            Class<?> callback = Class.forName("net.irisshaders.iris.api.v0.IrisShadowRenderCallback");
            Object proxy = Proxy.newProxyInstance(IrisLink.class.getClassLoader(), new Class<?>[] {callback}, (self, method, args) -> {
                switch (method.getName()) {
                    case "renderShadow" -> {
                        try {
                            drawer.draw((Matrix4f) args[0], (Matrix4f) args[1], (double) args[2], (double) args[3], (double) args[4]);
                        } catch (RuntimeException e) {
                            BlenderMine.LOG.error("Blender objects cannot be drawn in the shadows", e);
                        }
                        return null;
                    }
                    case "hashCode" -> {
                        return System.identityHashCode(self);
                    }
                    case "equals" -> {
                        return self == args[0];
                    }
                    case "toString" -> {
                        return "Blenmine shadows";
                    }
                    default -> {
                        return null;
                    }
                }
            });
            Class.forName("net.irisshaders.iris.api.v0.IrisApi").getMethod("registerShadowRenderCallback", callback).invoke(api, proxy);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("Blender objects cannot cast shadows in the shader pack of Iris", e);
        }
    }

    /**
     * Iris looks for the normals and the surface (LabPBR) that go with an image when it is bound: ours come from the material
     * of Blender. Not in the public interface of Iris: without it, objects have no metal, as before.
     *
     * @param make called with our texture and where to put the others: normals, then surface
     */
    static void surfaces(Class<? extends AbstractTexture> type, java.util.function.BiConsumer<Object, java.util.function.BiConsumer<AbstractTexture, AbstractTexture>> make) {
        if (!available()) {
            return;
        }
        try {
            Class<?> loader = Class.forName("net.irisshaders.iris.pbr.loader.PBRTextureLoader"), consumer = Class.forName("net.irisshaders.iris.pbr.loader.PBRTextureLoader$PBRTextureConsumer"),
                    registry = Class.forName("net.irisshaders.iris.pbr.loader.PBRTextureLoaderRegistry"), manager = Class.forName("net.irisshaders.iris.pbr.texture.PBRTextureManager");
            Method normals = consumer.getMethod("acceptNormalTexture", AbstractTexture.class), surface = consumer.getMethod("acceptSpecularTexture", AbstractTexture.class);
            Object proxy = Proxy.newProxyInstance(IrisLink.class.getClassLoader(), new Class<?>[] {loader}, (self, method, args) -> {
                switch (method.getName()) {
                    case "load" -> make.accept(args[0], (n, s) -> {
                        try {
                            normals.invoke(args[2], n);
                            surface.invoke(args[2], s);
                        } catch (ReflectiveOperationException e) {
                            BlenderMine.LOG.warn("The surface of a material cannot be given to Iris", e);
                        }
                    });
                    case "hashCode" -> {
                        return System.identityHashCode(self);
                    }
                    case "equals" -> {
                        return self == args[0];
                    }
                    case "toString" -> {
                        return "Blenmine surfaces";
                    }
                    default -> {
                    }
                }
                return null;
            });
            registry.getMethod("register", Class.class, loader).invoke(registry.getField("INSTANCE").get(null), type, proxy);
            forget = manager.getMethod("onDeleteTexture", GpuTexture.class);
            holders = manager.getField("INSTANCE").get(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("Metal and roughness cannot be given to the shader pack of Iris", e);
        }
    }

    private static Method forget;
    private static Object holders;

    /** Metal and roughness go to the shader packs. */
    static boolean surfaced() {
        return holders != null;
    }

    /** The surface of this one has changed: Iris asks for it again. */
    static void forget(GpuTexture texture) {
        try {
            if (holders != null) {
                forget.invoke(holders, texture);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            BlenderMine.LOG.warn("The surface of a material cannot be changed for Iris", e);
            holders = null;
        }
    }

    /** The shader pack once more, for mirrors and screens: what it remembers from picture to picture is theirs, and not the player's. */
    private static final java.util.Map<Object, Object[]> seconds = new java.util.HashMap<>(); // dimension -> that of the player, and ours
    private static boolean noSecond;
    /** This goes behind the public interface of Iris: only with the versions it was tried with. */
    private static final boolean KNOWN = IRIS && FabricLoader.getInstance().getModContainer("iris").orElseThrow().getMetadata().getVersion().getFriendlyString().startsWith("1.12.");

    private static java.lang.reflect.Field field(Class<?> type, String name) throws NoSuchFieldException {
        java.lang.reflect.Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /**
     * From here on the pack draws a mirror or a screen, in the main target of this moment: always the same one, since the pack keeps
     * its depth. The first time takes as long as loading the pack.
     *
     * @return what to run when it is done, or null if this Iris is not the one we know: then the pack has to draw as for the player
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Runnable aside() {
        if (noSecond || !available() || !KNOWN) {
            return null;
        }
        try {
            Class<?> iris = Class.forName("net.irisshaders.iris.Iris");
            Object manager = iris.getMethod("getPipelineManager").invoke(null), dimension = iris.getMethod("getCurrentDimension").invoke(null);
            java.util.Map all = (java.util.Map) field(manager.getClass(), "pipelinesPerDimension").get(manager);
            java.lang.reflect.Field current = field(manager.getClass(), "pipeline");
            Object main = all.get(dimension), was = current.get(manager);
            if (main == null || !main.getClass().getSimpleName().equals("IrisRenderingPipeline")) {
                return null;
            }
            Object[] pair = seconds.computeIfAbsent(dimension, one -> new Object[2]); // a portal may show another dimension in the same frame
            if (main != pair[0]) { // another pack, other settings
                Object old = pair[1];
                pair[0] = main;
                pair[1] = null;
                if (old != null) {
                    old.getClass().getMethod("destroy").invoke(old);
                }
                long begin = System.nanoTime();
                Object settings = field(Class.forName("net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings"), "INSTANCE").get(null);
                boolean reload = Boolean.TRUE.equals(settings.getClass().getMethod("isReloadRequired").invoke(settings));
                pair[1] = ((java.util.function.Function) field(manager.getClass(), "pipelineFactory").get(manager)).apply(dimension);
                if (!reload) {
                    settings.getClass().getMethod("clearReloadRequired").invoke(settings); // the same settings: the world is built already
                }
                BlenderMine.LOG.info("The shader pack is ready for mirrors and screens, in {} ms", (System.nanoTime() - begin) / 1_000_000);
            }
            all.put(dimension, pair[1]);
            current.set(manager, pair[1]);
            return () -> {
                all.put(dimension, main);
                try {
                    current.set(manager, was);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("Mirrors share the memory of the shader pack: the picture may be less smooth while one is in sight", e);
            noSecond = true;
            return null;
        }
    }

    static boolean shadowPass() {
        if (!available()) {
            return false;
        }
        try {
            Method method = api.getClass().getMethod("isRenderingShadowPass");
            method.setAccessible(true);
            return Boolean.TRUE.equals(method.invoke(api));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(Class<?> type, String name) {
        return Enum.valueOf((Class) type, name);
    }
}
