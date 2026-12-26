package blendermine.mixin;

import blendermine.water.Waters;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Water that spreads slowly, or not at all: it tries again later. */
@Mixin(FlowingFluid.class)
public abstract class FlowingFluidMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void blendermine$slow(ServerLevel level, BlockPos pos, BlockState block, FluidState fluid, CallbackInfo ci) {
        if (fluid.is(FluidTags.WATER)) {
            if (blendermine.server.Tanks.holds(level, pos)) {
                ci.cancel(); // of a lock: it has one height
                return;
            }
            float flow = Waters.flow(level, pos);
            if (flow < 1 && level.getRandom().nextFloat() >= flow) {
                level.scheduleTick(pos, fluid.getType(), flow <= 0 ? 40 : 5);
                ci.cancel();
            }
        }
    }

    /** A gate of Blender is closed. */
    @ModifyReturnValue(method = "canPassThroughWall", at = @At("RETURN"))
    private static boolean blendermine$gate(boolean passes, Direction direction, BlockGetter level, BlockPos from, BlockState state, BlockPos to, BlockState there) {
        return passes && !blendermine.server.Tanks.blocked(level, from, to);
    }
}
