package blendermine.mixin;

import blendermine.solid.MeshShape;
import blendermine.solid.Solids;
import blendermine.water.Waters;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The checks of the server on what players do. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {
    /** Standing on a Blender object is not flying, nor is being on a high wave. */
    @ModifyReturnValue(method = "noBlocksAround", at = @At("RETURN"))
    private boolean blendermine$floating(boolean alone, Entity entity) {
        AABB under = entity.getBoundingBox().inflate(0.0625).expandTowards(0, -0.55, 0);
        return alone && Solids.shape(entity.level(), entity, under) == null && Waters.floor(entity.level(), entity, under).isEmpty() && !Waters.afloat(entity);
    }

    /** Going through a mesh is refused, unless the player was in it already. */
    @WrapOperation(method = "isEntityCollidingWithAnythingNew", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"))
    private boolean blendermine$mesh(VoxelShape shape, VoxelShape old, BooleanOp op, Operation<Boolean> original) {
        if (shape instanceof MeshShape mesh) {
            AABB before = old.bounds();
            return mesh.touches(before);
        }
        return original.call(shape, old, op);
    }
}
