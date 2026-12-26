package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.script.Motion;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * The colours of the lamps of Blender on the blocks, the creatures and everything else. The light itself is the one of the
 * light blocks that the server puts (see {@code SceneBlocks.light}); here it goes from block to block again, with its colour,
 * and the picture of the game is tinted where a lamp is what lights it. It comes after a shader pack, over whatever that has drawn.
 */
public final class ColorLights {
    public static final ColorLights INSTANCE = new ColorLights();

    /** Lamps looked at, the nearest ones, and how far, in blocks. */
    private static final int MOST = 64, REACH = 56;
    /** The largest field: along x and z, and along y. */
    private static final int WIDE = 112, HIGH = 64;
    /** How many lamps are worked out again in a tick, and after how many ticks each is. */
    private static final int PER_TICK = 2, EVERY = 40;

    /** result = 2 * what is there * tint */
    private static final RenderPipeline APPLY = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/color_lights"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
            .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/color_lights")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.DST_COLOR, BlendFactor.SRC_COLOR, BlendFactor.ZERO, BlendFactor.ONE))).build();

    private record Lamp(BlockPos at, int level, float r, float g, float b) {}

    /** Where the light of a lamp goes: a cube around it, x, then y, then z; from 0 to 255. */
    private static final class Spread {
        final int radius;
        byte[] cells;
        long done = Long.MIN_VALUE;

        Spread(int radius) {
            this.radius = radius;
        }
    }

    private final Map<Lamp, Spread> spreads = new HashMap<>();
    private List<Lamp> lamps = List.of();
    private boolean colored, needed, changed, failed, ready;
    private final ImageTexture field = new ImageTexture();
    private int x0, y0, z0, nx, ny, nz;
    private long ticked = Long.MIN_VALUE, filled = Long.MIN_VALUE;
    private ClientLevel level;
    private GpuBufferSlice uniforms;
    /** Pictures it changed: for the tests. */
    public int frames;

    private ColorLights() {}

    /** The nearest lamps: where from the eyes, how far they shine, then their light and nothing. */
    List<float[]> nearest(int most, net.minecraft.world.phys.Vec3 eyes) {
        List<float[]> found = new ArrayList<>();
        for (Lamp lamp : lamps.subList(0, Math.min(most, lamps.size()))) {
            float strong = lamp.level / 15F * 4;
            found.add(new float[] {(float) (lamp.at.getX() + 0.5 - eyes.x), (float) (lamp.at.getY() + 0.5 - eyes.y), (float) (lamp.at.getZ() + 0.5 - eyes.z), lamp.level + 1,
                    (float) Math.pow(lamp.r, 2.2) * strong, (float) Math.pow(lamp.g, 2.2) * strong, (float) Math.pow(lamp.b, 2.2) * strong, 0});
        }
        return found;
    }

    /** The lamps of the scenes around the eyes. */
    private List<Lamp> around(Studio studio, String dimension, double ex, double ey, double ez) {
        List<Lamp> found = new ArrayList<>();
        colored = false;
        for (ClientScene scene : studio.scenes()) {
            Message glow = scene.model() == null || !scene.entry().shownIn(dimension) ? null : scene.model().extra("glow");
            boolean plain = glow == null; // without colours, its shadows need to know its light
            glow = plain && scene.model() != null && scene.entry().shownIn(dimension) ? scene.model().extra("lamps") : glow;
            if (glow == null) {
                continue;
            }
            for (JsonElement element : glow.json.getAsJsonArray("lamps")) {
                JsonArray v = element.getAsJsonArray();
                double[] at = Motion.world(scene.entry(), new double[] {v.get(0).getAsDouble(), v.get(1).getAsDouble(), v.get(2).getAsDouble()});
                if (Math.abs(at[0] - ex) > REACH || Math.abs(at[1] - ey) > REACH || Math.abs(at[2] - ez) > REACH) {
                    continue;
                }
                Lamp lamp = new Lamp(BlockPos.containing(at[0], at[1], at[2]), Math.clamp(v.get(3).getAsInt(), 1, 15), plain ? 1 : v.get(4).getAsFloat(), plain ? 1 : v.get(5).getAsFloat(),
                        plain ? 1 : v.get(6).getAsFloat());
                found.add(lamp);
                colored |= Math.min(lamp.r, Math.min(lamp.g, lamp.b)) < 0.95F;
            }
        }
        found.sort(Comparator.comparingDouble(lamp -> lamp.at.distToCenterSqr(ex, ey, ez)));
        return found.size() > MOST ? new ArrayList<>(found.subList(0, MOST)) : found;
    }

