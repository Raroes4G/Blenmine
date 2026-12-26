package blendermine.client.render;

import blendermine.BlenderMine;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * What the shiny objects of Blender mirror: the world around a few of them, seen in six directions, one picture at a time
 * ({@link Views} draws it, with the shader pack if there is one), then unfolded in one image for all roughnesses
 * ({@code probe_map.fsh}). The nearest and shiniest objects have their own; the others use the one that is nearest to them.
 * Creatures and players are not in it: they would be seen where they were a second ago. {@link Crowd} adds them, live.
 */
final class Probes {
    static final Probes INSTANCE = new Probes();

    static final int WIDTH = 512, HEIGHT = 896;
    private static final int FACE = 256, MOST = 4;
    /** Beyond, in blocks, an object has none; and it does not use one that is farther than this from it. */
    private static final double NEAR = 40, SHARED = 14;
    /** An object larger than this is seen from the eyes instead of from its middle: a floor, a house. */
    private static final float LARGE = 5;

    private static final BindGroupLayout FACES = layout();
    private static final RenderPipeline KEEP = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/probe_face"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1).withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/probe_face"))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withColorTargetState(ColorTargetState.DEFAULT).build();
    private static final RenderPipeline UNFOLD = unfold("probe_map").build(), SHARP = unfold("probe_sharp").withShaderDefine("SHARP").build();

    private static RenderPipeline.Builder unfold(String name) {
        return RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/" + name))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(FACES)
                .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/probe_map")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withColorTargetState(ColorTargetState.DEFAULT);
    }

    private static BindGroupLayout layout() {
        BindGroupLayout.Builder builder = BindGroupLayout.builder();
        for (int i = 0; i < 6; i++) {
            builder.withUniform("Face" + i, UniformType.COMBINED_IMAGE_SAMPLER);
        }
        return builder.build();
    }

    /** East, west, up, down, south, north: as in {@code probe_map.fsh}. */
    private static final Vector3f[] AHEAD = {new Vector3f(1, 0, 0), new Vector3f(-1, 0, 0), new Vector3f(0, 1, 0), new Vector3f(0, -1, 0), new Vector3f(0, 0, 1), new Vector3f(0, 0, -1)};

    static final class Probe {
        /** The object it is in the middle of; or null for the eyes. */
        String key;
        /** Where it is now, and where its map was seen from. */
        double x, y, z, seenX, seenY, seenZ;
        private double takenX, takenY, takenZ;
        /** Where the sun was. */
        private float takenSun, seenSun;
        private float weight;
        private long wanted, taken;
        private int next;
        private final TextureTarget[] faces = new TextureTarget[6];
        private TextureTarget map;
        private boolean ready, packed;
        /** Of a round mirror: larger, and never late. */
        private boolean fine;
        /** What the creatures drawn for it are known by. */
        final int number = count++ % 1000;

        float weight() {
            return weight;
        }

        boolean fine() {
            return fine;
        }

        GpuTextureView view() {
            return map.getColorTextureView();
        }

        private boolean moved() {
            if (Math.abs(Math.sin(Math.toRadians((sun - seenSun) / 2))) > 0.03) {
                return true; // the light of the world is another one
            }
            double far = Math.abs(x - takenX) + Math.abs(y - takenY) + Math.abs(z - takenZ);
            return far > (key == null ? 3 : 0.4);
        }

        private void close() {
            for (TextureTarget face : faces) {
                if (face != null) {
                    face.destroyBuffers();
                }
            }
            if (map != null) {
                map.destroyBuffers();
            }
        }
    }

    private record Wish(String key, double x, double y, double z, float weight, boolean fine) {}

    private final List<Probe> probes = new ArrayList<>();
    /** Of the last frame: something may still be drawn with them. */
    private final List<Probe> gone = new ArrayList<>();
    private final List<Wish> wishes = new ArrayList<>();
    private static float sun;
    private static int count;
    private Probe drawing;
    private long frame, last;
    /** Pictures taken, and none any more: for the tests. */
    int made;
    static boolean off;

    private Probes() {}

    /** The world is being drawn for one of them. */
    static boolean busy() {
        return INSTANCE.drawing != null;
    }

    void begin() {
        if (drawing == null && Views.now() == null) {
            frame++;
            gone.forEach(Probe::close);
            gone.clear();
            wishes.clear();
        }
    }

    /** An object in sight that mirrors. */
    void want(String key, double x, double y, double z, float radius, float mirrors, double distance, Vec3 eyes, boolean fine) {
        if (Views.now() != null || mirrors < 0.12F || distance > NEAR + radius) {
            return;
        }
        float weight = (float) (mirrors * Math.min(radius, LARGE) / (Math.max(0, distance - radius) + 2)) * (fine ? 2 : 1);
        wishes.add(radius > LARGE && !fine ? new Wish(null, eyes.x, eyes.y, eyes.z, weight, false) : new Wish(key, x, y, z, weight, fine));
    }

    /** Which objects have theirs, once all of them are listed. */
    void choose() {
        if (Views.now() != null) {
            return;
        }
        wishes.sort(Comparator.comparingDouble(wish -> -wish.weight));
        for (Probe probe : probes) {
            probe.weight = 0;
        }
        for (Wish wish : wishes) {
            Probe own = null;
            for (Probe probe : probes) {
                own = java.util.Objects.equals(probe.key, wish.key) ? probe : own;
            }
            if (own == null) {
                boolean shared = false;
                for (Probe probe : wish.fine ? List.<Probe>of() : probes) { // two small things side by side see the same world
                    shared |= probe.key != null && probe.weight > 0 && square(probe.x - wish.x, probe.y - wish.y, probe.z - wish.z) < 0.8 * 0.8;
                }
                if (shared) {
                    continue;
                }
                if (probes.size() >= MOST) {
                    Probe least = probes.stream().min(Comparator.comparingDouble(probe -> probe.weight + (frame - probe.wanted < 120 ? 0.02 : 0))).orElseThrow();
                    if (least.weight > 0 && least.weight * 2 > wish.weight || frame - least.wanted < 60 && least.weight * 1.5 > wish.weight) {
                        continue;
                    }
                    gone.add(least);
                    probes.remove(least);
                }
                own = new Probe();
                own.key = wish.key;
                probes.add(own);
            }
            if (own.weight == 0) {
                own.weight = wish.weight;
                own.wanted = frame;
                own.fine = wish.fine;
                own.x = wish.x;
                own.y = wish.y;
                own.z = wish.z;
            }
        }
    }

    private static double square(double x, double y, double z) {
        return x * x + y * y + z * z;
    }

    /** The one that this object mirrors, or null. */
    Probe of(String key, double x, double y, double z, float radius) {
        Probe best = null;
        double least = (SHARED + radius) * (SHARED + radius);
        for (Probe probe : probes) {
            if (!probe.ready || probe == drawing) {
                continue;
            }
            if (key.equals(probe.key)) {
                return probe;
            }
            double away = square(probe.seenX - x, probe.seenY - y, probe.seenZ - z);
            if (away < least) {
                least = away;
                best = probe;
            }
        }
        return best;
    }

    /** Those that something in sight uses. */
    List<Probe> shown() {
        return probes.stream().filter(probe -> probe.ready && probe.wanted >= frame - 1).toList();
    }

    /** An object does not see itself in what it mirrors. */
    boolean hides(String key) {
        return drawing != null && key.equals(drawing.key);
    }

    // ---------------------------------------------------------------- their pictures

    /** The next picture to take: null if none is due. */
    Views.Eye next(long time) {
        if (off) {
            return null;
        }
        sun = Minecraft.getInstance().gameRenderer.mainCamera().attributeProbe().getValue(EnvironmentAttributes.SUN_ANGLE, 1);
        boolean pack = Shaders.active();
        Probe best = null;
        double most = 0;
        for (Probe probe : probes) {
            if (probe.wanted < frame - 2) {
                continue;
            }
            if (probe.packed != pack) { // another way to draw the world
                probe.packed = pack;
                probe.next = 0;
                probe.ready = false;
            }
            double late = !probe.ready ? 1000 + probe.weight : probe.fine ? (time - probe.taken) / 1e9 * (20 + 4 * probe.weight) : (time - probe.taken) / 1e9 * (1 + 4 * probe.weight) * (probe.moved() ? 4 : 1);
            if (late > most) {
                most = late;
                best = probe;
            }
        }
        // the first time, one with each frame; then calmly: the game has its own picture to draw
        double pause = best == null ? 0 : !best.ready ? 0 : best.fine ? pack ? 0.05 : 0.02 : best.moved() ? 0.06 : pack ? 0.35 : 0.12;
        if (best == null || (time - last) / 1e9 < pause) {
            return null;
        }
        last = time;
        best.taken = time;
        if (best.next == 0 || best.fine && best.ready) { // what a round mirror shows is put together after each side
            best.takenSun = sun;
            best.takenX = best.x;
            best.takenY = best.y;
            best.takenZ = best.z;
        }
        drawing = best;
        Vector3f ahead = AHEAD[best.next], up = Math.abs(ahead.y) > 0.5F ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0), right = new Vector3f(ahead).cross(up);
        Quaternionf rotation = new Quaternionf().setFromNormalized(new Matrix3f(right, up, new Vector3f(ahead).negate()));
        float wide = pack ? Views.ASPECT : 1, near = 0.05F;
        return Views.eye(new Vec3(best.takenX, best.takenY, best.takenZ), rotation, -near * wide, near * wide, -near, near, near, near);
    }

    static int size() {
        return INSTANCE.drawing != null && INSTANCE.drawing.fine ? FACE * 2 : FACE;
    }

    /** The world has been drawn there: outside of any pass. */
    void taken(RenderTarget from, Views.Eye eye) {
        Probe probe = drawing;
        int i = probe.next;
        int size = size();
        if (probe.faces[i] == null || probe.faces[i].width != size) {
            if (probe.faces[i] != null) {
                probe.faces[i].destroyBuffers();
            }
            probe.faces[i] = new TextureTarget("Blenmine reflections, side", size, size, GpuFormat.RGBA8_UNORM, null);
        }
        Matrix4f p = eye.projection();
        GpuBufferSlice how = RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(), new Vector4f(probe.packed ? 1 / Views.ASPECT : 1, p.m22(), p.m32(),
                RenderSystem.getDevice().getDeviceInfo().isZZeroToOne() ? 1 : 0));
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR), nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Reflections, one side", probe.faces[i].getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(KEEP));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", how);
            pass.setUniform("Sampler0", from.getColorTextureView(), linear);
            pass.setUniform("Sampler1", from.getDepthTextureView(), nearest);
            pass.draw(3, 1, 0, 0);
        }
        made++;
        probe.next = (i + 1) % 6;
        boolean again = probe.fine && probe.ready && probe.map.width == WIDTH * 2, whole = probe.next == 0;
        if (!whole && !again) {
            return;
        }
        int scale = probe.fine ? 2 : 1;
        if (probe.map == null || probe.map.width != WIDTH * scale) {
            if (probe.map != null) {
                probe.map.destroyBuffers();
            }
            probe.map = new TextureTarget("Blenmine reflections", WIDTH * scale, HEIGHT * scale, GpuFormat.RGBA8_UNORM, null);
        }
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Reflections, unfolded", probe.map.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(whole ? UNFOLD : SHARP)); // the blurred ones take longer, and change less
            RenderSystem.bindDefaultUniforms(pass);
            for (int k = 0; k < 6; k++) {
                pass.setUniform("Face" + k, probe.faces[k].getColorTextureView(), linear);
            }
            pass.draw(3, 1, 0, 0);
        }
        probe.seenSun = probe.takenSun;
        probe.seenX = probe.takenX;
        probe.seenY = probe.takenY;
        probe.seenZ = probe.takenZ;
        probe.ready = true;
    }

    void done() {
        drawing = null;
    }

    boolean any() {
        return !probes.isEmpty();
    }

    int ready() {
        return (int) probes.stream().filter(probe -> probe.ready).count();
    }

    void clear() {
        gone.addAll(probes);
        probes.clear();
        wishes.clear();
        drawing = null;
    }
}
