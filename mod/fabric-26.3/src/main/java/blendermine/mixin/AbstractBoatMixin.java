package blendermine.mixin;

import blendermine.water.Leaning;
import blendermine.water.Waters;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Boats ride the waves, lean with them and are carried by them. */
@Mixin(AbstractBoat.class)
public abstract class AbstractBoatMixin implements Leaning {
    @Unique
    private double[] blendermine$lean = Waters.LEVEL, blendermine$leanBefore = Waters.LEVEL;

    @Override
    public double[] blendermine$lean(float partial) {
        double[] a = blendermine$leanBefore, b = blendermine$lean;
        return new double[] {a[0] + (b[0] - a[0]) * partial, a[1] + (b[1] - a[1]) * partial};
    }

    /** Only who looks needs to know: for Minecraft, a boat stays level. */
    @Inject(method = "tick", at = @At("TAIL"))
    private void blendermine$leans(CallbackInfo ci) {
        Entity self = (Entity) (Object) this;
        if (self.level().isClientSide()) {
            blendermine$leanBefore = blendermine$lean;
            blendermine$lean = Waters.lean(self, blendermine$lean);
        }
    }

    @Inject(method = "floatBoat", at = @At("TAIL"))
    private void blendermine$sails(CallbackInfo ci) {
        Waters.sail((Entity) (Object) this);
    }

    @Shadow
    private double waterLevel;

    @Inject(method = "isUnderwater", at = @At("HEAD"), cancellable = true)
    private void blendermine$under(CallbackInfoReturnable<AbstractBoat.Status> ci) {
        Entity self = (Entity) (Object) this;
        Waters.Surface surface = Waters.under(self);
        if (surface != null) {
            // a crest that goes over it does not sink it
            ci.setReturnValue(Waters.sunk(surface, self) ? AbstractBoat.Status.UNDER_WATER : null);
        }
    }

    @Inject(method = "checkInWater", at = @At("HEAD"), cancellable = true)
    private void blendermine$in(CallbackInfoReturnable<Boolean> ci) {
        Entity self = (Entity) (Object) this;
        Waters.Surface surface = Waters.under(self);
        if (surface != null) {
            waterLevel = Math.min(surface.y(), self.getY() + self.getBbHeight() * 2.5);
            ci.setReturnValue(self.getBoundingBox().minY < surface.y());
        }
    }

    @Inject(method = "getWaterLevelAbove", at = @At("HEAD"), cancellable = true)
    private void blendermine$level(CallbackInfoReturnable<Float> ci) {
        Waters.Surface surface = Waters.under((Entity) (Object) this);
        if (surface != null) {
            ci.setReturnValue((float) surface.y());
        }
    }
}
