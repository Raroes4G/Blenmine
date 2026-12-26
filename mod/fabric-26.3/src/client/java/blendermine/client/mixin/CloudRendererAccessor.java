package blendermine.client.mixin;

import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Where the clouds are, for the card: one for all the frame. A picture that is drawn before the game has its own (see Views). */
@Mixin(CloudRenderer.class)
public interface CloudRendererAccessor {
    @Accessor("ubo")
    MappableRingBuffer blendermine$ring();

    @Mutable
    @Accessor("ubo")
    void blendermine$ring(MappableRingBuffer ring);
}
