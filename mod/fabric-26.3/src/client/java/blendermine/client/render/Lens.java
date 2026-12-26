package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.PhotoMode;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.util.Optional;
import java.util.function.DoubleConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.BindGroupLayouts;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** What the lens of the photo mode does to the picture: what is nearer or farther than the focus is blurred, as by a real one. */
public final class Lens {
    private static final RenderPipeline BLUR = pipeline("BLUR"), MEASURE = pipeline("MEASURE");

    private static RenderPipeline pipeline(String what) {
        return RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/lens_" + what.toLowerCase(java.util.Locale.ROOT)))
                .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
                .withVertexShader("core/screenquad").withFragmentShader(BlenderMine.id("core/lens")).withShaderDefine(what)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withColorTargetState(ColorTargetState.DEFAULT).build();
    }

    private static TextureTarget copy, one;
    private static boolean failed;

    private Lens() {}

    /** @param projection of the picture that is there */
    static Matrix4f back(Matrix4f projection) {
        Matrix4f back = new Matrix4f(projection).invert();
        if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
            back.mul(new Matrix4f().translation(0, 0, -1).scale(1, 1, 2)); // the depth is read between 0 and 1
        }
        return back;
    }

    /** Once the world is drawn, before the interface. Outside of any pass. */
    public static void draw(Matrix4f projection) {
        PhotoMode.Settings s = PhotoMode.settings();
        if (failed || s == null || Views.now() != null || Picture.now() != null) {
            return;
        }
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try {
            if (s.measure() != null) {
                measure(main, projection, s.measureX(), s.measureY(), s.measure());
                PhotoMode.measured();
            }
            if (s.aperture() <= 0 && s.exposure() == 0) {
                return;
            }
            if (copy == null || copy.width != main.width || copy.height != main.height || copy.getColorTexture().getFormat() != main.getColorTexture().getFormat()) {
                if (copy != null) {
                    copy.destroyBuffers();
                }
                copy = new TextureTarget("Blenmine photo", main.width, main.height, main.getColorTexture().getFormat(), null);
            }
            copy.copyColorFrom(main);
            // a sensor 24 mm high, and a block is a metre: how wide a point is on the picture, for a height of 1
            double length = 12 / Math.tan(Math.toRadians(s.fov()) / 2), wide = s.aperture() <= 0 ? 0 : length * length / s.aperture() / 24;
            GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(back(projection),
                    new Vector4f((float) s.focus(), (float) wide, (float) length / 1000, (float) Math.pow(2, s.exposure())),
                    new Vector3f((float) main.width / main.height, 0, 0), new Matrix4f());
            quad(main, BLUR, uniforms, copy.getColorTextureView(), main);
        } catch (RuntimeException e) {
            BlenderMine.LOG.error("The lens of the photo mode does not work", e);
            failed = true;
        }
    }

    private static void quad(RenderTarget into, RenderPipeline pipeline, GpuBufferSlice uniforms, com.mojang.renderpearl.api.textures.GpuTextureView color, RenderTarget depth) {
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Photo lens", into.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", uniforms);
            pass.setUniform("Sampler0", color, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.setUniform("Sampler1", depth.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.draw(3, 1, 0, 0);
        }
    }

    /** How far what is at a place of the picture is, whatever it is. */
    private static void measure(RenderTarget main, Matrix4f projection, double x, double y, DoubleConsumer then) {
        if (one == null) {
            one = new TextureTarget("Blenmine photo focus", 1, 1, GpuFormat.RGBA8_UNORM, null);
        }
        if (copy == null) {
            copy = new TextureTarget("Blenmine photo", main.width, main.height, main.getColorTexture().getFormat(), null);
        }
        GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(back(projection), new Vector4f((float) x, (float) (1 - y), 0, 0), new Vector3f(), new Matrix4f());
        quad(one, MEASURE, uniforms, copy.getColorTextureView(), main);
        Screenshot.takeScreenshot(one, image -> {
            try (image) {
                int c = image.getPixel(0, 0);
                then.accept(((c >> 16 & 255) + (c >> 8 & 255) / 255.0 + (c & 255) / 255.0 / 255.0) * 4); // up to a kilometre
            }
        });
    }
}
