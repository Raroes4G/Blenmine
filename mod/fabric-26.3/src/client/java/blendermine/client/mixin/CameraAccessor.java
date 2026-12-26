package blendermine.client.mixin;

import net.minecraft.client.Camera;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Camera.class)
public interface CameraAccessor {
    /** The colours of the air of another world, for a moment. */
    @Mutable
    @Accessor("attributeProbe")
    void blendermine$probe(EnvironmentAttributeProbe probe);
}
