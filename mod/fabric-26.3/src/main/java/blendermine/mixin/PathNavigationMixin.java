package blendermine.mixin;

import blendermine.core.solid.Triangles;
import blendermine.solid.Solids;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PathNavigation.class)
public abstract class PathNavigationMixin {
    @Shadow
    @Final
    protected Level level;

    /** A mob jumps when the next place is too high: that is the height of the mesh, not of the block. */
    @ModifyReturnValue(method = "getGroundY", at = @At("RETURN"))
    private double blendermine$ground(double blocks, Vec3 target) {
        double mesh = Solids.floor(level, target.x, target.y, target.z);
        return Double.isNaN(mesh) ? blocks : level.getBlockState(BlockPos.containing(target).below()).isAir() ? mesh : Math.max(mesh, blocks);
    }

    /** Mobs may go for a walk on it. */
    @ModifyReturnValue(method = "isStableDestination", at = @At("RETURN"))
    private boolean blendermine$stable(boolean stable, BlockPos pos) {
        return stable || Solids.cell(level, pos.getX(), pos.getY(), pos.getZ()) == Triangles.Cell.GROUND;
    }
}
