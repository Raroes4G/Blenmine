package blendermine.client.mixin;

import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What the fog is, for the card: one for all the frame. A picture that is drawn before the game has its own (see Views). */
@Mixin(FogRenderer.class)
public interface FogRendererAccessor {
    @Accessor("regularBuffer")
    MappableRingBuffer blendermine$ring();

    @Mutable
    @Accessor("regularBuffer")
    void blendermine$ring(MappableRingBuffer ring);
}
