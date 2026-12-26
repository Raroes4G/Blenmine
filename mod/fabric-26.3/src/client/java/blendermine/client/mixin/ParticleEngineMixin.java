package blendermine.client.mixin;

import blendermine.client.render.Realm;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The particles are those of the world of the player: none of them is on the other side of a portal. */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Inject(method = "extract", at = @At("HEAD"), cancellable = true)
    private void blendermine$elsewhere(CallbackInfo ci) {
        if (Realm.active() != null) {
            ci.cancel();
        }
    }
}
