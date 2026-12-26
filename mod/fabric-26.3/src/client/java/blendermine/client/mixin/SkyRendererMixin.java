package blendermine.client.mixin;

import blendermine.client.render.Ambiance;
import blendermine.client.render.GameView;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While Blender draws the world, the sky is in its image; near a scene that brings its World, that is the sky. */
@Mixin(SkyRenderer.class)
public abstract class SkyRendererMixin {
    @Shadow
    @Final
    private RenderTarget renderTarget;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void blendermine$world(GpuBufferSlice fog, SkyRenderState state, CallbackInfo ci) {
        if (Ambiance.INSTANCE.drawSky(renderTarget)) {
            ci.cancel();
        }
    }

    /** On the edge of a zone of ambience, some of each. */
    @Inject(method = "render", at = @At("TAIL"))
    private void blendermine$some(GpuBufferSlice fog, SkyRenderState state, CallbackInfo ci) {
        Ambiance.INSTANCE.drawSomeSky(renderTarget);
    }

    @Inject(method = {"renderSkyDisc", "renderDarkDisc", "renderSunriseAndSunset", "renderEndSky"}, at = @At("HEAD"), cancellable = true)
    private void blendermine$sky(CallbackInfo ci) {
        if (GameView.INSTANCE.hidesSky()) {
            ci.cancel();
        }
    }

    @Inject(method = "renderSunMoonAndStars", at = @At("HEAD"), cancellable = true)
    private void blendermine$sun(CallbackInfo ci) {
        if (GameView.INSTANCE.hidesSun()) {
            ci.cancel();
        }
    }
}
