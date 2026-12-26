package blendermine.mixin;

import blendermine.solid.MeshShape;
import blendermine.solid.Solids;
import blendermine.water.Waters;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;

/** A solid Blender object holds whoever moves as a boat does. */
@Mixin(Level.class)
public abstract class LevelMixin implements LevelAccessor {
    @Override
    public List<VoxelShape> getEntityCollisions(Entity source, AABB area) {
        List<VoxelShape> shapes = LevelAccessor.super.getEntityCollisions(source, area);
        MeshShape mesh = Solids.shape((Level) (Object) this, source, area);
        if (mesh != null) {
            shapes = new ArrayList<>(shapes);
            shapes.add(mesh);
        }
        List<VoxelShape> water = Waters.floor((Level) (Object) this, source, area);
        if (!water.isEmpty()) {
            shapes = new ArrayList<>(shapes);
            shapes.addAll(water);
        }
        return shapes;
    }

    /** Arrows stop on it, mobs do not see through it. The crosshair of the player still reaches the blocks behind. */
    @Override
    public BlockHitResult clip(ClipContext context) {
        BlockHitResult blocks = LevelAccessor.super.clip(context);
        ClipContext.Block kind = ((ClipContextAccessor) context).blendermine$block();
        return kind == ClipContext.Block.COLLIDER || kind == ClipContext.Block.VISUAL
                ? Solids.clip((Level) (Object) this, context.getFrom(), context.getTo(), blocks) : blocks;
    }
}
