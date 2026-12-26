package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.core.session.Surface;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.BindGroupLayouts;

/** A window of Blender on Minecraft's GPU. */
public final class SurfaceTexture implements AutoCloseable {
    /** Draws a window as it is: the pipelines of the game drop the pixels whose alpha is zero. */
    public static final RenderPipeline PIPELINE = RenderPipeline.builder().withLocation(BlenderMine.id("pipeline/window"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withVertexShader("core/position_tex_color").withFragmentShader(BlenderMine.id("core/window"))
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR).withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(ColorTargetState.DEFAULT).build();

    private GpuTexture texture;
    private GpuTextureView view;
    private int width, height;

    /** Takes the latest frame, if there is a new one. */
    public boolean update(Surface surface) {
        if (surface == null || !surface.acquire()) {
            return false;
        }
        if (texture == null || width != surface.width() || height != surface.height()) {
            close();
            width = surface.width();
            height = surface.height();
            texture = RenderSystem.getDevice().createTexture(() -> "Blender window", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, width, height, 1, 1);
            view = RenderSystem.getDevice().createTextureView(texture);
        }
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture, surface.pixels(), 0, 0, 0, 0, width, height);
        return true;
    }

    /** Null before the first frame. Bottom row first. */
    public GpuTextureView view() {
        return view;
    }

    @Override
    public void close() {
        if (texture != null) {
            view.close();
            texture.close();
            texture = null;
            view = null;
        }
    }
}
