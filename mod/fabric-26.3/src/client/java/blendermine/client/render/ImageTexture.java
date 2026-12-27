package blendermine.client.render;

import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import blendermine.core.link.Message;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.lwjgl.system.MemoryUtil;

/** An image of a Blender material on the GPU, with its mip levels. */
final class ImageTexture implements AutoCloseable {
    private GpuTexture texture;
    private GpuTextureView view;
    private int width, height;
    /** What is shown, or being made ready; and how many times it was halved. */
    private Message known;
    private int halved;

    /** Large images are made ready on another thread, a few at a time, and go to the graphics card one by one: a scene with dozens of
     * them would stop the game for seconds, and fill the memory. */
    private static final int LARGE = 512 * 512, AT_ONCE = 3;
    private static final long PATIENCE = 2_000_000_000L, APART = 8_000_000L;
    private static final List<ImageTexture> WORKING = new ArrayList<>();
    private static final ExecutorService MAKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Blenmine image levels");
        thread.setDaemon(true);
        return thread;
    });
    private static long next;
    private Future<byte[][]> coming;
    private int comingWidth, comingHeight;
    private long asked;

    /** Null before the first image is there. */
    GpuTextureView view() {
        return view;
    }

    /** Images that are not on the graphics card yet: for the tests. */
    static int waiting() {
        return WORKING.size();
    }

    GpuTexture texture() {
        return texture;
    }

    void update(SceneModel.Texture image) {
        update(image, Integer.MAX_VALUE);
    }

    /** @param most the largest side it may have on the graphics card */
    void update(SceneModel.Texture image, int most) {
        arrive();
        int less = 0;
        while (Math.max(image.width(), image.height()) >> less > most) {
            less++;
        }
        int frame = image.frames() <= 1 ? 0 : (int) (System.nanoTime() / 1e9 * image.fps() % image.frames());
        if (image.source() == known && frame == shownFrame && less == halved) {
            return;
        }
        if (image.frames() <= 1 && (long) image.width() * image.height() > LARGE) {
            if (coming == null && !room()) {
                return; // asked again at the next frame
            }
            int smaller = less;
            if (coming != null) {
                coming.cancel(false);
            } else {
                WORKING.add(this);
            }
            comingWidth = Math.max(1, image.width() >> less);
            comingHeight = Math.max(1, image.height() >> less);
            asked = System.nanoTime();
            coming = MAKER.submit(() -> levels(image, smaller));
        } else {
            drop();
            int size = image.width() * image.height() * 4;
            upload(image.width(), image.height(), blendermine.core.scene.Films.encoded(image) ? blendermine.core.scene.Films.frame(image, frame)
                    : frame == 0 ? image.pixels() : image.pixels().slice(frame * size, size));
        }
        known = image.source();
        halved = less;
        shownFrame = frame;
    }

    /** What nobody has looked at since it was asked for gives its place back. */
    private static boolean room() {
        long now = System.nanoTime();
        for (ImageTexture one : List.copyOf(WORKING)) {
            if (one.coming.isDone() && now - one.asked > PATIENCE) {
                one.drop();
            }
        }
        return WORKING.size() < AT_ONCE;
    }

    private void drop() {
        if (coming != null) {
            coming.cancel(false);
            coming = null;
            known = null;
            WORKING.remove(this);
        }
    }

    private void arrive() {
        if (coming == null || !coming.isDone() || System.nanoTime() < next) {
            return;
        }
        byte[][] levels = null;
        try {
            levels = coming.get();
        } catch (InterruptedException | ExecutionException | CancellationException e) {
            blendermine.BlenderMine.LOG.warn("An image of the scene cannot be read", e); // not asked again: the object keeps its plain colour
        }
        coming = null;
        WORKING.remove(this);
        if (levels == null) {
            return;
        }
        next = System.nanoTime() + APART;
        make(comingWidth, comingHeight, levels.length);
        ByteBuffer direct = MemoryUtil.memAlloc(levels[0].length);
        try {
            CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
            for (int i = 0; i < levels.length; i++) {
                direct.clear();
                direct.put(levels[i]).flip();
                encoder.writeToTexture(texture, direct, i, 0, 0, 0, Math.max(1, width >> i), Math.max(1, height >> i));
            }
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    private static byte[][] levels(SceneModel.Texture image, int smaller) {
        int w = image.width(), h = image.height();
        byte[] level = new byte[w * h * 4];
        image.pixels().get(0, level);
        for (int i = 0; i < smaller; i++) {
            level = half(level, w, h);
            w = Math.max(1, w / 2);
            h = Math.max(1, h / 2);
        }
        byte[][] out = new byte[count(w, h)][];
        for (int i = 0; i < out.length; i++) {
            out[i] = level;
            if (i + 1 < out.length) {
                level = half(level, w, h);
                w = Math.max(1, w / 2);
                h = Math.max(1, h / 2);
            }
        }
        return out;
    }

    private static int count(int w, int h) {
        return 32 - Integer.numberOfLeadingZeros(Math.min(w, h));
    }

    /** Of a film. */
    private int shownFrame;

    /** Numbers rather than an image: no smaller versions of it. */
    void update(int w, int h, ByteBuffer pixels) {
        drop();
        known = null;
        upload(w, h, pixels, 1);
    }

    /** An image like the others, with its smaller versions. */
    void image(int w, int h, ByteBuffer pixels) {
        drop();
        known = null;
        upload(w, h, pixels);
    }

    private void upload(int w, int h, ByteBuffer pixels) {
        upload(w, h, pixels, count(w, h));
    }

    private void make(int w, int h, int levels) {
        if (texture == null || w != width || h != height) {
            release();
            width = w;
            height = h;
            texture = RenderSystem.getDevice().createTexture(() -> "Blender image", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, w, h, 1, levels);
            view = RenderSystem.getDevice().createTextureView(texture);
        }
    }

    private void upload(int w, int h, ByteBuffer pixels, int levels) {
        make(w, h, levels);
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        byte[] level = new byte[w * h * 4];
        pixels.get(0, level);
        ByteBuffer direct = MemoryUtil.memAlloc(level.length);
        try {
            for (int i = 0; i < levels; i++) {
                direct.clear();
                direct.put(level, 0, w * h * 4).flip();
                encoder.writeToTexture(texture, direct, i, 0, 0, 0, w, h);
                if (i + 1 < levels) {
                    level = half(level, w, h);
                    w = Math.max(1, w / 2);
                    h = Math.max(1, h / 2);
                }
            }
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    /** The colours weighted by their opacity: the hidden colour of a transparent pixel does not bleed. */
    private static byte[] half(byte[] in, int w, int h) {
        int nw = Math.max(1, w / 2), nh = Math.max(1, h / 2);
        byte[] out = new byte[nw * nh * 4];
        for (int y = 0; y < nh; y++) {
            int y0 = Math.min(h - 1, y * 2) * w, y1 = Math.min(h - 1, y * 2 + 1) * w;
            for (int x = 0; x < nw; x++) {
                int x0 = Math.min(w - 1, x * 2), x1 = Math.min(w - 1, x * 2 + 1);
                int[] from = {(y0 + x0) * 4, (y0 + x1) * 4, (y1 + x0) * 4, (y1 + x1) * 4};
                int alpha = 0, r = 0, g = 0, b = 0;
                for (int o : from) {
                    int a = (in[o + 3] & 255) + 1;
                    alpha += a;
                    r += (in[o] & 255) * a;
                    g += (in[o + 1] & 255) * a;
                    b += (in[o + 2] & 255) * a;
                }
                int o = (y * nw + x) * 4;
                out[o] = (byte) (r / alpha);
                out[o + 1] = (byte) (g / alpha);
                out[o + 2] = (byte) (b / alpha);
                out[o + 3] = (byte) (alpha / 4 - 1);
            }
        }
        return out;
    }

    /** One white pixel. */
    static ImageTexture white() {
        ImageTexture texture = new ImageTexture();
        texture.upload(1, 1, ByteBuffer.wrap(new byte[] {-1, -1, -1, -1}));
        return texture;
    }

    @Override
    public void close() {
        drop();
        known = null;
        release();
    }

    private void release() {
        if (texture != null) {
            view.close();
            texture.close();
            texture = null;
            view = null;
        }
    }
}
