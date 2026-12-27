package blendermine.core.scene;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * What a scene looks like, small: for the menu of the scenes. Drawn by the processor, away from the game, so it needs neither
 * Blender nor a place in the world. {@link #of} takes what it needs of the scene at once; {@link #draw} may take its time.
 */
public final class Portrait {
    private static final int MOST = 12_000_000; // corners: a second or two

    private record Part(ByteBuffer data, int first, int count, float[] matrix, SceneModel.Material material, SceneModel.Texture image) {}

    private final List<Part> parts = new ArrayList<>();
    private final float[] low = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, high = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};

    private Portrait() {}

    /** On the thread that the scene belongs to. */
    public static Portrait of(SceneModel model) {
        Portrait portrait = new Portrait();
        int corners = 0;
        for (SceneModel.Instance instance : model.instances()) {
            SceneModel.Mesh mesh = model.mesh(instance.mesh());
            if (mesh == null || mesh.corners() < 3 || instance.matrix()[15] == 0 || (corners += mesh.corners()) > MOST) {
                continue;
            }
            for (SceneModel.Range range : mesh.ranges()) {
                SceneModel.Material material = model.material(range.material());
                SceneModel.Texture image = material == null || material.texture().isEmpty() ? null : model.texture(material.texture());
                portrait.parts.add(new Part(mesh.data(), range.first(), range.count(), instance.matrix(), material, image));
            }
        }
        return portrait;
    }

    public boolean empty() {
        return parts.isEmpty();
    }

    /** ARGB, the top row first; seen from the front, a little from the right and from above. Transparent around. */
    public int[] draw(int width, int height) {
        int big = 2; // each pixel is four
        int w = width * big, h = height * big;
        int[] color = new int[w * h];
        float[] depth = new float[w * h];
        java.util.Arrays.fill(depth, -Float.MAX_VALUE);
        double turn = Math.toRadians(32), tilt = Math.toRadians(24);
        float ct = (float) Math.cos(turn), st = (float) Math.sin(turn), cp = (float) Math.cos(tilt), sp = (float) Math.sin(tilt);
        float[] p = new float[3];
        for (Part part : parts) {
            for (int i = part.first; i < part.first + part.count; i++) {
                place(part, i, ct, st, cp, sp, p);
                for (int k = 0; k < 3; k++) {
                    low[k] = Math.min(low[k], p[k]);
                    high[k] = Math.max(high[k], p[k]);
                }
            }
        }
        if (low[0] > high[0]) {
            return new int[width * height];
        }
        float size = Math.min(w * 0.92F / Math.max(high[0] - low[0], 1e-4F), h * 0.92F / Math.max(high[1] - low[1], 1e-4F));
        float mx = (low[0] + high[0]) / 2, my = (low[1] + high[1]) / 2;
        float[] a = new float[3], b = new float[3], c = new float[3];
        for (int pass = 0; pass < 2; pass++) { // what one sees through comes after the rest
            for (Part part : parts) {
                float[] tint = part.material == null ? new float[] {0.8F, 0.8F, 0.8F, 1} : part.material.color();
                boolean through = part.material != null && (part.material.blend() || part.material.finish().transmission() > 0.5F);
                if (through != (pass == 1)) {
                    continue;
                }
                float glow = part.material == null ? 0 : Math.max(part.material.emission()[0], Math.max(part.material.emission()[1], part.material.emission()[2]));
                ByteBuffer pixels = part.image == null ? null : part.image.pixels();   // for as long as this part is drawn
                for (int i = part.first; i + 2 < part.first + part.count; i += 3) {
                    place(part, i, ct, st, cp, sp, a);
                    place(part, i + 1, ct, st, cp, sp, b);
                    place(part, i + 2, ct, st, cp, sp, c);
                    for (float[] q : new float[][] {a, b, c}) {
                        q[0] = (q[0] - mx) * size + w / 2F;
                        q[1] = h / 2F - (q[1] - my) * size;
                    }
                    triangle(part, pixels, i, a, b, c, tint, through ? Math.min(tint[3], 0.45F) : 1, glow, w, h, color, depth, size);
                }
            }
        }
        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int sa = 0, r = 0, g = 0, bl = 0;
                for (int k = 0; k < big * big; k++) {
                    int v = color[(y * big + k / big) * w + x * big + k % big], alpha = v >>> 24;
                    sa += alpha;
                    r += (v >> 16 & 255) * alpha;
                    g += (v >> 8 & 255) * alpha;
                    bl += (v & 255) * alpha;
                }
                out[y * width + x] = sa == 0 ? 0 : sa / (big * big) << 24 | r / sa << 16 | g / sa << 8 | bl / sa;
            }
        }
        return out;
    }

    /** x to the right, y up, z towards the eyes. */
    private static void place(Part part, int corner, float ct, float st, float cp, float sp, float[] out) {
        int o = corner * SceneModel.CORNER;
        float x = part.data.getFloat(o), y = part.data.getFloat(o + 4), z = part.data.getFloat(o + 8);
        float[] m = part.matrix;
        float wx = m[0] * x + m[1] * y + m[2] * z + m[3], wy = m[4] * x + m[5] * y + m[6] * z + m[7], wz = m[8] * x + m[9] * y + m[10] * z + m[11];
        float right = wx * ct + wy * st, near = wx * st - wy * ct; // Blender's front is towards -Y
        out[0] = right;
        out[1] = wz * cp - near * sp;
        out[2] = near * cp + wz * sp;
    }

    private static void triangle(Part part, ByteBuffer pixels, int first, float[] a, float[] b, float[] c, float[] tint, float opacity, float glow, int w, int h, int[] color, float[] depth, float size) {
        float area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
        if (Math.abs(area) < 1e-6F) {
            return;
        }
        int x0 = Math.max(0, (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0])))), x1 = Math.min(w - 1, (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
        int y0 = Math.max(0, (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1])))), y1 = Math.min(h - 1, (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
        // the side of the triangle, whichever is seen, and the light on it: from above, the left and the eyes
        float ux = (b[0] - a[0]) / size, uy = -(b[1] - a[1]) / size, uz = b[2] - a[2], vx = (c[0] - a[0]) / size, vy = -(c[1] - a[1]) / size, vz = c[2] - a[2];
        float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        l = nz < 0 ? -l : l;
        float light = l == 0 ? 1 : Math.clamp(0.42F + 0.62F * Math.max(0, (-0.35F * nx + 0.75F * ny + 0.55F * nz) / l) + glow * 0.6F, 0, 1.15F);
        ByteBuffer d = part.data;
        int oa = first * SceneModel.CORNER, ob = oa + SceneModel.CORNER, oc = ob + SceneModel.CORNER;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                float px = x + 0.5F, py = y + 0.5F;
                float wb = ((px - a[0]) * (c[1] - a[1]) - (py - a[1]) * (c[0] - a[0])) / area, wc = ((b[0] - a[0]) * (py - a[1]) - (b[1] - a[1]) * (px - a[0])) / area, wa = 1 - wb - wc;
                if (wa < -1e-4F || wb < -1e-4F || wc < -1e-4F) {
                    continue;
                }
                float z = wa * a[2] + wb * b[2] + wc * c[2];
                int at = y * w + x;
                if (z <= depth[at]) {
                    continue;
                }
                float r = 0, g = 0, bl = 0;
                for (int k = 0; k < 3; k++) {
                    int o = (k == 0 ? oa : k == 1 ? ob : oc) + 24;
                    float much = (k == 0 ? wa : k == 1 ? wb : wc) / 255;
                    r += (d.get(o) & 255) * much;
                    g += (d.get(o + 1) & 255) * much;
                    bl += (d.get(o + 2) & 255) * much;
                }
                float alpha = opacity;
                if (part.image != null) {
                    float u = wa * d.getFloat(oa + 12) + wb * d.getFloat(ob + 12) + wc * d.getFloat(oc + 12), v = wa * d.getFloat(oa + 16) + wb * d.getFloat(ob + 16) + wc * d.getFloat(oc + 16);
                    int ix = Math.min((int) ((u - Math.floor(u)) * part.image.width()), part.image.width() - 1), iy = Math.min((int) ((v - Math.floor(v)) * part.image.height()), part.image.height() - 1);
                    int o = (iy * part.image.width() + ix) * 4;
                    if ((pixels.get(o + 3) & 255) < 100) {
                        continue;
                    }
                    r *= (pixels.get(o) & 255) / 255F;
                    g *= (pixels.get(o + 1) & 255) / 255F;
                    bl *= (pixels.get(o + 2) & 255) / 255F;
                }
                if (alpha >= 1) {
                    depth[at] = z;
                }
                int ir = shade(r * tint[0], light), ig = shade(g * tint[1], light), ib = shade(bl * tint[2], light), old = color[at], oldAlpha = old >>> 24;
                if (alpha < 1 && oldAlpha > 0) {
                    ir = (int) (ir * alpha + (old >> 16 & 255) * (1 - alpha));
                    ig = (int) (ig * alpha + (old >> 8 & 255) * (1 - alpha));
                    ib = (int) (ib * alpha + (old & 255) * (1 - alpha));
                }
                color[at] = Math.max(oldAlpha, (int) (Math.min(1, alpha) * 255)) << 24 | ir << 16 | ig << 8 | ib;
            }
        }
    }

    private static int shade(float c, float light) {
        return Math.clamp(Math.round(c * light * 255), 0, 255);
    }
}
