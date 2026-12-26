package blendermine.solid;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** What a projectile or a look meets is a Blender object. The block is the one this place is in, most often air. */
public final class MeshHit extends BlockHitResult {
    MeshHit(Vec3 place, Vec3 normal) {
        super(place, Direction.getApproximateNearest(normal.x, normal.y, normal.z), BlockPos.containing(place.add(normal.scale(1e-3))), false);
    }
}
