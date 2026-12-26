package blendermine.client.mixin;

import blendermine.client.bridge.WorldFeed;
import blendermine.client.render.Views;
import blendermine.client.render.WaterRenderer;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.SectionPos;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What Minecraft draws again, Blender gets again. */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorMixin {
    @Shadow
    @Final
    private LevelRenderer levelRenderer;

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("HEAD"))
    private void blendermine$changed(int x, int y, int z, boolean byPlayer, CallbackInfo ci) {
        if (blendermine.client.render.Realm.active() != null) {
            return; // of another world
        }
        WorldFeed.INSTANCE.changed(x, y, z);
        WaterRenderer.INSTANCE.changed(x, y, z);
        blendermine.client.render.LampShadows.INSTANCE.changed(x, y, z);
    }

    /** A mirror sees other sections than the player; and it does not move the world that is kept around the player. */
    @Inject(method = "applyFrustum", at = @At("HEAD"), cancellable = true)
    private void blendermine$view(Frustum frustum, CallbackInfo ci) {
        if (Views.now() != null) {
            Views.sections(levelRenderer, frustum);
            ci.cancel();
        }
    }

    @WrapWithCondition(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/SectionUpdateTracker;repositionCamera(Lnet/minecraft/core/SectionPos;)V"))
    private boolean blendermine$stay(SectionUpdateTracker tracker, SectionPos pos) {
        return Views.now() == null || Views.now().realm() != null;
    }

    /** Creatures move: they are not in what the objects mirror, which is a little late. */
    @Inject(method = "extractVisibleEntities", at = @At("HEAD"), cancellable = true)
    private void blendermine$alone(CallbackInfo ci) {
        if (Views.around()) {
            ci.cancel();
        }
    }

    @Inject(method = "shouldShowEntityOutlines", at = @At("HEAD"), cancellable = true)
    private static void blendermine$noOutline(CallbackInfoReturnable<Boolean> ci) {
        if (Views.now() != null) {
            ci.setReturnValue(false);
        }
    }

    @Inject(method = "allChanged", at = @At("HEAD"))
    private void blendermine$everything(CallbackInfo ci) {
        if (blendermine.client.render.Realm.active() == null) {
            WaterRenderer.INSTANCE.reload();
        }
    }
}
