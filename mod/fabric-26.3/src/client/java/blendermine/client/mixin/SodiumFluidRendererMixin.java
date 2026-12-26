package blendermine.client.mixin;

import blendermine.client.render.WaterRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The same as {@link FluidRendererMixin} where Sodium builds the sections; by name, since the mod does without it. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.fabric.render.FluidRendererImpl", remap = false)
public abstract class SodiumFluidRendererMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void blendermine$water(@Coerce Object level, BlockState block, FluidState fluid, BlockPos pos, BlockPos offset, @Coerce Object sorting, @Coerce Object buffers,
                                   CallbackInfo ci) {
        if (fluid.is(FluidTags.WATER) && WaterRenderer.hides(pos)) {
            ci.cancel();
        }
    }
}
