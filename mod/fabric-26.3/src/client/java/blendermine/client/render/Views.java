package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.client.Cutscenes;
import blendermine.client.mixin.CloudRendererAccessor;
import blendermine.client.mixin.FogRendererAccessor;
import blendermine.client.mixin.GameRendererAccessor;
import blendermine.client.mixin.LevelExtractorAccessor;
import blendermine.client.mixin.SkyRendererAccessor;
import blendermine.client.screen.BlenderScreen;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

/**
 * Mirrors, and screens that show what a camera of Blender sees: the world is drawn once more, from there, into a small
 * picture that their material shows (extra "views", see {@code views.py}). One picture a frame at most, each in its turn.
 *
 * <p>A mirror is seen from the other side of itself: the eyes, mirrored, look through it as through a window. What is between
 * is not drawn, since the near plane is the mirror itself.
 */
public final class Views {
    public static final Views INSTANCE = new Views();

    /** Blocks from which a mirror or a screen is still kept alive; how many at once; how far one sees in them. */
    private static final double NEAR = 48;
    private static final int MOST = 24, REACH = 6;
    private static final int PIXELS = 640 * 400;
    /** Of every picture with a shader pack: one that changes size forgets everything. */
    static final float ASPECT = 1.6F;
    /** Flat sides of an object that reflect: a ball has too many to be a mirror. */
    private static final int SIDES = 6;

