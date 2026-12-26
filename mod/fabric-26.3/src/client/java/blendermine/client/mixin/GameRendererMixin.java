package blendermine.client.mixin;

import blendermine.client.BlenderMineClient;
import blendermine.client.render.GameView;
import blendermine.client.render.Picture;
import blendermine.client.render.Views;
import blendermine.client.render.WaterRenderer;
import blendermine.client.screen.BlenderScreen;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    /** The start of every frame. The world is not drawn behind a Blender that covers it: the GPU has one 3D view to draw, not two. */
    @ModifyVariable(method = "extract", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean blendermine$frame(boolean drawLevel) {
        if (Picture.now() != null || Views.now() != null) {
            return true;
        }
        BlenderMineClient.frame();
        return drawLevel && !BlenderScreen.hidesWorld();
    }

    /** Mirrors and screens first: they are in the picture of this frame. */
    @Inject(method = "extract", at = @At("HEAD"))
    private void blendermine$views(DeltaTracker delta, boolean drawLevel, CallbackInfo ci) {
        if (drawLevel && Picture.now() == null) {
            Views.INSTANCE.render(delta);
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void blendermine$drawn(CallbackInfo ci) {
        blendermine.client.SceneInfos.frame();
        blendermine.client.render.Portals.INSTANCE.ended();
        if (BlenderMineClient.drawn != null) {
            BlenderMineClient.drawn.run();
        }
    }

    /** Nor does it have an interface; the one of the game keeps its size meanwhile, and Blender's windows with it. */
    @WrapWithCondition(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/Gui;extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V"))
    private boolean blendermine$noInterface(Gui gui, DeltaTracker delta, boolean level, boolean resources) {
        return Picture.now() == null && Views.now() == null;
    }

    /** A render of Blender has no hand, nor a cutscene. */
    @Inject(method = "render3dHud", at = @At("HEAD"), cancellable = true)
    private void blendermine$noHand(CallbackInfo ci) {
        if (Picture.now() != null || Views.now() != null || blendermine.client.Cutscenes.playing()) {
            ci.cancel();
        }
    }

    /** What a scene of Blender in the hand looks like, with all its materials. With a shader pack, it comes after the pack. */
    @Inject(method = "renderItemInHand", at = @At("TAIL"))
    private void blendermine$hand(CameraRenderState camera, net.minecraft.client.renderer.state.level.PlayerRenderState player,
                                  com.mojang.renderpearl.api.textures.GpuTextureView depth, CallbackInfo ci) {
        blendermine.client.render.SceneRenderer.INSTANCE.drawHand(camera, false);
    }

    /** The projection of this frame is final. */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;setProjectionMatrix(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lcom/mojang/blaze3d/ProjectionType;)V", ordinal = 0))
    private void blendermine$view(CallbackInfo ci, @Local(ordinal = 0) Matrix4f projection, @Local(ordinal = 0) CameraRenderState camera, @Local(ordinal = 0) float partial) {
        GameView.INSTANCE.begin(camera, projection, partial);
        WaterRenderer.INSTANCE.begin(projection, partial);
    }
}
