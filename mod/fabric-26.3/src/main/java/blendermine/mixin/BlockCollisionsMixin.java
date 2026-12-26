package blendermine.mixin;

import blendermine.server.Portals;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** A wall behind a portal does not stop who goes through the portal. */
@Mixin(BlockCollisions.class)
public abstract class BlockCollisionsMixin {
    @Shadow
    @Final
    private AABB box;

    @WrapOperation(method = "computeNext", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/shapes/CollisionContext;getCollisionShape(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/CollisionGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;"))
    private VoxelShape blendermine$portal(CollisionContext context, BlockState state, CollisionGetter getter, BlockPos pos, Operation<VoxelShape> original) {
        VoxelShape shape = original.call(context, state, getter, pos);
        return getter instanceof Level level ? Portals.Holes.cut(level, pos, shape, box) : shape;
    }
}
