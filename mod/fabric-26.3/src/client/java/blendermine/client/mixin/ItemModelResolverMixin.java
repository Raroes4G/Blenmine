package blendermine.client.mixin;

import blendermine.client.render.SceneItems;
import blendermine.core.client.ClientScene;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An item that a scene of Blender stands for: it keeps how it is held, but the scene is drawn. */
@Mixin(ItemModelResolver.class)
public abstract class ItemModelResolverMixin {
    @Inject(method = "appendItemLayers", at = @At("TAIL"))
    private void blendermine$scene(ItemStackRenderState output, ItemStack item, ItemDisplayContext context, Level level, ItemOwner owner, int seed, CallbackInfo ci) {
        ClientScene scene = SceneItems.scene(item);
        ItemStackRenderStateAccessor state = (ItemStackRenderStateAccessor) output;
        if (scene == null || state.blendermine$count() == 0) {
            return;
        }
        ItemStackRenderState.LayerRenderState layer = state.blendermine$layers()[0];
        layer.setQuads(ItemQuads.EMPTY);
        layer.setupSpecialModel(SceneItems.SPECIAL, SceneItems.shown(scene, owner == null ? null : owner.asLivingEntity(), context == ItemDisplayContext.GUI));
        state.blendermine$count(1);
    }
}
