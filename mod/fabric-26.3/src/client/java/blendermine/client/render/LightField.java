package blendermine.client.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * The light of the blocks around one object, so that a wall is bright near a torch and dark at its other end. The shader
 * of the scenes reads it from a small image: the layers of the box next to each other, under a first row that says where
 * the box is. Full blocks have no light of their own and do not count: the faces that touch them stay as bright as the rest.
 */
final class LightField implements AutoCloseable {
    /** Beyond, a cell is more than one block. */
    private static final int MAX_CELLS = 16_384, MAX_SIDE = 250, HEADER = 4;
    private static final int PERIOD = 10;
    private static ImageTexture none;

    private final ImageTexture image = new ImageTexture();
    private int x0, y0, z0, nx, ny, nz, step;
    /** Block light, sky light (0 to 15) and how much of the cell is open (0 to 255), cell after cell: x, then y, then z. */
    private byte[] cells = new byte[0];
    private long due = Long.MIN_VALUE;
    private boolean even = true;
    /** Raised when the light changes. */
    int version;

    /** What to give to the shader of an object that has none. */
    static ImageTexture none() {
        if (none == null) {
            none = new ImageTexture();
            none.update(HEADER, 1, ByteBuffer.wrap(new byte[HEADER * 4]));
        }
        return none;
    }

    ImageTexture image() {
        return even ? none() : image;
    }

    /** The same light everywhere around the object. */
    boolean even() {
        return even;
    }

    /** Looked up twice a second, and when the object goes to other blocks. */
    void update(ClientLevel level, float[] center, float[] half, Matrix4f pose, double ox, double oy, double oz, int salt) {
        Vector3f middle = pose.transformPosition(center[0], center[1], center[2], new Vector3f());
        float hx = Math.abs(pose.m00()) * half[0] + Math.abs(pose.m10()) * half[1] + Math.abs(pose.m20()) * half[2];
        float hy = Math.abs(pose.m01()) * half[0] + Math.abs(pose.m11()) * half[1] + Math.abs(pose.m21()) * half[2];
        float hz = Math.abs(pose.m02()) * half[0] + Math.abs(pose.m12()) * half[1] + Math.abs(pose.m22()) * half[2];
        double x = ox + middle.x, y = oy + middle.y, z = oz + middle.z;
        if (!(hx + hy + hz < 4000)) { // not a number, or larger than what is loaded
            even = true;
            return;
        }
        int size = 1, ax, ay, az, sx, sy, sz;
        while (true) { // the corner is on the grid of the cells: the light does not swim when the object moves
            ax = Math.floorDiv((int) Math.floor(x - hx - size), size);
            ay = Math.floorDiv((int) Math.floor(y - hy - size), size);
            az = Math.floorDiv((int) Math.floor(z - hz - size), size);
            sx = Math.floorDiv((int) Math.floor(x + hx + size), size) - ax + 1;
            sy = Math.floorDiv((int) Math.floor(y + hy + size), size) - ay + 1;
            sz = Math.floorDiv((int) Math.floor(z + hz + size), size) - az + 1;
            if ((long) sx * sy * sz <= MAX_CELLS && Math.max(sx, Math.max(sy, sz)) <= MAX_SIDE) {
                break;
            }
            size++;
        }
        long time = level.getGameTime();
        boolean moved = ax * size != x0 || ay * size != y0 || az * size != z0 || sx != nx || sy != ny || sz != nz || size != step;
        if (!moved && time < due && due - time <= PERIOD) {
            return;
        }
        due = time + PERIOD - Math.floorMod(time + salt, PERIOD);
        byte[] now = new byte[sx * sy * sz * 3];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int points = Math.min(size, 2), i = 0, first = -1;
        boolean same = true;
        for (int cz = 0; cz < sz; cz++) {
            for (int cy = 0; cy < sy; cy++) {
                for (int cx = 0; cx < sx; cx++, i += 3) {
                    int block = 0, sky = 0, open = 0;
                    for (int p = 0; p < points * points * points; p++) {
                        pos.set((ax + cx) * size + p % points * (size / 2), (ay + cy) * size + p / points % points * (size / 2),
                                (az + cz) * size + p / points / points * (size / 2));
                        if (!level.getBlockState(pos).isSolidRender()) {
                            int light = LightCoordsUtil.getLightCoords(level, pos);
                            block += LightCoordsUtil.block(light);
                            sky += LightCoordsUtil.sky(light);
                            open++;
                        }
                    }
                    if (open > 0) {
                        now[i] = (byte) Math.round(block * 17F / open); // 0 to 255
                        now[i + 1] = (byte) Math.round(sky * 17F / open);
                        now[i + 2] = (byte) (255 * open / (points * points * points));
                        int both = now[i] & 255 | (now[i + 1] & 255) << 8;
                        same &= first < 0 || both == first;
                        first = both;
                    }
                }
            }
        }
        if (!moved && Arrays.equals(now, cells)) {
            return;
        }
        x0 = ax * size;
        y0 = ay * size;
        z0 = az * size;
        nx = sx;
        ny = sy;
        nz = sz;
        step = size;
        cells = now;
        even = same;
        version++;
        if (!even) {
            image.update(Math.max(HEADER, nx * ny), nz + 1, pixels());
        }
    }

    private ByteBuffer pixels() {
        int width = Math.max(HEADER, nx * ny);
        ByteBuffer out = ByteBuffer.allocate(width * (nz + 1) * 4).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(x0).putInt(y0).putInt(z0).put((byte) nx).put((byte) ny).put((byte) nz).put((byte) step);
        for (int z = 0, i = 0; z < nz; z++) {
            out.position((z + 1) * width * 4);
            for (int k = 0; k < nx * ny; k++, i += 3) {
                out.put(cells[i]).put(cells[i + 1]).put((byte) 0).put(cells[i + 2]);
            }
        }
        return out.position(0);
    }

    /**
     * As the shader does: the light at a place of the world, between the cells around.
     *
     * @param out the block light, then the sky light, from 0 to 240; left as it is where everything is a full block
     */
    void sample(double x, double y, double z, float[] out) {
        if (even) {
            return;
        }
        double px = (x - x0) / step - 0.5, py = (y - y0) / step - 0.5, pz = (z - z0) / step - 0.5;
        int ix = (int) Math.floor(px), iy = (int) Math.floor(py), iz = (int) Math.floor(pz);
        float block = 0, sky = 0, total = 0;
        for (int k = 0; k < 8; k++) {
            int dx = k & 1, dy = k >> 1 & 1, dz = k >> 2;
            int i = (Math.clamp(iz + dz, 0, nz - 1) * ny + Math.clamp(iy + dy, 0, ny - 1)) * nx + Math.clamp(ix + dx, 0, nx - 1);
            float weight = (float) (Math.abs(1 - dx - (px - ix)) * Math.abs(1 - dy - (py - iy)) * Math.abs(1 - dz - (pz - iz))) * (cells[i * 3 + 2] & 255) / 255F;
            block += weight * (cells[i * 3] & 255);
            sky += weight * (cells[i * 3 + 1] & 255);
            total += weight;
        }
        if (total > 0.02F) {
            out[0] = block / total * 240 / 255;
            out[1] = sky / total * 240 / 255;
        }
    }

    @Override
    public void close() {
        image.close();
    }
}
