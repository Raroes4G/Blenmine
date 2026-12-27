package blendermine.client.render;

import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.texture.AbstractTexture;

/**
 * The image of a material for a shader pack, and what the packs that read LabPBR look for next to it: how smooth the surface
 * is, whether it is metal, how much it glows. Each material has its own, since Iris finds the surface by the image.
 *
 * <p>LabPBR, the {@code _s} image: red, 1 - roughness; green, the reflectance, 230 and over for metals (255: the colour is
 * that of the image); alpha, the glow, 255 for none. The {@code _n} image is flat: Blender's normal maps are not sent.
 */
final class SurfaceImage implements AutoCloseable {
    /** What Iris knows the image by. */
    static final class Painted extends AbstractTexture {
        private int width, height;
        private ByteBuffer surface;
        private com.mojang.renderpearl.api.textures.GpuTexture known;

        private void show(ImageTexture image) {
            texture = known = image.texture();
            textureView = image.view();
            sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, true);
        }

        @Override
        public void close() {} // the image is not ours
    }

    /** Belongs to Iris once it has it. */
    private static final class Made extends AbstractTexture {
        Made(int width, int height, ByteBuffer pixels) {
            ImageTexture image = new ImageTexture();
            image.image(width, height, pixels);
            texture = image.texture();
            textureView = image.view();
            sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, true);
        }
    }

    private static final ByteBuffer FLAT = ByteBuffer.wrap(new byte[] {(byte) 128, (byte) 128, -1, -1});
    /** How many Iris has asked for: for the tests. */
    static int given;

    private final ImageTexture image = new ImageTexture();
    private final Painted painted = new Painted();
    private SceneModel.Material shown;
    private int shownSurface = -1;
    private boolean plain;

    static void link() {
        IrisLink.surfaces(Painted.class, (texture, to) -> {
            Painted one = (Painted) texture;
            if (one.surface != null) {
                to.accept(new Made(1, 1, FLAT.duplicate()), new Made(one.width, one.height, one.surface.duplicate()));
                given++;
            }
        });
    }

    /** @param surface the image of roughness (red) and metal (green), or null when the numbers say it all */
    GpuTextureView update(SceneModel.Material material, SceneModel.Texture colors, SceneModel.Texture surface, int most) {
        if (colors != null) {
            image.update(colors, most);
            if (image.view() == null) {
                return null; // on its way
            }
            plain = false;
        } else if (!plain) {
            image.image(1, 1, ByteBuffer.wrap(new byte[] {-1, -1, -1, -1}));
            plain = true;
        }
        int revision = surface == null ? -1 : surface.revision();
        boolean other = painted.known != image.texture();
        if (shown != material || revision != shownSurface || other) {
            if (shown == null || other || revision != shownSurface || material.roughness() != shown.roughness() || material.metallic() != shown.metallic()
                    || !java.util.Arrays.equals(material.emission(), shown.emission())) {
                write(material, surface, most);
                painted.show(image);
                painted.getTexture(); // Iris learns that this image is of this kind
                IrisLink.forget(image.texture());
            }
            shown = material;
            shownSurface = revision;
        }
        return image.view();
    }

    private void write(SceneModel.Material material, SceneModel.Texture surface, int most) {
        float[] glow = material.emission();
        float glows = Math.max(glow[0], Math.max(glow[1], glow[2]));
        byte alpha = glows > 0.02F ? (byte) Math.round(glows * 254) : (byte) 255;
        int less = 0;
        while (surface != null && Math.max(surface.width(), surface.height()) >> less > most) {
            less++;
        }
        int width = surface == null ? 1 : Math.max(1, surface.width() >> less), height = surface == null ? 1 : Math.max(1, surface.height() >> less);
        ByteBuffer out = ByteBuffer.allocate(width * height * 4), pixels = surface == null ? null : surface.pixels();
        for (int i = 0; i < width * height; i++) {
            int from = surface == null ? 0 : (((i / width) << less) * surface.width() + ((i % width) << less)) * 4;
            float rough = material.roughness() * (surface == null ? 1 : (pixels.get(from) & 255) / 255F);
            float metal = material.metallic() * (surface == null ? 1 : (pixels.get(from + 1) & 255) / 255F);
            out.put((byte) Math.round(Math.clamp(1 - rough, 0, 1) * 255)).put(metal > 0.5F ? (byte) 255 : (byte) 10).put((byte) 0).put(alpha);
        }
        painted.width = width;
        painted.height = height;
        painted.surface = out.flip();
    }

    @Override
    public void close() {
        image.close();
    }
}
