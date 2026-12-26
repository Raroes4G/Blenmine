package blendermine.client.bridge;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;

/** Vertices the game would have drawn, kept: position, uv, colour (0xRRGGBB). */
final class Capture implements VertexConsumer {
    final List<float[]> corners = new ArrayList<>();
    private float[] now;

    int color() {
        return corners.isEmpty() ? 0 : (int) now[5];
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        now = new float[] {x, y, z, 0, 0, 0xFFFFFF};
        corners.add(now);
        return this;
    }

    @Override
    public VertexConsumer setColor(int r, int g, int b, int a) {
        now[5] = r << 16 | g << 8 | b;
        return this;
    }

    @Override
    public VertexConsumer setColor(int argb) {
        now[5] = argb & 0xFFFFFF;
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        now[3] = u;
        now[4] = v;
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv3(float u, float v) {
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        return this;
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        return this;
    }
}
