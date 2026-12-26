package blendermine.mixin;

import blendermine.solid.MeshHit;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Projectile.class)
public abstract class ProjectileMixin {
    /** There is only air where a Blender object is, and yet something was hit. */
    @ModifyExpressionValue(method = "hitTargetOrDeflectSelf", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;isAir()Z"))
    private boolean blendermine$mesh(boolean air, @Local(argsOnly = true) HitResult hit) {
        if (air && hit instanceof MeshHit) {
            blendermine.server.Nature.projectile((Projectile) (Object) this, hit.getLocation());
        }
        return air && !(hit instanceof MeshHit);
    }
}
