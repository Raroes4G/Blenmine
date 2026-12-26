package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.script.Motion;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * The shadows of the lamps of Blender: the nearest ones look around them, at the blocks, the objects and the creatures, into six
 * pictures of depth each; then what such a lamp lights in the picture of the game, and does not see, is darkened. How much of the
 * light of a place is the lamp's comes from the field of {@link ColorLights}. A spot lights its cone only.
 */
public final class LampShadows {
    public static final LampShadows INSTANCE = new LampShadows();

    static final int MOST = 4;
    private static final int SIZE = 384, UNIFORMS = 64 + 16 * (2 + 3 * MOST);
    /** A side sees a little more than its square: soft edges look beside it. */
    static final float WIDE = 1.06F, NEAR = 0.04F;

    private static final VertexFormat PLACE = VertexFormat.builder(0).addAttribute("Position", GpuFormat.RGB32_FLOAT).build();
    private static final BindGroupLayout OWN = BindGroupLayout.builder().withUniform("Field", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("Lamps", UniformType.UNIFORM_BUFFER).build();

    private static final RenderPipeline BLOCKS = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/lamp_blocks"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withVertexShader(BlenderMine.id("core/lamp_blocks")).withFragmentShader(BlenderMine.id("core/lamp_blocks")).withVertexBinding(0, PLACE)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).withDepthStencilState(DepthStencilState.DEFAULT).withColorTargetState(ColorTargetState.DEFAULT).build();
    private static final RenderPipeline OBJECTS = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/lamp_objects"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0).withVertexShader(BlenderMine.id("core/shadow_cast")).withFragmentShader(BlenderMine.id("core/shadow_cast"))
            .withVertexBinding(0, SceneRenderer.FORMAT).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withDepthStencilState(DepthStencilState.DEFAULT).withColorTargetState(ColorTargetState.DEFAULT).build();
    /** result = what is there * what is left of the light */
    private static final RenderPipeline APPLY = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/lamp_shadows"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1).withBindGroupLayout(OWN)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/lamp_shadows")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.DST_COLOR, BlendFactor.ZERO, BlendFactor.ZERO, BlendFactor.ONE))).build();

    /** East, west, up, down, south, north. */
    private static final Vector3f[] AHEAD = {new Vector3f(1, 0, 0), new Vector3f(-1, 0, 0), new Vector3f(0, 1, 0), new Vector3f(0, -1, 0), new Vector3f(0, 0, 1), new Vector3f(0, 0, -1)};

    /** @param cone the cosine of the edge of a spot, below -1 for a lamp that shines all around; {@code inner}, where it is not yet weaker */
    private record Lamp(double x, double y, double z, int level, double dx, double dy, double dz, float cone, float inner, float soft) {
        double away(Vec3 p) {
            return Math.sqrt((x - p.x) * (x - p.x) + (y - p.y) * (y - p.y) + (z - p.z) * (z - p.z));
        }
    }

    /** A place in the atlas, and what it was made of. */
    private static final class Slot {
        Lamp lamp;
        GpuBuffer blocks;
        int count;
        boolean stale = true, taken;
        long mark;
    }

    /** Around the eyes. */
    private record Caster(GpuBuffer buffer, int first, int count, Matrix4f pose, Vector3f middle, float radius, GpuTextureView image, GpuSampler sampler, boolean cut, boolean glows, long version) {}

    private record Being(double x, double y, double z, double half, double high) {}

    private final Slot[] slots = new Slot[MOST];
    private final List<Caster> casters = new ArrayList<>();
    private final List<GpuBuffer> gone = new ArrayList<>();
    private List<Lamp> lamps = List.of();
    private List<Being> beings = List.of();
    private TextureTarget atlas;
    private GpuBuffer uniforms, prism;
    private ClientLevel level;
    private long ticked = Long.MIN_VALUE;
    private boolean ready, failed;
    private Vec3 eyes = Vec3.ZERO;
    /** Pictures darkened, and looks around a lamp: for the tests. */
    public int frames, looks;
    /** For the tests, to know what they cost. */
    public static boolean off;

    private LampShadows() {
        for (int i = 0; i < MOST; i++) {
            slots[i] = new Slot();
        }
    }

    /** Before the objects are listed. */
    void begin() {
        casters.clear();
        gone.forEach(GpuBuffer::close);
        gone.clear();
    }

    /** There are lamps near: what may hide them is to be listed. */
    boolean wants(Vector3f middle, float radius) {
        for (Lamp lamp : lamps) {
            double x = lamp.x - eyes.x - middle.x, y = lamp.y - eyes.y - middle.y, z = lamp.z - eyes.z - middle.z, r = lamp.level + 1 + radius + 4;
            if (x * x + y * y + z * z < r * r) {
                return true;
            }
        }
        return false;
    }

    void add(GpuBuffer buffer, int first, int count, Matrix4f pose, Vector3f middle, float radius, GpuTextureView image, GpuSampler sampler, boolean cut, boolean glows, long version) {
        if (casters.size() < 2048) {
            casters.add(new Caster(buffer, first, count, new Matrix4f(pose), new Vector3f(middle), radius, image, sampler, cut, glows, version));
        }
    }

    /** A part of the world changed. */
    public void changed(int sx, int sy, int sz) {
        for (Slot slot : slots) {
            Lamp l = slot.lamp;
            if (l != null) {
                double r = l.level + 2;
                slot.stale |= sx * 16 < l.x + r && sx * 16 + 16 > l.x - r && sy * 16 < l.y + r && sy * 16 + 16 > l.y - r && sz * 16 < l.z + r && sz * 16 + 16 > l.z - r;
            }
        }
    }

    private List<Lamp> around(Studio studio, String dimension, Vec3 at) {
        List<Lamp> found = new ArrayList<>();
        for (ClientScene scene : studio.scenes()) {
            Message told = scene.model() == null || !scene.entry().shownIn(dimension) ? null : scene.model().extra("lamps");
            if (told == null) {
                continue;
            }
            for (JsonElement element : told.json.getAsJsonArray("lamps")) {
                JsonArray v = element.getAsJsonArray();
                double[] p = Motion.world(scene.entry(), new double[] {v.get(0).getAsDouble(), v.get(1).getAsDouble(), v.get(2).getAsDouble()});
                double[] d = Motion.turnToWorld(scene.entry(), new double[] {v.get(4).getAsDouble(), v.get(5).getAsDouble(), v.get(6).getAsDouble()});
                double l = Math.max(1e-9, Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]));
                found.add(new Lamp(p[0], p[1], p[2], Math.clamp(v.get(3).getAsInt(), 1, 15), d[0] / l, d[1] / l, d[2] / l, v.get(7).getAsFloat(), v.get(8).getAsFloat(),
                        Math.clamp(v.get(9).getAsFloat() * scene.entry().scale(), 0.01F, 1.5F)));
            }
        }
        found.removeIf(lamp -> lamp.away(at) > 40 + lamp.level);
        found.sort(Comparator.comparingDouble(lamp -> lamp.away(at) - lamp.level * 0.5));
        return found.size() > MOST ? new ArrayList<>(found.subList(0, MOST)) : found;
    }

    /** Whether the field of {@link ColorLights} is needed, whatever the colours are. */
    static boolean needs(Studio studio, String dimension) {
        if (off) {
            return false;
        }
        for (ClientScene scene : studio.scenes()) {
            if (scene.model() != null && scene.entry().shownIn(dimension) && scene.model().extra("lamps") != null) {
                return true;
            }
        }
        return false;
    }

    /** Before the frame, outside of any pass, after {@link ColorLights}. */
    public void prepare(CameraRenderState camera) {
        ready = false;
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        if (failed || off || studio == null || mc.level == null || GameView.INSTANCE.active() || Realm.active() != null) {
            return;
        }
        if (mc.level != level) {
            clear();
            level = mc.level;
        }
        if (Views.now() == null) {
            eyes = camera.pos;
        }
        try {
            long time = level.getGameTime();
            if (time != ticked && Views.now() == null) {
                ticked = time;
                lamps = around(studio, level.dimension().identifier().toString(), camera.pos);
                assign();
                for (Slot slot : slots) { // one a tick: thousands of blocks
                    if (slot.lamp != null && slot.stale) {
                        slot.stale = false;
                        build(slot);
                        break;
                    }
                }
                List<Being> now = new ArrayList<>();
                for (Entity entity : lamps.isEmpty() ? List.<Entity>of() : level.entitiesForRendering()) {
                    if (entity instanceof LivingEntity && !entity.isInvisible() && !entity.isSpectator() && now.size() < 40 && lamps.stream().anyMatch(lamp -> lamp.away(entity.position()) < lamp.level + 2)) {
                        AABB box = entity.getBoundingBox();
                        now.add(new Being(Math.round(box.getCenter().x * 50) / 50.0, Math.round(box.minY * 50) / 50.0, Math.round(box.getCenter().z * 50) / 50.0, box.getXsize() / 2, box.getYsize()));
                    }
                }
                beings = now;
            }
            if (lamps.isEmpty() || !ColorLights.INSTANCE.filled()) {
                return;
            }
            ready = java.util.Arrays.stream(slots).anyMatch(slot -> slot.lamp != null && slot.blocks != null);
            if (ready) {
                write(camera);
            }
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    /** Each lamp keeps its place as long as it is one of the nearest. */
    private void assign() {
        List<Lamp> left = new ArrayList<>(lamps);
        for (Slot slot : slots) {
            if (slot.lamp != null && !left.remove(slot.lamp)) {
                Lamp was = slot.lamp;
                // one that moves a little is the same
                Lamp near = left.stream().filter(lamp -> Math.abs(lamp.x - was.x) + Math.abs(lamp.y - was.y) + Math.abs(lamp.z - was.z) < 1.5).findFirst().orElse(null);
                if (near != null) {
                    left.remove(near);
                    slot.stale |= near.level != was.level || Math.floor(near.x) != Math.floor(was.x) || Math.floor(near.y) != Math.floor(was.y) || Math.floor(near.z) != Math.floor(was.z);
                    slot.lamp = near;
                    slot.taken = false;
                } else {
                    slot.lamp = null;
                    if (slot.blocks != null) {
                        gone.add(slot.blocks);
                        slot.blocks = null;
                    }
                }
            }
        }
        for (Slot slot : slots) {
            if (slot.lamp == null && !left.isEmpty()) {
                slot.lamp = left.removeFirst();
                slot.stale = true;
                slot.taken = false;
            }
        }
    }

    /** The faces of the blocks that the light of a lamp may meet, around the corner of its own block. */
    private void build(Slot slot) {
        Lamp lamp = slot.lamp;
        int r = lamp.level + 1, cx = (int) Math.floor(lamp.x), cy = (int) Math.floor(lamp.y), cz = (int) Math.floor(lamp.z), side = 2 * r + 1;
        boolean[] full = new boolean[(side + 2) * (side + 2) * (side + 2)];
        BlockState[] states = new BlockState[side * side * side];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0; z < side; z++) {
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    int ax = x - r, ay = y - r, az = z - r;
                    if (ax * ax + ay * ay + az * az > (r + 1) * (r + 1)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos.set(cx + ax, cy + ay, cz + az));
                    if (state.isAir() || ax == 0 && ay == 0 && az == 0 || state.is(BlockTags.IMPERMEABLE) || state.getLightEmission() > 0) {
                        continue;
                    }
                    states[(z * side + y) * side + x] = state;
                    full[((z + 1) * (side + 2) + y + 1) * (side + 2) + x + 1] = state.isSolidRender() || state.getBlock() instanceof LeavesBlock;
                }
            }
        }
        ByteBuffer[] out = {MemoryUtil.memAlloc(1 << 18).order(ByteOrder.nativeOrder())};
        try {
            int row = side + 2, plane = row * row;
            for (int z = 0; z < side; z++) {
                for (int y = 0; y < side; y++) {
                    for (int x = 0; x < side; x++) {
                        BlockState state = states[(z * side + y) * side + x];
                        if (state == null) {
                            continue;
                        }
                        int at = ((z + 1) * row + y + 1) * row + x + 1, ax = x - r, ay = y - r, az = z - r;
                        if (full[at]) {
                            int open = (full[at + 1] ? 0 : 1) | (full[at - 1] ? 0 : 2) | (full[at + row] ? 0 : 4) | (full[at - row] ? 0 : 8) | (full[at + plane] ? 0 : 16) | (full[at - plane] ? 0 : 32);
                            box(out, ax, ay, az, ax + 1, ay + 1, az + 1, open);
                        } else {
                            pos.set(cx + ax, cy + ay, cz + az);
                            if (!state.getCollisionShape(level, pos).isEmpty()) {
                                state.getShape(level, pos).forAllBoxes((x0, y0, z0, x1, y1, z1) -> box(out, ax + x0, ay + y0, az + z0, ax + x1, ay + y1, az + z1, 63));
                            }
                        }
                    }
                }
            }
            if (slot.blocks != null) {
                gone.add(slot.blocks);
            }
            slot.count = out[0].position() / 12;
            if (slot.count == 0) {
                box(out, 0, -4000, 0, 0.01, -3999, 0.01, 1);
                slot.count = 6;
            }
            out[0].flip();
            slot.blocks = RenderSystem.getDevice().createBuffer(() -> "Blocks around a lamp", GpuBuffer.USAGE_VERTEX, out[0]);
            slot.taken = false;
        } finally {
            MemoryUtil.memFree(out[0]);
        }
    }

    private static void box(ByteBuffer[] out, double x0, double y0, double z0, double x1, double y1, double z1, int sides) {
        if (out[0].remaining() < 6 * 72) {
            ByteBuffer larger = MemoryUtil.memAlloc(out[0].capacity() * 2).order(ByteOrder.nativeOrder());
            out[0].flip();
            larger.put(out[0]);
            MemoryUtil.memFree(out[0]);
            out[0] = larger;
        }
        double[] a = {x0, y0, z0, x1, y1, z1};
        for (int side = 0; side < 6; side++) {
            if ((sides >> side & 1) == 0) {
                continue;
            }
            int axis = side / 2, u = (axis + 1) % 3, v = (axis + 2) % 3;
            double[] p = new double[3];
            p[axis] = a[axis + (side % 2 == 0 ? 3 : 0)];
            for (int corner : new int[] {0, 1, 2, 0, 2, 3}) {
                p[u] = a[u + (corner == 1 || corner == 2 ? 3 : 0)];
                p[v] = a[v + (corner >= 2 ? 3 : 0)];
                out[0].putFloat((float) p[0]).putFloat((float) p[1]).putFloat((float) p[2]);
            }
        }
    }

    private void write(CameraRenderState camera) {
        if (uniforms == null) {
            uniforms = RenderSystem.getDevice().createBuffer(() -> "Lamps of Blender", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, UNIFORMS);
        }
        Matrix4f toWorld = new Matrix4f(camera.projectionMatrix).mul(camera.viewRotationMatrix).invert();
        boolean zero = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        if (!zero) {
            toWorld.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2)); // the depth is read between 0 and 1
        }
        float sky = level.dimensionType().hasSkyLight() ? Math.max(0.05F, 1 - level.getSkyDarken() / 15F * 1.05F) : 0.05F;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Std140Builder out = Std140Builder.onStack(stack, UNIFORMS);
            out.putMat4f(toWorld);
            float[] box = ColorLights.INSTANCE.box(camera.pos);
            out.putVec4(box[0], box[1], box[2], sky);
            out.putVec4(box[3], box[4], box[5], Shaders.active() ? 1 : 0);
            for (int k = 0; k < 3; k++) {
                for (Slot slot : slots) {
                    Lamp lamp = slot.lamp;
                    if (lamp == null || slot.blocks == null) {
                        out.putVec4(0, 0, 0, 0);
                    } else if (k == 0) {
                        out.putVec4((float) (lamp.x - camera.pos.x), (float) (lamp.y - camera.pos.y), (float) (lamp.z - camera.pos.z), lamp.level);
                    } else if (k == 1) {
                        out.putVec4((float) lamp.dx, (float) lamp.dy, (float) lamp.dz, lamp.cone);
                    } else {
                        out.putVec4(lamp.inner, lamp.soft, 0, 0);
                    }
                }
            }
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(uniforms.slice(), out.get());
        }
    }

    // ---------------------------------------------------------------- what they see

    private long mark(Lamp lamp, double ex, double ey, double ez) {
        long mark = Double.hashCode(lamp.x) * 31L + Double.hashCode(lamp.y) * 17L + Double.hashCode(lamp.z);
        for (Caster c : casters) {
            if (!near(lamp, c, ex, ey, ez)) {
                continue;
            }
            Matrix4f m = c.pose;
            mark = mark * 31 + System.identityHashCode(c.buffer) + c.first;
            mark = mark * 31 + c.version;
            mark = mark * 31 + Math.round((m.m30() + ex) * 200) * 7 + Math.round((m.m31() + ey) * 200) * 13 + Math.round((m.m32() + ez) * 200) * 29;
            mark = mark * 31 + Math.round(m.m00() * 400) + Math.round(m.m01() * 400) * 3 + Math.round(m.m02() * 400) * 5 + Math.round(m.m10() * 400) * 7 + Math.round(m.m11() * 400) * 11
                    + Math.round(m.m12() * 400) * 13 + Math.round(m.m22() * 400) * 17;
        }
        for (Being being : beings) {
            if (Math.abs(being.x - lamp.x) < lamp.level + 2 && Math.abs(being.y - lamp.y) < lamp.level + 3 && Math.abs(being.z - lamp.z) < lamp.level + 2) {
                mark = mark * 31 + being.hashCode();
            }
        }
        return mark;
    }

    private static boolean near(Lamp lamp, Caster c, double ex, double ey, double ez) {
        double x = c.middle.x + ex - lamp.x, y = c.middle.y + ey - lamp.y, z = c.middle.z + ez - lamp.z, away = Math.sqrt(x * x + y * y + z * z);
        // the bulb around a lamp does not hide it
        return away - c.radius < lamp.level + 1 && !(c.glows && away < c.radius && c.radius < 2);
    }

    private void look(int index, double ex, double ey, double ez) {
        Slot slot = slots[index];
        Lamp lamp = slot.lamp;
        boolean zero = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        // as deep as NEAR / distance
        Matrix4f projection = new Matrix4f().zero().m00(1 / WIDE).m11(1 / WIDE).m22(zero ? 0 : 1).m23(-1).m32(zero ? NEAR : 2 * NEAR);
        double bx = Math.floor(lamp.x) - lamp.x, by = Math.floor(lamp.y) - lamp.y, bz = Math.floor(lamp.z) - lamp.z;
        List<Caster> mine = casters.stream().filter(c -> near(lamp, c, ex, ey, ez)).toList();
        List<Being> alive = beings.stream().filter(b -> Math.abs(b.x - lamp.x) < lamp.level + 2 && Math.abs(b.y - lamp.y) < lamp.level + 3 && Math.abs(b.z - lamp.z) < lamp.level + 2).toList();
        List<Matrix4f> faces = new ArrayList<>();
        List<GpuBufferSlice> blocks = new ArrayList<>();
        List<List<GpuBufferSlice>> objects = new ArrayList<>(), bodies = new ArrayList<>();
        for (int face = 0; face < 6; face++) { // no upload inside a pass
            Vector3f ahead = AHEAD[face], up = Math.abs(ahead.y) > 0.5F ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0);
            Matrix4f look = new Matrix4f().translation((2 * face + 1F) / 6 - 1, (2 * index + 1F) / MOST - 1, 0).scale(1F / 6, 1F / MOST, 1).mul(projection).mul(new Matrix4f().lookAlong(ahead, up));
            faces.add(look);
            blocks.add(RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(look).translate((float) bx, (float) by, (float) bz)));
            Matrix4f fromEyes = new Matrix4f(look).translate((float) (ex - lamp.x), (float) (ey - lamp.y), (float) (ez - lamp.z));
            List<GpuBufferSlice> one = new ArrayList<>();
            for (Caster c : mine) {
                Vector3f to = new Vector3f((float) (c.middle.x + ex - lamp.x), (float) (c.middle.y + ey - lamp.y), (float) (c.middle.z + ez - lamp.z));
                float along = to.dot(ahead), beside = (float) Math.sqrt(Math.max(0, to.lengthSquared() - along * along));
                one.add(along < -c.radius || beside > (along + c.radius) * 1.6F + c.radius * 1.9F ? null
                        : RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(fromEyes).mul(c.pose), new Vector4f(1), new Vector3f(0, c.cut ? 1 : 0, 0), new Matrix4f()));
            }
            objects.add(one);
            List<GpuBufferSlice> two = new ArrayList<>();
            for (Being b : alive) {
                two.add(RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(look).translate((float) (b.x - lamp.x), (float) (b.y - lamp.y), (float) (b.z - lamp.z))
                        .scale((float) b.half, (float) b.high, (float) b.half)));
            }
            bodies.add(two);
        }
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "What a lamp of Blender sees", atlas.getColorTextureView(), Optional.empty(),
                atlas.getDepthTextureView(), OptionalDouble.empty())) {
            for (int face = 0; face < 6; face++) {
                pass.enableScissor(face * SIZE, index * SIZE, SIZE, SIZE);
                pass.setPipeline(RenderSystem.getCompiledPipeline(BLOCKS));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", blocks.get(face));
                pass.setVertexBuffer(0, slot.blocks.slice());
                pass.draw(slot.count, 1, 0, 0);
                for (GpuBufferSlice body : bodies.get(face)) {
                    pass.setUniform("DynamicTransforms", body);
                    pass.setVertexBuffer(0, prism.slice());
                    pass.draw((int) (prism.size() / 12), 1, 0, 0);
                }
                if (!mine.isEmpty()) {
                    pass.setPipeline(RenderSystem.getCompiledPipeline(OBJECTS));
                    RenderSystem.bindDefaultUniforms(pass);
                    for (int i = 0; i < mine.size(); i++) {
                        Caster c = mine.get(i);
                        if (objects.get(face).get(i) != null) {
                            pass.setUniform("DynamicTransforms", objects.get(face).get(i));
                            pass.setUniform("Sampler0", c.image, c.sampler);
                            pass.setVertexBuffer(0, c.buffer.slice());
                            pass.draw(c.count, 1, c.first, 0);
                        }
                    }
                }
            }
        }
        looks++;
    }

    /** What stands for a creature: a body with eight sides, a head and a narrower foot; 1 high, from -1 to 1 wide. */
    private static GpuBuffer prism() {
        float[][] rings = {{0, 0.45F}, {0.4F, 0.6F}, {0.72F, 0.72F}, {0.76F, 0.5F}, {1, 0.5F}};
        ByteBuffer out = MemoryUtil.memAlloc(4 * 8 * 72 + 8 * 2 * 36).order(ByteOrder.nativeOrder());
        try {
            for (int i = 0; i < 8; i++) {
                float a = (float) (i * Math.PI / 4), b = (float) ((i + 1) * Math.PI / 4);
                for (int k = 0; k < 4; k++) {
                    float[] l = rings[k], h = rings[k + 1];
                    float[][] q = {{l[1] * (float) Math.cos(a), l[0], l[1] * (float) Math.sin(a)}, {l[1] * (float) Math.cos(b), l[0], l[1] * (float) Math.sin(b)},
                            {h[1] * (float) Math.cos(b), h[0], h[1] * (float) Math.sin(b)}, {h[1] * (float) Math.cos(a), h[0], h[1] * (float) Math.sin(a)}};
                    for (int c : new int[] {0, 1, 2, 0, 2, 3}) {
                        out.putFloat(q[c][0]).putFloat(q[c][1]).putFloat(q[c][2]);
                    }
                }
                for (float[] ring : new float[][] {rings[0], rings[4]}) {
                    out.putFloat(0).putFloat(ring[0]).putFloat(0);
                    out.putFloat(ring[1] * (float) Math.cos(a)).putFloat(ring[0]).putFloat(ring[1] * (float) Math.sin(a));
                    out.putFloat(ring[1] * (float) Math.cos(b)).putFloat(ring[0]).putFloat(ring[1] * (float) Math.sin(b));
                }
            }
            out.flip();
            return RenderSystem.getDevice().createBuffer(() -> "A creature in the light of a lamp", GpuBuffer.USAGE_VERTEX, out);
        } finally {
            MemoryUtil.memFree(out);
        }
    }

    public boolean any() {
        return ready;
    }

    /** Between two passes, once the solid world is drawn; or after a shader pack. */
    public void draw() {
        if (!ready) {
            return;
        }
        ready = false;
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try {
            boolean fresh = atlas == null;
            if (fresh) {
                atlas = new TextureTarget("Blenmine lamps", 6 * SIZE, MOST * SIZE, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
                prism = prism();
            }
            if (Views.now() == null) { // a mirror sees the shadows as they are
                boolean any = fresh;
                long[] marks = new long[MOST];
                for (int i = 0; i < MOST; i++) {
                    if (slots[i].lamp != null && slots[i].blocks != null) {
                        marks[i] = mark(slots[i].lamp, eyes.x, eyes.y, eyes.z);
                        any |= !slots[i].taken || marks[i] != slots[i].mark;
                    }
                }
                if (any) { // its whole depth is cleared at once: all of them look again
                    RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(atlas.getDepthTexture(), 0.0);
                    for (int i = 0; i < MOST; i++) {
                        if (slots[i].lamp != null && slots[i].blocks != null) {
                            look(i, eyes.x, eyes.y, eyes.z);
                            slots[i].mark = marks[i];
                            slots[i].taken = true;
                        }
                    }
                }
            }
            GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Shadows of the lamps of Blender", main.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(APPLY));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("Lamps", uniforms);
                pass.setUniform("Sampler0", main.getDepthTextureView(), nearest);
                pass.setUniform("Sampler1", atlas.getDepthTextureView(), nearest);
                pass.setUniform("Field", ColorLights.INSTANCE.field(), nearest);
                pass.draw(3, 1, 0, 0);
            }
            frames++;
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    public void drawAfterShaders() {
        if (Shaders.active()) {
            draw();
        }
    }

    private void fail(RuntimeException e) {
        BlenderMine.LOG.error("The shadows of the lamps of Blender cannot be drawn", e);
        failed = true;
        ready = false;
    }

    public void clear() {
        for (Slot slot : slots) {
            if (slot.blocks != null) {
                gone.add(slot.blocks);
            }
            slot.blocks = null;
            slot.lamp = null;
            slot.stale = true;
            slot.taken = false;
        }
        lamps = List.of();
        beings = List.of();
        ticked = Long.MIN_VALUE;
        level = null;
        failed = ready = false;
    }
}
