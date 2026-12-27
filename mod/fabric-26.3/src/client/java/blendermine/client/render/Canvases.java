package blendermine.client.render;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import java.util.HashMap;
import java.util.Map;

/**
 * A picture to draw in, one for each size it is asked in. The world is drawn several times in a frame, larger for the screen and smaller for
 * the mirrors and the reflections: a single picture made again each time its size changes keeps the graphics driver busy with giving and
 * taking back hundreds of megabytes a second.
 */
final class Canvases {
    private static final long KEPT = 3_000_000_000L;

    private record Size(int width, int height, GpuFormat format) {}

    private static final class Canvas {
        TextureTarget target;
        long used;
    }

    private final Map<Size, Canvas> canvases = new HashMap<>();
    private final String name;
    private final boolean depth;
    /** How many were made since the start: for the tests. */
    static int made;

    Canvases(String name, boolean depth) {
        this.name = name;
        this.depth = depth;
    }

    TextureTarget of(int width, int height, GpuFormat format) {
        long now = System.nanoTime();
        Canvas canvas = canvases.get(new Size(width, height, format));
        if (canvas == null) {
            canvases.values().removeIf(old -> {
                boolean gone = now - old.used > KEPT; // not one of this frame, nor of those the graphics card still draws
                if (gone) {
                    old.target.destroyBuffers();
                }
                return gone;
            });
            canvas = new Canvas();
            canvas.target = new TextureTarget(name, width, height, format, depth ? GpuFormat.D32_FLOAT : null);
            canvases.put(new Size(width, height, format), canvas);
            made++;
        }
        canvas.used = now;
        return canvas.target;
    }
}
