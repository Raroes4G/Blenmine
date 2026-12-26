package blendermine.mixin;

import blendermine.solid.Solids;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.level.pathfinder.AmphibiousNodeEvaluator;
import net.minecraft.world.level.pathfinder.FlyNodeEvaluator;
import net.minecraft.world.level.pathfinder.SwimNodeEvaluator;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A wall may be thinner than a block: no way goes through it. A narrow mob may pass beside its middle; who swims too. */
@Mixin({WalkNodeEvaluator.class, FlyNodeEvaluator.class, SwimNodeEvaluator.class, AmphibiousNodeEvaluator.class})
public abstract class WalkNodeEvaluatorMixin extends NodeEvaluator {
    @ModifyReturnValue(method = "getNeighbors", at = @At("RETURN"))
    private int blendermine$walls(int count, Node[] neighbors, Node from) {
        int kept = 0;
        for (int i = 0; i < count; i++) {
            Node to = neighbors[i];
            double y = Math.max(from.y, to.y) + (mob.isInWater() ? 0.3 : 0.55);
            // beside the middle, as far as the mob fits: across the way it goes
            double side = Math.max(0, 0.5 - mob.getBbWidth() / 2 - 0.02), dx = to.x - from.x, dz = to.z - from.z, length = Math.max(1e-6, Math.hypot(dx, dz));
            double sx = -dz / length * side, sz = dx / length * side;
            for (double k : new double[] {0, 1, -1}) {
                if (!Solids.walled(mob.level(), new Vec3(from.x + 0.5 + sx * k, y, from.z + 0.5 + sz * k), new Vec3(to.x + 0.5 + sx * k, y, to.z + 0.5 + sz * k))) {
                    neighbors[kept++] = to;
                    break;
                }
                if (side <= 0) {
                    break;
                }
            }
        }
        return kept;
    }
}