    private static final RenderPipeline SHOW = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/view"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.FOG).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withVertexShader(BlenderMine.id("core/view")).withFragmentShader(BlenderMine.id("core/view")).withVertexBinding(0, SceneRenderer.FORMAT)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), true, 1, 256)) // it may hang on the very face of a wall
            .withColorTargetState(ColorTargetState.DEFAULT).build();
    private static final RenderPipeline COPY = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/view_copy"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/view_copy")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT).build();

    /** Pictures in pictures, made again in one frame before the one that shows them. */
    private static final int DEEPER = 3;

    /** Where the world is seen from, while it is drawn for one of them; and which world, if it is not the one of the player. */
    public record Eye(Cutscenes.Shot shot, Matrix4f projection, Matrix4f culling, Realm realm) {}

    /** What a material asks for; or an object that is a portal. */
    private record Asked(String material, boolean mirror, String camera, float[][] matrices, float fps, float fov, float aspect, float rate, int bounces, boolean portal) {
        /** One looks through it as through a window, whose sides are known. */
        boolean window() {
            return mirror || portal;
        }
    }

    private static final Asked PORTAL = new Asked("", false, "", new float[0][], 24, 50, 1.6F, 60, 2, true);

    /** The faces that show one picture. For a mirror: a corner of its rectangle, and its two sides, in the axes of the object. */
    private static final class Part implements AutoCloseable {
        GpuBuffer buffer;
        int count;
        Vector3f corner, across, up;

        @Override
        public void close() {
            buffer.close();
        }
    }

    private static final class Surface implements AutoCloseable {
        SceneModel.Mesh mesh;
        SceneModel.Range range;
        Asked asked;
        List<Part> parts = List.of();
        /** One for each part of a mirror, one alone for a screen. */
        Picture[] pictures = new Picture[0];

        @Override
        public void close() {
            parts.forEach(Part::close);
            for (Picture picture : pictures) {
                picture.close();
            }
        }
    }

    /** What one shows: drawn in one image while the other is seen, since a camera may see its own screen. */
    private static final class Picture implements AutoCloseable {
        TextureTarget seen, next;
        int width, height;
        long drawn, wanted = -1;
        boolean behind;
        // of the last time it was in sight
        Asked asked;
        SceneEntry entry;
        SceneModel model;
        Motion motion;
        double cx, cy, cz;
        final Vector3f across = new Vector3f(), up = new Vector3f();
        float distance;
        /** Of a portal. */
        Portals.Link link;
        /** How many others this one is seen in; those that are seen in it, and the pictures of the same thing one step before. */
        int depth;
        Picture seenIn;
        String id;
        final Map<String, Picture> inside = new HashMap<>();
        long turn;
        /** Shown in its place while it has nothing. */
        Picture lent;

        @Override
        public void close() {
            if (seen != null) {
                seen.destroyBuffers();
                next.destroyBuffers();
                seen = next = null;
            }
            inside.values().forEach(Picture::close);
            inside.clear();
        }
    }

    private record Draw(GpuBuffer buffer, int count, GpuBufferSlice transform, GpuTextureView image) {}

    private static Eye now;
    /** The one that is being made; or null. */
    private Picture making;

    private final Map<String, Surface> surfaces = new HashMap<>();
    private final List<Draw> draws = new ArrayList<>();
    private Message read;
    private Map<String, Asked> asked = Map.of();
    private long frame;
    private boolean failed;
    private ImageTexture dark;
    /** Where the pictures of {@link Probes} are drawn. */
    private Picture aside;
    /** Where a shader pack draws them. */
    private TextureTarget shaded;
    /** Pictures made: for the tests. */
    public int made;
    /** How long the last one took on the processor, in milliseconds. */
    public double cost;

    private Views() {}

    /** The world is being drawn for a mirror or a screen. */
    public static Eye now() {
        return now;
    }

    /** The world is being drawn for what objects mirror. */
    public static boolean around() {
        return Probes.busy();
    }

    // ---------------------------------------------------------------- what is to show

    private Asked asked(SceneModel model, String material) {
        Message message = model.extra("views");
        if (message == null) {
            return null;
        }
        if (message != read) {
            read = message;
            Map<String, Asked> found = new HashMap<>();
            for (JsonElement element : message.json.getAsJsonArray("views")) {
                JsonObject o = element.getAsJsonObject();
                List<float[]> matrices = new ArrayList<>();
                if (o.has("matrices")) {
                    for (JsonElement m : o.getAsJsonArray("matrices")) {
                        JsonArray values = m.getAsJsonArray();
                        float[] matrix = new float[16];
                        for (int i = 0; i < 16; i++) {
                            matrix[i] = values.get(i).getAsFloat();
                        }
                        matrices.add(matrix);
                    }
                }
                String name = o.get("material").getAsString();
                found.put(name, new Asked(name, o.get("kind").getAsString().equals("mirror"), o.has("camera") ? o.get("camera").getAsString() : "", matrices.toArray(float[][]::new),
                        o.has("fps") ? o.get("fps").getAsFloat() : 24, o.has("fov") ? o.get("fov").getAsFloat() : 50, o.has("aspect") ? o.get("aspect").getAsFloat() : 1.6F,
                        Math.clamp(o.get("rate").getAsFloat(), 1, 60), o.has("bounces") ? Math.clamp(o.get("bounces").getAsInt(), 1, 6) : 2, false));
            }
            asked = found;
        }
        int painted = material.indexOf('\u001f'); // see textures.py
        return asked.get(painted < 0 ? material : material.substring(0, painted));
    }

    /** What has too many sides. */
    private final java.util.Set<SceneModel.Range> round = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final Map<SceneModel.Material, SceneModel.Material> polished = new HashMap<>();

    /** A mirror that is not flat is a perfectly polished metal, in the colour of its material: null if this one is no mirror. */
    SceneModel.Material polished(SceneModel model, SceneModel.Material material) {
        Asked what = failed || material == null ? null : asked(model, material.id());
        if (what == null || !what.mirror) {
            return null;
        }
        if (polished.size() > 200) {
            polished.clear();
        }
        return polished.computeIfAbsent(material, m -> new SceneModel.Material(m.id(), m.color(), 1, 0, m.emission(), m.texture(), m.nearest(), m.cull(), false, "", m.finish(), List.of(), m.source()));
    }

    /** Every frame, before the scenes are listed. */
    void begin() {
        draws.clear();
        if (now == null) {
            frame++;
        }
    }

    /**
     * A part of an object in sight. True if it is a mirror or a screen: it is drawn here, and not as the rest.
     *
     * @param pose from the object to the world around the eyes, which are at {@code eyes}
     */
    boolean add(String key, SceneEntry entry, SceneModel model, Motion motion, String instance, SceneModel.Mesh mesh, SceneModel.Range range, SceneModel.Material material,
                Matrix4f pose, Matrix4f view, Vec3 eyes, float distance, boolean mirrored, Portals.Link link) {
        Asked what = failed || distance > NEAR * 2 || mirrored ? null : link != null ? PORTAL : material == null ? null : asked(model, material.id());
        if (what == null || !what.window() && what.matrices.length == 0) {
            return false;
        }
        if (round.contains(range) || now != null && making == null && what.mirror) {
            return false; // seen in a round mirror, a flat one is a metal like the others
        }
        String id = key + "|" + instance + "|" + range.material();
        Surface surface = surfaces.get(id);
        if (surface == null || surface.mesh != mesh || surface.range != range || !surface.asked.equals(what)) {
            if (surface == null && surfaces.size() >= MOST) {
                return false;
            }
            if (surface != null) {
                surface.close();
            }
            surface = build(mesh, range, what);
            surfaces.put(id, surface);
        }
        if (surface.parts.isEmpty()) {
            surfaces.remove(id);
            round.add(range);
            return false; // round: it is a metal that mirrors (see polished)
        }
        if (dark == null) {
            dark = new ImageTexture();
            dark.update(1, 1, ByteBuffer.wrap(new byte[] {8, 8, 10, -1}));
        }
        float[] color = material == null ? new float[] {1, 1, 1, 1} : material.color();
        for (int i = 0; i < surface.parts.size(); i++) {
            Part part = surface.parts.get(i);
            Picture picture = surface.pictures[what.window() ? i : 0];
            if (picture.id == null) {
                picture.id = id + "#" + i;
            }
            boolean own = now == null;
            if (now != null && making != null && what.window()) { // a mirror in a mirror is seen from the eyes of that one
                Picture known = null;
                for (Picture one = making; one != null; one = one.seenIn) {
                    known = known == null && picture.id.equals(one.id) ? one : known;
                }
                if (making.depth + 1 < Math.max(what.bounces, making.asked.bounces)) {
                    Picture in = making, top = picture;
                    picture = making.inside.computeIfAbsent(picture.id, one -> {
                        Picture made = new Picture();
                        made.id = one;
                        made.depth = in.depth + 1;
                        made.seenIn = in;
                        return made;
                    });
                    own = true;
                    if (picture.seen == null && top.seen != null) { // until it has its own
                        picture.lent = top;
                    }
                } else if (known != null) {
                    picture = known; // as it was a moment ago: it goes on for ever
                }
            }
            if (own) {
                picture.asked = what;
                picture.entry = entry;
                picture.model = model;
                picture.motion = motion;
                picture.distance = distance;
                picture.behind = false;
                picture.link = link;
                if (what.window()) {
                    Vector3f corner = pose.transformPosition(new Vector3f(part.corner));
                    picture.cx = eyes.x + corner.x;
                    picture.cy = eyes.y + corner.y;
                    picture.cz = eyes.z + corner.z;
                    pose.transformDirection(part.across, picture.across);
                    pose.transformDirection(part.up, picture.up);
                    picture.behind = facing(picture, eyes) < (what.portal ? 0.0005 : 0.02);
                }
                picture.wanted = distance < NEAR && !picture.behind ? now == null ? frame : making.turn : -1;
            }
            if (what.portal && picture.behind) {
                continue; // the other side shows it, or nothing does
            }
            TextureTarget shown = picture.seen != null ? picture.seen : picture.lent != null ? picture.lent.seen : null;
            GpuTextureView image = shown == null || picture.behind ? dark.view() : shown.getColorTextureView();
            // a mirror takes the colour of its material; a screen gives its own light
            Vector4f tint = what.portal && shown == null ? new Vector4f(1.6F, 1.8F, 3, 1) : what.mirror ? new Vector4f(color[0], color[1], color[2], 1).mul(0.97F) : new Vector4f(1);
            draws.add(new Draw(part.buffer, part.count, RenderSystem.getDynamicUniforms().writeTransform(view, tint, new Vector3f(), new Matrix4f(pose)), image));
        }
        return true;
    }

    /** How far a place is in front of a mirror, or of a portal: the sides of these are not as seen from the same side. */
    private static double facing(Picture p, Vec3 at) {
        Vector3f n = new Vector3f(p.up).cross(p.across).normalize(p.asked != null && p.asked.portal ? -1 : 1);
        return (at.x - p.cx) * n.x + (at.y - p.cy) * n.y + (at.z - p.cz) * n.z;
    }

    private static Surface build(SceneModel.Mesh mesh, SceneModel.Range range, Asked what) {
        Surface surface = new Surface();
        surface.mesh = mesh;
        surface.range = range;
        surface.asked = what;
        ByteBuffer data = mesh.data();
        if (!what.window()) {
            List<Integer> all = new ArrayList<>();
            for (int i = range.first(); i + 2 < range.first() + range.count(); i += 3) {
                all.add(i);
            }
            surface.parts = List.of(part(data, all, null, false));
            surface.pictures = new Picture[] {new Picture()};
            return surface;
        }
        // the triangles of each plane
        List<Vector3f> normals = new ArrayList<>();
        List<Float> offsets = new ArrayList<>(), areas = new ArrayList<>();
        List<List<Integer>> sides = new ArrayList<>();
        for (int i = range.first(); i + 2 < range.first() + range.count(); i += 3) {
            Vector3f a = at(data, i), b = at(data, i + 1), c = at(data, i + 2), n = new Vector3f(b).sub(a).cross(new Vector3f(c).sub(a));
            float area = n.length() / 2;
            if (!(area > 1e-9F)) {
                continue;
            }
            n.normalize();
            float offset = n.dot(a);
            int same = -1;
            for (int s = 0; s < normals.size() && same < 0; s++) {
                same = normals.get(s).dot(n) > 0.9995F && Math.abs(offsets.get(s) - offset) < 0.01F ? s : -1;
            }
            if (same < 0) {
                if (normals.size() == 64) {
                    return surface;
                }
                normals.add(n);
                offsets.add(offset);
                areas.add(0F);
                sides.add(new ArrayList<>());
                same = normals.size() - 1;
            }
            sides.get(same).add(i);
            areas.set(same, areas.get(same) + area);
        }
        if (normals.size() > 3 * SIDES && !what.portal) {
            return surface; // a round thing
        }
        float largest = areas.stream().max(Float::compare).orElse(0F);
        List<Part> parts = new ArrayList<>();
        for (int s = 0; s < normals.size(); s++) {
            if (!what.portal) {
                parts.add(part(data, sides.get(s), normals.get(s), false));
            } else if (areas.get(s) > largest * 0.9F && parts.size() < 2) { // one goes through it both ways: a plane has one side only
                parts.add(part(data, sides.get(s), normals.get(s), true));
                boolean thin = true;
                for (int o = 0; o < normals.size(); o++) {
                    thin &= areas.get(o) < largest * 0.9F || normals.get(o).dot(normals.get(s)) > -0.99F;
                }
                if (thin) {
                    parts.add(part(data, sides.get(s), new Vector3f(normals.get(s)).negate(), true));
                }
            }
        }
        surface.parts = parts;
        surface.pictures = new Picture[parts.size()];
        for (int i = 0; i < parts.size(); i++) {
            surface.pictures[i] = new Picture();
        }
        return surface;
    }

    private static Vector3f at(ByteBuffer data, int corner) {
        int o = corner * SceneModel.CORNER;
        return new Vector3f(data.getFloat(o), data.getFloat(o + 4), data.getFloat(o + 8));
    }

    /** @param normal of a mirror, whose UV become its place in its rectangle; or null to keep the UV of the mesh */
    private static Part part(ByteBuffer data, List<Integer> triangles, Vector3f normal, boolean portal) {
        Part part = new Part();
        part.count = triangles.size() * 3;
        Vector3f across = null, up = null;
        float lowA = 0, lowU = 0, highA = 1, highU = 1;
        if (normal != null) {
            up = Math.abs(normal.z) < 0.9F ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0); // Blender's axes
            up.sub(new Vector3f(normal).mul(normal.dot(up))).normalize();
            across = new Vector3f(up).cross(new Vector3f(normal).mul(portal ? 1 : -1)); // of a mirror, as seen from behind, looking out
            lowA = lowU = Float.MAX_VALUE;
            highA = highU = -Float.MAX_VALUE;
            for (int first : triangles) {
                for (int k = 0; k < 3; k++) {
                    Vector3f p = at(data, first + k);
                    lowA = Math.min(lowA, p.dot(across));
                    highA = Math.max(highA, p.dot(across));
                    lowU = Math.min(lowU, p.dot(up));
                    highU = Math.max(highU, p.dot(up));
                }
            }
            float offset = normal.dot(at(data, triangles.get(0)));
            part.corner = new Vector3f(across).mul(lowA).add(new Vector3f(up).mul(lowU)).add(new Vector3f(normal).mul(offset));
            part.across = new Vector3f(across).mul(highA - lowA);
            part.up = new Vector3f(up).mul(highU - lowU);
        }
        ByteBuffer out = MemoryUtil.memAlloc(part.count * SceneModel.CORNER).order(ByteOrder.nativeOrder());
        try {
            byte[] corner = new byte[SceneModel.CORNER];
            for (int first : triangles) {
                for (int k = 0; k < 3; k++) {
                    data.get((first + k) * SceneModel.CORNER, corner);
                    int at = out.position();
                    out.put(corner);
                    if (normal != null) {
                        Vector3f p = at(data, first + k);
                        out.putFloat(at + 12, (p.dot(across) - lowA) / Math.max(highA - lowA, 1e-6F)).putFloat(at + 16, (p.dot(up) - lowU) / Math.max(highU - lowU, 1e-6F));
                    }
                }
            }
            out.flip();
            part.buffer = RenderSystem.getDevice().createBuffer(() -> "Blender mirror", GpuBuffer.USAGE_VERTEX, out);
        } finally {
            MemoryUtil.memFree(out);
        }
        return part;
    }

    /** In the solid pass, or after a shader pack. */
    void draw(RenderPass pass) {
        if (draws.isEmpty()) {
            return;
        }
        pass.setPipeline(RenderSystem.getCompiledPipeline(SHOW));
        RenderSystem.bindDefaultUniforms(pass);
        GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        for (Draw draw : draws) {
            pass.setUniform("DynamicTransforms", draw.transform);
            pass.setUniform("Sampler0", draw.image, sampler);
            pass.setVertexBuffer(0, draw.buffer.slice());
            pass.draw(draw.count, 1, 0, 0);
        }
        shadowed.clear();
        shadowed.addAll(draws);
        draws.clear();
    }

    private final List<Draw> shadowed = new ArrayList<>();

    /** Once more, after the shadows and the lamps: what is seen in a mirror, or on the other side, is not in the shadow of its frame. */
    public void drawOver(boolean wanted) {
        if (shadowed.isEmpty()) {
            return;
        }
        draws.addAll(shadowed);
        shadowed.clear();
        if (wanted) {
            RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Mirrors and portals", main.getColorTextureView(), Optional.empty(),
                    main.getDepthTextureView(), java.util.OptionalDouble.empty())) {
                draw(pass);
            }
        }
        draws.clear();
        shadowed.clear();
    }

    boolean any() {
        return !draws.isEmpty();
    }

    // ---------------------------------------------------------------- the world, from there

    /** Before the frame of the game: the picture that has waited the longest is made again. */
    public void render(DeltaTracker delta) {
        draw(delta);
        if (now == null && thisFrame > 0) { // the game may throw away what these used (a new shader pack), and waits for the card first
            RenderSystem.getDevice().createCommandEncoder().submit();
            thisFrame = 0;
        }
    }

    private void draw(DeltaTracker delta) {
        if (now != null) { // one of ours is being drawn: the game asks again for each
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        thisFrame = 0;
        Portals.INSTANCE.frame(mc, delta);
        if (failed || now != null || surfaces.isEmpty() && !Probes.INSTANCE.any() && !Portals.INSTANCE.covers() || mc.level == null || mc.player == null || blendermine.client.render.Picture.busy() || GameView.INSTANCE.wanted()
                || BlenderScreen.hidesWorld()) {
            return;
        }
        Crowd.INSTANCE.draw(mc, delta);
        long time = System.nanoTime();
        if (Portals.INSTANCE.covers()) { // one has just gone through: the other side, until the game has it
            cover(mc, delta);
            return;
        }
        Picture best = null;
        double most = 1;
        for (Iterator<Surface> it = surfaces.values().iterator(); it.hasNext(); ) {
            Surface surface = it.next();
            boolean used = false;
            for (Picture picture : surface.pictures) {
                used |= picture.wanted >= frame - 600;
                if (picture.wanted < frame - 1 || picture.asked == null) {
                    continue;
                }
                double late = picture.seen == null ? 1000 : picture.link != null && picture.distance < 2.5 ? 1e6 : (time - picture.drawn) / 1e9 * picture.asked.rate / Math.max(1, picture.distance / 12);
                if (late > most) {
                    most = late;
                    best = picture;
                }
            }
            if (!used && frame > 600 && java.util.Arrays.stream(surface.pictures).allMatch(p -> p.wanted < frame - 600)) {
                surface.close(); // nobody has seen it for a while
                it.remove();
            }
        }
        if (best == null || frame % 2 == 0 && most < 1e6) { // each in its turn: a mirror in sight would leave nothing to the others. But not at the very door of a portal
            Eye around = Probes.INSTANCE.next(time);
            if (around != null) {
                try {
                    if (aside == null) {
                        aside = new Picture();
                    }
                    if (Shaders.active()) {
                        size(aside, ASPECT);
                    } else if (aside.width != Probes.size() || aside.height != Probes.size()) {
                        aside.close();
                        aside.width = aside.height = Probes.size();
                    }
                    take(mc, delta, aside, around);
                } catch (RuntimeException e) {
                    BlenderMine.LOG.error("What the Blender objects mirror cannot be drawn", e);
                    failed = true;
                } finally {
                    Probes.INSTANCE.done();
                }
                return;
            }
            if (best == null) {
                return;
            }
        }
        try {
            left = DEEPER;
            make(mc, delta, best, mc.gameRenderer.mainCamera().position(), time);
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("Mirrors and screens cannot be drawn", e);
            failed = true;
            making = null;
        }
    }

    private int left;
    /** Worlds drawn before the one of the player in this frame. */
    private int thisFrame;
    /** The fog and the clouds of each of these. */
    private final List<MappableRingBuffer[]> rings = new ArrayList<>();

    /** Makes a picture, after those that are seen in it. */
    private void make(Minecraft mc, DeltaTracker delta, Picture picture, Vec3 eyes, long time) {
        Eye eye = picture.asked.window() ? window(mc, picture, eyes) : screen(mc, picture);
        if (eye != null) {
            List<Picture> inside = new ArrayList<>(picture.inside.values());
            inside.sort(java.util.Comparator.comparingLong(one -> one.drawn));
            for (Picture one : inside) {
                if (one.wanted == picture.turn && left > 0) {
                    left--;
                    make(mc, delta, one, eye.shot.position(), time);
                } else if (one.wanted < picture.turn - 60) {
                    one.close();
                    picture.inside.remove(one.id);
                }
            }
            picture.turn++;
            making = picture;
            try {
                take(mc, delta, picture, eye);
            } finally {
                making = null;
            }
        }
        picture.drawn = time;
    }

    private Picture over;

    /** The whole screen shows the other side of a portal. */
    private void cover(Minecraft mc, DeltaTracker delta) {
        Realm realm = Portals.INSTANCE.covering();
        RenderTarget main = mc.gameRenderer.mainRenderTarget();
        try {
            if (over == null) {
                over = new Picture();
                over.asked = PORTAL;
            }
            if (over.width != main.width || over.height != main.height) {
                over.close();
                over.width = main.width;
                over.height = main.height;
            }
            Cutscenes.Shot shot = Portals.INSTANCE.shot(delta);
            float high = (float) Math.tan(Math.toRadians(shot.fov()) / 2) * 0.05F, wide = high * main.width / main.height;
            Eye flat = eye(shot.position(), new Quaternionf(shot.rotation()), -wide, wide, -high, high, 0.05F, 0.05F);
            making = over;
            take(mc, delta, over, new Eye(flat.shot, flat.projection, flat.culling, realm));
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The other side of the portal cannot be drawn", e);
            failed = true;
        } finally {
            making = null;
        }
    }

    /** What covers the screen, over the world and under the hand; or null. */
    public GpuTextureView covered() {
        return Portals.INSTANCE.covers() && now == null && over != null && over.seen != null ? over.seen.getColorTextureView() : null;
    }

    /** See {@link #covered}. Outside of any pass. */
    public void drawCover() {
        GpuTextureView picture = covered();
        if (picture == null) {
            return;
        }
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "The other side of a portal",
                Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(COPY));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Sampler0", picture, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.draw(3, 1, 0, 0);
        }
    }

    private static void size(Picture p, float aspect) {
        float pixels = PIXELS / (float) (p.depth + 1) * (p.asked != null && p.asked.portal && p.depth == 0 ? 2 : 1);
        aspect = Shaders.active() ? ASPECT : aspect;
        aspect = Math.clamp(aspect, 0.2F, 5);
        int width = Math.clamp(Math.round((float) Math.sqrt(pixels * aspect)), 64, 1280) & ~1, height = Math.clamp(Math.round(width / aspect), 64, 1280) & ~1;
        if (p.seen == null || p.width != width || p.height != height) {
            p.close();
            p.width = width;
            p.height = height;
        }
    }

    /** The eyes, mirrored, look through the rectangle of the mirror; or, on the other side of a portal, through the one that comes out there. */
    private static Eye window(Minecraft mc, Picture p, Vec3 eyes) {
        double far = facing(p, eyes);
        if (far < (p.asked.portal ? 0.0005 : 0.02)) {
            return null;
        }
        Vector3f across = new Vector3f(p.across), up = new Vector3f(p.up);
        float width = across.length(), height = up.length();
        size(p, width / height);
        double[] corner = {p.cx, p.cy, p.cz};
        Vec3 from;
        Realm realm = null;
        if (p.asked.portal) {
            if (p.link == null || !p.link.open()) {
                return null;
            }
            realm = p.link.realm(mc);
            if (realm == null && !p.link.here(mc) || realm != null && !realm.ready()) {
                return null; // not there yet
            }
            from = p.link.through(eyes);
            corner = p.link.through(corner);
            across = p.link.turn(across);
            up = p.link.turn(up);
        } else {
            Vector3f n = new Vector3f(p.up).cross(p.across).normalize();
            from = eyes.subtract(n.x * 2 * far, n.y * 2 * far, n.z * 2 * far);
        }
        across.normalize();
        up.normalize();
        Vector3f back = new Vector3f(across).cross(up);
        Quaternionf rotation = new Quaternionf().setFromNormalized(new Matrix3f(across, up, back));
        float dx = (float) (corner[0] - from.x), dy = (float) (corner[1] - from.y), dz = (float) (corner[2] - from.z), near = Math.max((float) far, 0.002F);
        float left = dx * across.x + dy * across.y + dz * across.z, bottom = dx * up.x + dy * up.y + dz * up.z;
        Eye flat = eye(from, rotation, left, left + width, bottom, bottom + height, near, near + (p.asked.portal ? 0.002F : 0.01F));
        return new Eye(flat.shot, flat.projection, flat.culling, realm);
    }

    /** What a camera of the scene sees. */
    private Eye screen(Minecraft mc, Picture p) {
        Asked a = p.asked;
        float[] m = a.matrices[0];
        if (a.matrices.length > 1 && p.entry.playing()) {
            double at = mc.level.getGameTime() / 20.0 * a.fps % a.matrices.length;
            float[] next = a.matrices[Math.min((int) at + 1, a.matrices.length - 1)];
            float t = (float) (at - Math.floor(at));
            m = a.matrices[(int) at].clone();
            for (int i = 0; i < 16; i++) {
                m[i] += (next[i] - m[i]) * t;
            }
        }
        double[] place = {m[3], m[7], m[11]}, right = {m[0], m[4], m[8]}, up = {m[1], m[5], m[9]}, back = {m[2], m[6], m[10]};
        if (p.motion != null && p.motion.scripts() != null) { // it is on something that a script moves
            double[] by = p.motion.placeOf(a.camera);
            place = moved(by, place, 1);
            right = moved(by, right, 0);
            up = moved(by, up, 0);
            back = moved(by, back, 0);
        }
        double[] at = Motion.world(p.entry, place);
        Vector3f r = direction(p.entry, right), u = direction(p.entry, up), b = direction(p.entry, back);
        Quaternionf rotation = new Quaternionf().setFromUnnormalized(new Matrix3f(r, u, b));
        size(p, a.aspect);
        float high = (float) Math.tan(Math.toRadians(a.fov) / 2) * 0.05F, wide = high * a.aspect;
        return eye(new Vec3(at[0], at[1], at[2]), rotation, -wide, wide, -high, high, 0.05F, 0.05F);
    }

    private static double[] moved(double[] m, double[] v, double w) {
        return new double[] {m[0] * v[0] + m[1] * v[1] + m[2] * v[2] + m[3] * w, m[4] * v[0] + m[5] * v[1] + m[6] * v[2] + m[7] * w, m[8] * v[0] + m[9] * v[1] + m[10] * v[2] + m[11] * w};
    }

    private static Vector3f direction(SceneEntry entry, double[] v) {
        double[] w = Motion.turnToWorld(entry, v);
        return new Vector3f((float) w[0], (float) w[1], (float) w[2]).normalize();
    }

    /** @param plane where the sides of the window are measured; {@code near} is where the picture begins */
    static Eye eye(Vec3 from, Quaternionf rotation, float left, float right, float bottom, float top, float plane, float near) {
        float far = Math.max(Minecraft.getInstance().options.getEffectiveRenderDistance() * 64, 512);
        boolean zero = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        float s = near / plane, big = far / near;
        // the depth of Minecraft goes the other way: 1 near the eyes
        Matrix4f projection = new Matrix4f().setFrustum(left * s * big, right * s * big, bottom * s * big, top * s * big, far, near, zero);
        Matrix4f culling = new Matrix4f().setFrustum(left * s, right * s, bottom * s, top * s, near, far, zero);
        return new Eye(new Cutscenes.Shot(from, rotation, 70), projection, culling, null);
    }

    private void take(Minecraft mc, DeltaTracker delta, Picture picture, Eye eye) {
        long begin = System.nanoTime();
        if (picture.seen == null) {
            picture.seen = new TextureTarget("Blenmine view", picture.width, picture.height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
            picture.next = new TextureTarget("Blenmine view", picture.width, picture.height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        }
        GameRendererAccessor game = (GameRendererAccessor) mc.gameRenderer;
        LevelExtractorAccessor extractor = (LevelExtractorAccessor) mc.levelExtractor;
        RenderTarget main = mc.gameRenderer.mainRenderTarget();
        boolean pack = Shaders.active();
        Runnable back = null;
        if (eye.realm != null) { // another world, with its own sections and its own sky
            Runnable home = eye.realm.enter(mc);
            try {
                takeHere(mc, delta, picture, eye, game, (LevelExtractorAccessor) mc.levelExtractor, main, pack, back, begin);
            } finally {
                home.run();
                mc.gameRenderer.update(delta);
            }
            return;
        }
        takeHere(mc, delta, picture, eye, game, extractor, main, pack, back, begin);
    }

    private void takeHere(Minecraft mc, DeltaTracker delta, Picture picture, Eye eye, GameRendererAccessor game, LevelExtractorAccessor extractor, RenderTarget main, boolean pack,
                          Runnable back, long begin) {
        SkyRendererAccessor sky = (SkyRendererAccessor) mc.levelRenderer.skyRenderer();
        if (thisFrame++ > 0) { // the game keeps the numbers of three frames for the card: what is drawn so far goes to it first
            RenderSystem.getDevice().createCommandEncoder().submit();
        }
        now = eye;
        FogRendererAccessor fog = (FogRendererAccessor) game.blendermine$fog();
        CloudRendererAccessor clouds = (CloudRendererAccessor) mc.levelRenderer.cloudRenderer();
        MappableRingBuffer fogOfGame = fog.blendermine$ring(), cloudsOfGame = clouds.blendermine$ring();
        while (rings.size() < thisFrame) { // the card reads them later: with those of the game, all would have the last fog
            rings.add(new MappableRingBuffer[] {new MappableRingBuffer(() -> "Blenmine fog", GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_UNIFORM, fogOfGame.size()),
                new MappableRingBuffer(() -> "Blenmine clouds", GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_UNIFORM, cloudsOfGame.size())});
        }
        MappableRingBuffer[] ours = rings.get(thisFrame - 1);
        fog.blendermine$ring(ours[0]);
        clouds.blendermine$ring(ours[1]);
        try {
            if (pack && shaded == null) {
                shaded = new TextureTarget("Blenmine view, shaded", picture.width, picture.height, main.getColorTexture().getFormat(), GpuFormat.D32_FLOAT);
            }
            RenderTarget own = pack ? shaded : picture.next;
            game.blendermine$main(own);
            if (sky != null) {
                sky.blendermine$target(own);
            }
            if (pack && (back = IrisLink.aside()) == null) { // the pack of the player draws it, as large as the game
                game.blendermine$main(main);
                if (sky != null) {
                    sky.blendermine$target(main);
                }
            }
            mc.gameRenderer.setRenderBlockOutline(false);
            extractor.blendermine$pitch(Double.MIN_VALUE); // its own sections
            mc.gameRenderer.update(delta);
            if (eye.realm != null) {
                eye.realm.prepare(eye.shot.position());
            }
            mc.gameRenderer.extract(delta, true);
            if (eye.realm != null) {
                game.blendermine$lightmap().render(mc.gameRenderer.gameRenderState().lightmapRenderState);
            }
            if (picture.depth > 0) {
                mc.gameRenderer.gameRenderState().levelRenderState.cloudColor = 0; // one of these numbers, and they are small there
            }
            RenderTarget into = mc.gameRenderer.mainRenderTarget();
            game.blendermine$globals().update(into.width, into.height, mc.options.glintStrength().get(), mc.level.getGameTime(), delta.getGameTimeDeltaPartialTick(false), 0,
                    eye.shot.position(), false);
            mc.gameRenderer.renderLevel();
            if (Probes.busy()) {
                Probes.INSTANCE.taken(into, eye);
                return;
            }
            if (pack) {
                try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Picture of a mirror", picture.next.getColorTextureView(), Optional.empty())) {
                    pass.setPipeline(RenderSystem.getCompiledPipeline(COPY));
                    RenderSystem.bindDefaultUniforms(pass);
                    pass.setUniform("Sampler0", into.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                    pass.draw(3, 1, 0, 0);
                }
            }
            TextureTarget done = picture.next;
            picture.next = picture.seen;
            picture.seen = done;
            made++;
        } finally {
            now = null;
            fog.blendermine$ring(fogOfGame);
            clouds.blendermine$ring(cloudsOfGame);
            ours[0].rotate();
            ours[1].rotate();
            game.blendermine$main(main);
            if (sky != null) {
                sky.blendermine$target(main);
            }
            if (back != null) {
                back.run();
            }
            mc.gameRenderer.setRenderBlockOutline(true);
            extractor.blendermine$pitch(Double.MIN_VALUE); // those of the game, again
            mc.gameRenderer.update(delta);
            cost = (System.nanoTime() - begin) / 1e6;
        }
    }

    /** The sections that one of them sees: not those that Minecraft keeps for the eyes of the player. */
    public static void sections(LevelRenderer renderer, Frustum frustum) {
        renderer.clearVisibleSections();
        if (renderer.viewArea() == null) {
            return;
        }
        Vec3 at = now.shot.position();
        int cx = SectionPos.blockToSectionCoord(at.x), cy = SectionPos.blockToSectionCoord(at.y), cz = SectionPos.blockToSectionCoord(at.z);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int ring = 0; ring <= REACH; ring++) { // the nearest first
            for (int x = -ring; x <= ring; x++) {
                for (int z = -ring; z <= ring; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) != ring) {
                        continue;
                    }
                    for (int y = Math.max(cy - REACH, renderer.viewArea().minSectionY()); y <= Math.min(cy + REACH, renderer.viewArea().maxSectionY()); y++) {
                        int bx = (cx + x) * 16, by = y * 16, bz = (cz + z) * 16;
                        if (!frustum.isVisible(new AABB(bx, by, bz, bx + 16, by + 16, bz + 16))) {
                            continue;
                        }
                        SectionRenderDispatcher.RenderSection section = renderer.viewArea().getRenderSectionAt(pos.set(bx, by, bz));
                        if (section != null) {
                            renderer.visibleSections().add(section);
                        }
                    }
                }
            }
        }
    }

    public void clear() {
        surfaces.values().forEach(Surface::close);
        surfaces.clear();
        polished.clear();
        round.clear();
        if (over != null) {
            over.close();
            over = null;
        }
        draws.clear();
        read = null;
        asked = Map.of();
        failed = false;
    }
}
