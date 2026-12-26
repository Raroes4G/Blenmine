package blendermine.client.mixin;

import blendermine.client.render.SceneItems;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A scene of Blender in the hand is drawn as those of the world are. */
@Mixin(FirstPersonHandsAndItemsRenderer.class)
public abstract class FirstPersonHandsMixin {
    @Inject(method = "submitHandsWithItems", at = @At("HEAD"))
    private void blendermine$begin(CallbackInfo ci) {
        SceneItems.beginHand();
    }

    @Inject(method = "submitHandsWithItems", at = @At("RETURN"))
    private void blendermine$end(CallbackInfo ci) {
        SceneItems.hand = false;
    }
}
