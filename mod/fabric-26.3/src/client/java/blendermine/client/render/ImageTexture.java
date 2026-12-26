package blendermine.client.render;

import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;

/** An image of a Blender material on the GPU, with its mip levels. */
final class ImageTexture implements AutoCloseable {
    private GpuTexture texture;
    private GpuTextureView view;
    private int revision = -1, width, height;

    GpuTextureView view() {
        return view;
    }

    GpuTexture texture() {
        return texture;
    }

    void update(SceneModel.Texture image) {
        int frame = image.frames() <= 1 ? 0 : (int) (System.nanoTime() / 1e9 * image.fps() % image.frames());
        if (image.revision() != revision || frame != shownFrame) {
            revision = image.revision();
            shownFrame = frame;
            int size = image.width() * image.height() * 4;
            upload(image.width(), image.height(), blendermine.core.scene.Films.encoded(image) ? blendermine.core.scene.Films.frame(image, frame)
                    : frame == 0 ? image.pixels() : image.pixels().slice(frame * size, size));
        }
    }

    /** Of a film. */
    private int shownFrame;

    /** Numbers rather than an image: no smaller versions of it. */
    void update(int w, int h, ByteBuffer pixels) {
        upload(w, h, pixels, 1);
    }

    /** An image like the others, with its smaller versions. */
    void image(int w, int h, ByteBuffer pixels) {
        upload(w, h, pixels);
    }

    private void upload(int w, int h, ByteBuffer pixels) {
        upload(w, h, pixels, 32 - Integer.numberOfLeadingZeros(Math.min(w, h)));
    }

    private void upload(int w, int h, ByteBuffer pixels, int levels) {
        if (texture == null || w != width || h != height) {
            close();
            width = w;
            height = h;
            texture = RenderSystem.getDevice().createTexture(() -> "Blender image", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, w, h, 1, levels);
            view = RenderSystem.getDevice().createTextureView(texture);
        }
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
        if (texture != null) {
            view.close();
            texture.close();
            texture = null;
        }
    }
}
