package blendermine.client.mixin;

import blendermine.client.bridge.WorldFeed;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LeavesBlock.class)
public abstract class LeavesBlockMixin {
    @Inject(method = "skipRendering", at = @At("HEAD"), cancellable = true)
    private void blendermine$hidden(BlockState state, BlockState neighbour, Direction side, CallbackInfoReturnable<Boolean> ci) {
        if (WorldFeed.hidesLeaves() && neighbour.getBlock() instanceof LeavesBlock) {
            ci.setReturnValue(true);
        }
    }
}
