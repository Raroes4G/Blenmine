package blendermine.mixin;

import blendermine.core.solid.Triangles;
import blendermine.solid.Solids;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.SwimNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Fish, squids and dolphins look for their way around the Blender objects under water too. */
@Mixin(SwimNodeEvaluator.class)
public abstract class SwimNodeEvaluatorMixin extends NodeEvaluator {
    @ModifyReturnValue(method = "getPathType", at = @At("RETURN"))
    private PathType blendermine$mesh(PathType type, PathfindingContext context, int x, int y, int z) {
        if (type == PathType.BLOCKED || mob == null || !Solids.any(mob.level())) {
            return type;
        }
        return Solids.cell(mob.level(), x, y, z, mob.getBbWidth()) == Triangles.Cell.BLOCKED ? PathType.BLOCKED : type;
    }
}
