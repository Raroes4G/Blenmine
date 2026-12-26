package blendermine.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GameRenderer.class)
public interface GameRendererAccessor {
    @Accessor("globalSettingsUniform")
    GlobalSettingsUniform blendermine$globals();

    @Accessor("fogRenderer")
    net.minecraft.client.renderer.fog.FogRenderer blendermine$fog();

    @Accessor("lightmapRenderStateExtractor")
    net.minecraft.client.renderer.LightmapRenderStateExtractor blendermine$lights();

    @Accessor("lightmap")
    net.minecraft.client.renderer.Lightmap blendermine$lightmap();

    @Accessor("hudProjection")
    net.minecraft.client.renderer.Projection blendermine$hud();

    @org.spongepowered.asm.mixin.gen.Invoker("bobHurt")
    void blendermine$bobHurt(net.minecraft.client.renderer.state.level.CameraRenderState camera, com.mojang.blaze3d.vertex.PoseStack pose);

    @org.spongepowered.asm.mixin.gen.Invoker("bobView")
    void blendermine$bobView(net.minecraft.client.renderer.state.level.CameraRenderState camera, com.mojang.blaze3d.vertex.PoseStack pose);

    /** Where the world is drawn, for a moment. */
    @Mutable
    @Accessor("mainRenderTarget")
    void blendermine$main(RenderTarget target);
}
