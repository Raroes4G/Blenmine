package blendermine.mixin;

import blendermine.solid.Solids;
import blendermine.water.Waters;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public abstract class EntityMixin {
    @Shadow
    private Vec3 collide(Vec3 movement) {
        throw new AssertionError();
    }

    @ModifyReturnValue(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;", at = @At(value = "RETURN", ordinal = 1))
    private Vec3 blendermine$stick(Vec3 movement, Vec3 wanted) {
        return Solids.stick((Entity) (Object) this, wanted, movement);
    }

    /** A seat on a Blender object is where the object is, not where the last packet said. */
    @Inject(method = "positionRider(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity$MoveFunction;)V", at = @At("HEAD"), cancellable = true)
    private void blendermine$seat(Entity rider, Entity.MoveFunction move, CallbackInfo ci) {
        Entity self = (Entity) (Object) this;
        double[] seat = Solids.seat(self);
        if (seat != null) {
            Vec3 feet = rider.getVehicleAttachmentPoint(self);
            move.accept(rider, seat[0] - feet.x, seat[1] - feet.y, seat[2] - feet.z);
            if (seat[3] != 0 && rider.isLocalInstanceAuthoritative()) {
                rider.setYRot(rider.getYRot() + (float) seat[3]);
                rider.setYHeadRot(rider.getYRot());
            }
            ci.cancel();
        }
    }

    @Unique
    private int blendermine$pushed = -1;

    /** Some entities ask twice in a tick. */
    @Inject(method = "updateFluidInteraction", at = @At("RETURN"))
    private void blendermine$water(CallbackInfoReturnable<Boolean> ci) {
        Entity self = (Entity) (Object) this;
        if (blendermine$pushed != self.tickCount) {
            blendermine$pushed = self.tickCount;
            Waters.push(self);
        }
    }

    /** An animated object takes along what stands on it, before it moves by itself. */
    @Inject(method = "baseTick", at = @At("HEAD"))
    private void blendermine$carry(CallbackInfo ci) {
        Entity self = (Entity) (Object) this;
        float[] turn = new float[1];
        Vec3 moved = Solids.carry(self, turn);
        if (moved != null) {
            self.setPos(self.position().add(collide(moved)));
            self.setYRot(self.getYRot() + turn[0]);
        }
    }
}
