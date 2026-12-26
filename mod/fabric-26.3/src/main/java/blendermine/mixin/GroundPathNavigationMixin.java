package blendermine.mixin;

import blendermine.solid.Solids;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GroundPathNavigation.class)
public abstract class GroundPathNavigationMixin extends PathNavigation {
    private GroundPathNavigationMixin(Mob mob, Level level) {
        super(mob, level);
    }

    /** Someone on a Blender object is not in the air: the way goes up to them, not under them. */
    @Inject(method = "findSurfacePosition", at = @At("HEAD"), cancellable = true)
    private void blendermine$surface(LevelChunk chunk, BlockPos target, int reach, CallbackInfoReturnable<BlockPos> ci) {
        if (chunk.getBlockState(target).isAir()) {
            BlockPos surface = Solids.surface(level, target);
            if (surface != null) {
                ci.setReturnValue(surface);
            }
        }
    }
}
