package blendermine.mixin;

import blendermine.water.Waters;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Some water can be breathed. A creature with the look of a scene is as big as the scene, if it says so. */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
    @ModifyReturnValue(method = "getDimensions", at = @At("RETURN"))
    private net.minecraft.world.entity.EntityDimensions blendermine$look(net.minecraft.world.entity.EntityDimensions dimensions, net.minecraft.world.entity.Pose pose) {
        LivingEntity self = (LivingEntity) (Object) this;
        float[] box = self.level() == null ? null : blendermine.Hitboxes.of(self);
        return box == null || pose == net.minecraft.world.entity.Pose.SLEEPING ? dimensions : net.minecraft.world.entity.EntityDimensions.scalable(box[0], box[1])
                .withEyeHeight(box[1] * 0.85F).scale(self.getScale());
    }

    @ModifyReturnValue(method = "canBreatheUnderwater", at = @At("RETURN"))
    private boolean blendermine$breathes(boolean can) {
        return can || Waters.breathable((Entity) (Object) this);
    }
}
