package blendermine.client.mixin;

import blendermine.client.render.Realm;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What is on the other side of a portal does not go as far as the world of the player. */
@Mixin(Options.class)
public abstract class OptionsMixin {
    @Inject(method = "getEffectiveRenderDistance", at = @At("HEAD"), cancellable = true)
    private void blendermine$near(CallbackInfoReturnable<Integer> ci) {
        if (Realm.active() != null) {
            ci.setReturnValue(Realm.DISTANCE);
        }
    }
}
