package blendermine.mixin;

import blendermine.solid.Solids;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(WalkNodeEvaluator.class)
public abstract class WalkFloorMixin extends NodeEvaluator {
    /** How high the ground is decides whether a mob can jump there. */
    @ModifyReturnValue(method = "getFloorLevel(Lnet/minecraft/core/BlockPos;)D", at = @At("RETURN"))
    private double blendermine$floor(double blocks, BlockPos pos) {
        double mesh = Solids.floor(mob.level(), pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        return mesh > blocks ? mesh : blocks;
    }
}