    /** Before the frame, outside of any pass. */
    public void prepare(CameraRenderState camera) {
        ready = false;
        Minecraft mc = Minecraft.getInstance();
        Studio studio = BlenderMineClient.studio();
        if (failed || studio == null || mc.level == null || GameView.INSTANCE.active()) {
            return;
        }
        if (mc.level != level) {
            clear();
            level = mc.level;
        }
        try {
            long time = level.getGameTime();
            if (time != ticked) {
                ticked = time;
                List<Lamp> now = around(studio, level.dimension().identifier().toString(), camera.pos.x, camera.pos.y, camera.pos.z);
                if (!now.equals(lamps)) {
                    lamps = now;
                    spreads.keySet().retainAll(lamps);
                    changed = true;
                }
                needed = LampShadows.needs(studio, level.dimension().identifier().toString());
                if (colored || needed) {
                    work(time);
                }
            }
            if (!colored && !needed || lamps.isEmpty()) {
                nx = 0;
                return;
            }
            if (changed && time - filled >= 4 || filled == Long.MIN_VALUE || nx == 0) {
                fill(camera);
                changed = false;
                filled = time;
            }
            if (nx == 0 || !colored) {
                return;
            }
            Matrix4f toWorld = new Matrix4f(camera.projectionMatrix).mul(camera.viewRotationMatrix).invert();
            if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
                toWorld.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2)); // the depth is read between 0 and 1
            }
            // as the light of the sky in Minecraft: 1 by day, a fifth at night
            float sky = level.dimensionType().hasSkyLight() ? 1 - level.getSkyDarken() / 15F * 1.05F : 0;
            uniforms = RenderSystem.getDynamicUniforms().writeTransform(toWorld, new Vector4f(Math.max(0.05F, sky), 0, 0, 0),
                    new Vector3f((float) (x0 - camera.pos.x), (float) (y0 - camera.pos.y), (float) (z0 - camera.pos.z)), new Matrix4f().m00(nx).m01(ny).m02(nz));
            ready = true;
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    /** The light goes from open block to open block; each lamp is looked at again from time to time, since blocks change. */
    private void work(long time) {
        for (int i = 0; i < PER_TICK; i++) {
            Lamp oldest = null;
            long since = Long.MAX_VALUE;
            for (Lamp lamp : lamps) {
                Spread spread = spreads.computeIfAbsent(lamp, one -> new Spread(one.level));
                if (spread.done < since) {
                    since = spread.done;
                    oldest = lamp;
                }
            }
            if (oldest == null || since != Long.MIN_VALUE && time - since < EVERY && time >= since) {
                return;
            }
            Spread spread = spreads.get(oldest);
            byte[] cells = spread(oldest);
            spread.done = time;
            if (!java.util.Arrays.equals(cells, spread.cells)) {
                spread.cells = cells;
                changed = true;
            }
        }
    }

    private byte[] spread(Lamp lamp) {
        int r = lamp.level, side = 2 * r + 1;
        byte[] out = new byte[side * side * side], steps = new byte[out.length];
        int[] queue = new int[out.length];
        int from = 0, to = 0, start = (r * side + r) * side + r;
        queue[to++] = start;
        steps[start] = 1;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        while (from < to) {
            int cell = queue[from++], x = cell % side, y = cell / side % side, z = cell / side / side, step = steps[cell] - 1;
            double straight = Math.sqrt((x - r) * (x - r) + (y - r) * (y - r) + (z - r) * (z - r));
            double far = (straight + step) / 2; // between the round light of a lamp and the diamond of Minecraft
            out[cell] = (byte) Math.round(Math.clamp((lamp.level - far + 0.5) / 15.5, 0, 1) * 255);
            if (step >= lamp.level) {
                continue;
            }
            for (int d = 0; d < 6; d++) {
                int ax = x + (d == 0 ? 1 : d == 1 ? -1 : 0), ay = y + (d == 2 ? 1 : d == 3 ? -1 : 0), az = z + (d == 4 ? 1 : d == 5 ? -1 : 0);
                if (ax < 0 || ay < 0 || az < 0 || ax >= side || ay >= side || az >= side) {
                    continue;
                }
                int next = (az * side + ay) * side + ax;
                if (steps[next] != 0) {
                    continue;
                }
                steps[next] = (byte) (step + 2);
                pos.set(lamp.at.getX() + ax - r, lamp.at.getY() + ay - r, lamp.at.getZ() + az - r);
                if (!level.getBlockState(pos).isSolidRender()) {
                    queue[to++] = next;
                }
            }
        }
        return out;
    }

    /** Puts the lamps together, in a box around the eyes. */
    private void fill(CameraRenderState camera) {
        int ex = (int) Math.floor(camera.pos.x), ey = (int) Math.floor(camera.pos.y), ez = (int) Math.floor(camera.pos.z);
        int ax = Integer.MAX_VALUE, ay = ax, az = ax, bx = Integer.MIN_VALUE, by = bx, bz = bx;
        for (Lamp lamp : lamps) {
            ax = Math.min(ax, lamp.at.getX() - lamp.level);
            ay = Math.min(ay, lamp.at.getY() - lamp.level);
            az = Math.min(az, lamp.at.getZ() - lamp.level);
            bx = Math.max(bx, lamp.at.getX() + lamp.level);
            by = Math.max(by, lamp.at.getY() + lamp.level);
            bz = Math.max(bz, lamp.at.getZ() + lamp.level);
        }
        ax = Math.max(ax, ex - WIDE / 2);
        ay = Math.max(ay, ey - HIGH / 2);
        az = Math.max(az, ez - WIDE / 2);
        bx = Math.min(bx, ex + WIDE / 2 - 1);
        by = Math.min(by, ey + HIGH / 2 - 1);
        bz = Math.min(bz, ez + WIDE / 2 - 1);
        if (bx < ax || by < ay || bz < az) {
            nx = 0;
            return;
        }
        x0 = ax;
        y0 = ay;
        z0 = az;
        nx = bx - ax + 1;
        ny = by - ay + 1;
        nz = bz - az + 1;
        float[] light = new float[nx * ny * nz * 3], most = new float[nx * ny * nz];
        for (Lamp lamp : lamps) {
            Spread spread = spreads.get(lamp);
            if (spread == null || spread.cells == null) {
                continue;
            }
            int r = lamp.level, side = 2 * r + 1, cx = lamp.at.getX() - r, cy = lamp.at.getY() - r, cz = lamp.at.getZ() - r;
            for (int z = Math.max(0, z0 - cz); z < side && cz + z < z0 + nz; z++) {
                for (int y = Math.max(0, y0 - cy); y < side && cy + y < y0 + ny; y++) {
                    for (int x = Math.max(0, x0 - cx); x < side && cx + x < x0 + nx; x++) {
                        float v = (spread.cells[(z * side + y) * side + x] & 255) / 255F;
                        if (v > 0) {
                            int cell = ((cz + z - z0) * ny + cy + y - y0) * nx + cx + x - x0;
                            light[cell * 3] += v * lamp.r;
                            light[cell * 3 + 1] += v * lamp.g;
                            light[cell * 3 + 2] += v * lamp.b;
                            most[cell] = Math.max(most[cell], v);
                        }
                    }
                }
            }
        }
        ByteBuffer pixels = ByteBuffer.allocate(nx * ny * nz * 4);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0, cell = 0; z < nz; z++) {
            for (int y = 0; y < ny; y++) {
                for (int x = 0; x < nx; x++, cell++) {
                    if (most[cell] <= 0) {
                        pixels.putInt(cell * 4, 0x10); // open, dark: nothing to tint
                        continue;
                    }
                    pos.set(x0 + x, y0 + y, z0 + z);
                    if (level.getBlockState(pos).isSolidRender()) {
                        continue;
                    }
                    // what torches and the like give is white
                    float white = Math.max(0, level.getBrightness(LightLayer.BLOCK, pos) / 15F - most[cell] - 0.12F);
                    float r = light[cell * 3] + white, g = light[cell * 3 + 1] + white, b = light[cell * 3 + 2] + white, over = Math.max(1, Math.max(r, Math.max(g, b)));
                    pixels.put(cell * 4, (byte) Math.round(r / over * 255)).put(cell * 4 + 1, (byte) Math.round(g / over * 255)).put(cell * 4 + 2, (byte) Math.round(b / over * 255))
                            .put(cell * 4 + 3, (byte) (16 + level.getBrightness(LightLayer.SKY, pos) * 15));
                }
            }
        }
        field.update(nx * ny, nz, pixels);
    }

    /** The light of the lamps is known, for {@link LampShadows}. */
    boolean filled() {
        return nx > 0;
    }

    com.mojang.renderpearl.api.textures.GpuTextureView field() {
        return field.view();
    }

    /** Its corner, from the eyes, and its cells. */
    float[] box(net.minecraft.world.phys.Vec3 eyes) {
        return new float[] {(float) (x0 - eyes.x), (float) (y0 - eyes.y), (float) (z0 - eyes.z), nx, ny, nz};
    }

    /** There is something to tint. */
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
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Colours of the lamps of Blender", main.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(APPLY));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", uniforms);
            pass.setUniform("Sampler0", main.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setUniform("Sampler1", field.view(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.draw(3, 1, 0, 0);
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
        BlenderMine.LOG.error("The colours of the lamps of Blender cannot be drawn", e);
        failed = true;
        ready = false;
    }

    public void clear() {
        spreads.clear();
        lamps = List.of();
        nx = 0;
        ticked = filled = Long.MIN_VALUE;
        failed = ready = false;
        level = null;
    }
}
