package blendermine.client.mixin;

import java.util.Map;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
    /** Name of the sampler -> a record whose class only the game can name. */
    @Accessor("textures")
    Map<String, ?> blendermine$textures();
}
