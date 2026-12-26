package blendermine.mixin;

import blendermine.solid.MeshHit;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An arrow in a Blender object falls when the object leaves, as it does when a block is broken. */
@Mixin(AbstractArrow.class)
public abstract class AbstractArrowMixin {
    @Unique
    private boolean blendermine$inMesh;

    @Shadow
    private boolean shouldFall() {
        throw new AssertionError();
    }

    @Shadow
    private void startFalling() {
        throw new AssertionError();
    }

    @Inject(method = "onHitBlock", at = @At("HEAD"))
    private void blendermine$hit(BlockHitResult hit, CallbackInfo ci) {
        blendermine$inMesh = hit instanceof MeshHit;
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void blendermine$fall(CallbackInfo ci) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        if (blendermine$inMesh && !self.level().isClientSide() && self.tickCount % 4 == 0 && shouldFall()) {
            blendermine$inMesh = false;
            startFalling();
        }
    }
}
