package blendermine.client.mixin;

import blendermine.client.render.Ambiance;
import blendermine.client.render.ColorLights;
import blendermine.client.render.GameView;
import blendermine.client.render.LampShadows;
import blendermine.client.render.ObjectShadows;
import blendermine.client.render.SceneRenderer;
import blendermine.client.render.Surfaces;
import blendermine.client.render.Views;
import blendermine.client.render.WaterRenderer;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.oit.OitRenderPassProvider;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Blender scenes are drawn in the solid pass, after the entities. When Blender draws the world, the terrain is not. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow
    private GpuSampler chunkLayerSampler;
    @Shadow
    @Final
    private TextureManager textureManager;

    /** Of the photo mode. */
    @Unique
    private org.joml.Matrix4f blendermine$projection;
    @Unique
    private net.minecraft.client.renderer.state.level.CameraRenderState blendermine$camera;

    @Inject(method = "submitFeatures", at = @At("HEAD"))
    private void blendermine$prepare(LevelRenderState state, SubmitNodeCollector collector, boolean outline, CallbackInfo ci) {
        SceneRenderer.INSTANCE.prepare(state.cameraRenderState); // uploads are forbidden inside a pass
        blendermine.client.render.SceneItems.listing = true;
        blendermine.client.Ropes.draw((LevelRenderer) (Object) this);
        blendermine.client.render.Fills.submit(state.cameraRenderState, collector);
        blendermine$projection = blendermine.client.PhotoMode.active() ? new org.joml.Matrix4f(state.cameraRenderState.projectionMatrix) : null;
        if (blendermine.client.render.Realm.active() != null) {
            return; // what these keep is about the world of the player
        }
        WaterRenderer.INSTANCE.prepare(state.cameraRenderState);
        blendermine.client.render.Debris.INSTANCE.submit(state.cameraRenderState, collector);
        Ambiance.INSTANCE.prepare(state.cameraRenderState);
        ColorLights.INSTANCE.prepare(state.cameraRenderState);
        LampShadows.INSTANCE.prepare(state.cameraRenderState);
    }

    @Inject(method = "submitFeatures", at = @At("TAIL"))
    private void blendermine$prepared(LevelRenderState state, SubmitNodeCollector collector, boolean outline, CallbackInfo ci) {
        blendermine.client.render.SceneItems.listing = false;
        SceneRenderer.INSTANCE.finish(state.cameraRenderState);
        blendermine$camera = state.cameraRenderState;
    }

    /** The sections stay around the player, and sorted for the player, while the world is drawn for a mirror. */
    @Inject(method = {"repositionCamera", "scheduleTranslucentSectionResort"}, at = @At("HEAD"), cancellable = true)
    private void blendermine$stay(CallbackInfo ci) {
        if (Views.now() != null && Views.now().realm() == null) {
            ci.cancel();
        }
    }

    @Inject(method = "executeSolid", at = @At("TAIL"))
    private void blendermine$draw(ChunkSectionsToRender chunks, FeatureRenderDispatcher.PreparedFrame frame, RenderPass pass, CallbackInfo ci) {
        SceneRenderer.INSTANCE.draw(pass);
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void blendermine$objects(CallbackInfo ci) {
        SceneRenderer.INSTANCE.drawAfterShaders();
        LampShadows.INSTANCE.drawAfterShaders();
        ColorLights.INSTANCE.drawAfterShaders();
        Surfaces.INSTANCE.draw(); // with a shader pack: without one, it is done already
        Views.INSTANCE.drawOver(blendermine$shaders());
        WaterRenderer.INSTANCE.drawAfterShaders();
        Surfaces.INSTANCE.drawWhole();
        Views.INSTANCE.drawCover();
        if (blendermine$camera != null && Views.now() == null) {
            SceneRenderer.INSTANCE.drawHand(blendermine$camera, true);
        }
        if (blendermine.client.render.Realm.active() == null) {
            Ambiance.INSTANCE.drawPost();
        }
        if (blendermine$projection != null) {
            blendermine.client.render.Lens.draw(blendermine$projection);
            blendermine.client.PhotoMode.drawn(Minecraft.getInstance().gameRenderer.mainRenderTarget());
        }
    }

    /** The water of Blender needs the picture of what is behind it: the pass ends, and goes on after the water. */
    @WrapOperation(method = "lambda$addMainPass$0", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;executeClassicTransparency(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private void blendermine$water(LevelRenderer self, ChunkSectionsToRender chunks, FeatureRenderDispatcher.PreparedFrame frame, RenderPass pass, Operation<Void> transparency) {
        if (!WaterRenderer.INSTANCE.any() && !ObjectShadows.INSTANCE.any() && !ColorLights.INSTANCE.any() && !LampShadows.INSTANCE.any() && !Surfaces.INSTANCE.any() || blendermine$shaders()) {
            transparency.call(self, chunks, frame, pass);
            return;
        }
        pass.close();
        ObjectShadows.INSTANCE.draw();
        LampShadows.INSTANCE.draw();
        ColorLights.INSTANCE.draw();
        Surfaces.INSTANCE.draw(); // last: what a mirror shows is not in the shadow of its own side
        Views.INSTANCE.drawOver(true);
        WaterRenderer.INSTANCE.draw(frame::executeWaterMask);
        SceneRenderer.INSTANCE.drawAfterWater();
        Surfaces.INSTANCE.drawWhole();
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        try (RenderPass rest = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Main, after water", main.getColorTextureView(), Optional.empty(),
                main.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(rest);
            transparency.call(self, chunks, frame, rest);
        }
    }

    @Inject(method = "executeOit", at = @At("HEAD"))
    private void blendermine$waterBeforeOit(ChunkSectionsToRender chunks, FeatureRenderDispatcher.PreparedFrame frame, CallbackInfo ci) {
        if (!blendermine$shaders()) {
            ObjectShadows.INSTANCE.draw();
            LampShadows.INSTANCE.draw();
            ColorLights.INSTANCE.draw();
            Surfaces.INSTANCE.draw(); // last: what a mirror shows is not in the shadow of its own side
            Views.INSTANCE.drawOver(true);
            WaterRenderer.INSTANCE.draw(frame::executeWaterMask);
            SceneRenderer.INSTANCE.drawAfterWater();
            Surfaces.INSTANCE.drawWhole();
        }
    }

    @Unique
    private static boolean blendermine$shaders() {
        return WaterRenderer.INSTANCE.waits();
    }

    @Inject(method = "addMainPass", at = @At("HEAD"))
    private void blendermine$terrain(FrameGraphBuilder frame, FeatureRenderDispatcher.PreparedFrame features, GpuBufferSlice fog, ChunkSectionsToRender chunks,
                                     boolean consistentDepth, CallbackInfo ci) {
        GameView.INSTANCE.terrain(chunks);
    }

    /** The sky of Blender is added to what is there: nothing. Only here: the same colour is the fog of Sodium. */
    @ModifyArg(method = "lambda$render$0", index = 1, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;clearColorAndDepthTextures(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V"))
    private org.joml.Vector4fc blendermine$clear(org.joml.Vector4fc color) {
        return GameView.INSTANCE.hidesSky() ? new org.joml.Vector4f(0, 0, 0, color.w()) : color;
    }

    /** Just before the main pass. */
    @Inject(method = "prepareTranslucents", at = @At("TAIL"))
    private void blendermine$compose(CallbackInfo ci) {
        GameView.INSTANCE.compose(chunkLayerSampler, textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView());
    }

    @WrapWithCondition(method = {"executeSolid", "executeClassicTransparency"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
    private boolean blendermine$terrainIsThere(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, RenderPass pass, GpuSampler sampler, GpuTextureView atlas,
                                               boolean wireframe) {
        return !GameView.INSTANCE.active();
    }

    @WrapWithCondition(method = "executeOit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderOit(Lcom/mojang/renderpearl/api/textures/GpuSampler;Lnet/minecraft/client/renderer/oit/OitStage;Lnet/minecraft/client/renderer/oit/OitRenderPassProvider$Parameters;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private boolean blendermine$waterIsThere(ChunkSectionsToRender chunks, GpuSampler sampler, OitStage stage, OitRenderPassProvider.Parameters parameters,
                                             GpuTextureView atlas, GpuTextureView lightmap) {
        return !GameView.INSTANCE.active();
    }
}
