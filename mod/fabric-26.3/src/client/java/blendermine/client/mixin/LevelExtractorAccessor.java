package blendermine.client.mixin;

import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelExtractor.class)
public interface LevelExtractorAccessor {
    /** With another one, it looks again for what is in sight. */
    @Accessor("prevCamRotX")
    void blendermine$pitch(double pitch);
}
