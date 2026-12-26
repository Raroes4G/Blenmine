package blendermine.mixin;

import blendermine.server.Nature;
import blendermine.water.Waters;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Where the water of a flood goes depends on the blocks. */
@Mixin(LevelChunk.class)
public abstract class LevelChunkMixin {
    @Shadow
    @Final
    private Level level;

    @ModifyReturnValue(method = "setBlockState", at = @At("RETURN"))
    private BlockState blendermine$changed(BlockState before, BlockPos pos, BlockState after, int flags) {
        if (before != null) {
            Waters.changed(level, pos, before, after);
            Nature.changed(level, pos);
            blendermine.server.Portals.changed(level, pos);
        }
        return before;
    }
}
