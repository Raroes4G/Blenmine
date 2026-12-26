package blendermine.client.mixin;

import blendermine.client.render.WaterRenderer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The water that a scene of Blender changes is drawn by {@link WaterRenderer}. */
@Mixin(FluidRenderer.class)
public abstract class FluidRendererMixin {
    @Inject(method = "tesselate", at = @At("HEAD"), cancellable = true)
    private void blendermine$water(BlockAndTintGetter level, BlockPos pos, FluidRenderer.Output output, BlockState block, FluidState fluid, CallbackInfo ci) {
        if (fluid.is(FluidTags.WATER) && WaterRenderer.hides(pos) && (!(level instanceof RenderSectionRegionAccessor region) || WaterRenderer.of(region.blendermine$level()))) {
            ci.cancel();
        }
    }
}
