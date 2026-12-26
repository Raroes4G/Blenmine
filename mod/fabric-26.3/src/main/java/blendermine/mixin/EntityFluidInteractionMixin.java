package blendermine.mixin;

import blendermine.water.Waters;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityFluidInteraction;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Water with waves is as high as they are, where the entity is. */
@Mixin(EntityFluidInteraction.class)
public abstract class EntityFluidInteractionMixin {
    /** Below 0 where the water is as Minecraft made it. */
    @Unique
    private double blendermine$height = -1;
    @Unique
    private boolean blendermine$eyes;

    @Inject(method = "update", at = @At("RETURN"), cancellable = true)
    private void blendermine$waves(Entity entity, boolean ignoreCurrent, CallbackInfoReturnable<Boolean> ci) {
        if (entity.getFluidInteractionBox() != null && Waters.dry(entity)) { // in something closed: the water is around it
            blendermine$height = 0;
            blendermine$eyes = false;
            ci.setReturnValue(false);
            return;
        }
        Waters.Surface surface = entity.getFluidInteractionBox() == null ? null : Waters.bath(entity);
        blendermine$height = surface == null ? -1 : Waters.height(surface, entity);
        blendermine$eyes = blendermine$height > 0 && entity.getEyeY() <= surface.y();
        if (blendermine$height > 0) {
            ci.setReturnValue(true);
        }
    }

    @Unique
    private static boolean blendermine$water(TagKey<Fluid> fluid) {
        return fluid == FluidTags.WATER || fluid == FluidTags.ENTITY_FLOATABLE;
    }

    @Inject(method = "getFluidHeight", at = @At("RETURN"), cancellable = true)
    private void blendermine$height(TagKey<Fluid> fluid, CallbackInfoReturnable<Double> ci) {
        if (blendermine$height >= 0 && blendermine$water(fluid)) {
            ci.setReturnValue(blendermine$height);
        }
    }

    @Inject(method = "isEyeInFluid", at = @At("RETURN"), cancellable = true)
    private void blendermine$eyes(TagKey<Fluid> fluid, CallbackInfoReturnable<Boolean> ci) {
        if (blendermine$height >= 0 && blendermine$water(fluid)) {
            ci.setReturnValue(blendermine$eyes);
        }
    }
}
