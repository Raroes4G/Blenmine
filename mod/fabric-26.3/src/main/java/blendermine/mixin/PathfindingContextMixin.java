package blendermine.mixin;

import blendermine.core.solid.Triangles;
import blendermine.solid.Solids;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** For a mob that looks for its way, a Blender object is made of blocks: some are in the way, some are walked on. */
@Mixin(PathfindingContext.class)
public abstract class PathfindingContextMixin {
    /** Null when there is nothing solid. */
    @Unique
    private Level blendermine$level;
    @Unique
    private final Long2ObjectMap<Triangles.Cell> blendermine$cells = new Long2ObjectOpenHashMap<>();

    @Unique
    private double blendermine$width = 0.6;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void blendermine$begin(CollisionGetter level, Mob mob, CallbackInfo ci) {
        blendermine$level = Solids.any(mob.level()) ? mob.level() : null;
        blendermine$width = mob.getBbWidth();
    }

    @ModifyReturnValue(method = "getPathTypeFromState", at = @At("RETURN"))
    private PathType blendermine$mesh(PathType type, int x, int y, int z) {
        if (blendermine$level == null) {
            return type;
        }
        Triangles.Cell cell = blendermine$cells.computeIfAbsent(BlockPos.asLong(x, y, z), key -> Solids.cell(blendermine$level, x, y, z, blendermine$width));
        return switch (cell) {
            case FREE -> type;
            case GROUND -> type == PathType.OPEN ? PathType.WALKABLE : type;
            case BLOCKED -> PathType.BLOCKED;
        };
    }
}
