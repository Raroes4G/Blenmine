package blendermine.client.mixin;

import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.world.level.CardinalLighting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSectionRegion.class)
public interface RenderSectionRegionAccessor {
    @Accessor("level")
    net.minecraft.client.multiplayer.ClientLevel blendermine$level();

    @Mutable
    @Accessor("cardinalLighting")
    void blendermine$lighting(CardinalLighting lighting);
}
