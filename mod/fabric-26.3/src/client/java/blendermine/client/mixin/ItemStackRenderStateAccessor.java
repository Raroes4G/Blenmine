package blendermine.client.mixin;

import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ItemStackRenderState.class)
public interface ItemStackRenderStateAccessor {
    @Accessor("layers")
    ItemStackRenderState.LayerRenderState[] blendermine$layers();

    @Accessor("activeLayerCount")
    int blendermine$count();

    @Accessor("activeLayerCount")
    void blendermine$count(int count);
}
