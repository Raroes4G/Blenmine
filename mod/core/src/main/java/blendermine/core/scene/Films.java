package blendermine.core.scene;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.WeakHashMap;
import javax.imageio.ImageIO;

/**
 * Films on objects, kept as one JPEG per image (see {@code films.py}): the blob starts with where each one starts (frames + 1
 * little-endian ints, from the end of that table), then the JPEGs. An image is unpacked when it is shown.
 */
public final class Films {
    private Films() {}

    public static boolean encoded(SceneModel.Texture texture) {
        return texture.source() != null && "jpeg".equals(texture.source().string("encoding"));
    }

    /** RGBA8, bottom row first, of one image of the film; black if it cannot be read. */
    public static ByteBuffer frame(ByteBuffer blob, int frames, int index, int width, int height) {
        ByteBuffer out = ByteBuffer.allocate(width * height * 4);
        try {
            ByteBuffer table = blob.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            int base = (frames + 1) * 4, from = table.getInt(index * 4), to = table.getInt(index * 4 + 4);
            byte[] jpeg = new byte[to - from];
            blob.get(base + from, jpeg);
            java.awt.image.BufferedImage image = ImageIO.read(new ByteArrayInputStream(jpeg));
            if (image == null) {
                return out;
            }
            int w = Math.min(width, image.getWidth()), h = Math.min(height, image.getHeight());
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                image.getRGB(0, image.getHeight() - 1 - y, w, 1, row, 0, w);
                for (int x = 0; x < w; x++) {
                    int o = (y * width + x) * 4, argb = row[x];
                    out.put(o, (byte) (argb >> 16)).put(o + 1, (byte) (argb >> 8)).put(o + 2, (byte) argb).put(o + 3, (byte) -1);
                }
            }
        } catch (IOException | RuntimeException e) {
            // a broken image is black
        }
        return out;
    }

    private static final Map<SceneModel.Texture, Object[]> LAST = new WeakHashMap<>();

    /** The image shown at this moment, unpacked once for each change of image. */
    public static synchronized ByteBuffer frame(SceneModel.Texture texture, int index) {
        Object[] last = LAST.get(texture);
        if (last != null && (int) last[0] == index) {
            return (ByteBuffer) last[1];
        }
        ByteBuffer image = frame(texture.source().blob(), texture.frames(), index, texture.width(), texture.height());
        LAST.put(texture, new Object[] {index, image});
        return image;
    }
}
