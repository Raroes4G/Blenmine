package blendermine.client.mixin;

import blendermine.client.render.SceneItems;
import blendermine.core.client.ClientScene;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A piece of armour that a scene stands for: the scene, on the head, the body or each leg, moving with them. */
@Mixin(HumanoidArmorLayer.class)
public abstract class HumanoidArmorLayerMixin {
    @Shadow
    protected abstract HumanoidModel<?> getArmorModel(HumanoidRenderState state, EquipmentSlot slot);

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Inject(method = "renderArmorPiece", at = @At("HEAD"), cancellable = true)
    private void blendermine$scene(PoseStack pose, SubmitNodeCollector collector, ItemStack stack, EquipmentSlot slot, int light, HumanoidRenderState state,
                                   CallbackInfo ci) {
        ClientScene scene = SceneItems.scene(stack);
        if (scene == null) {
            return;
        }
        ci.cancel();
        HumanoidModel model = getArmorModel(state, slot);
        model.setupAnim(state);
        ModelPart[] parts = switch (slot) {
            case HEAD -> new ModelPart[] {model.head};
            case CHEST -> new ModelPart[] {model.body};
            default -> new ModelPart[] {model.rightLeg, model.leftLeg};
        };
        for (ModelPart part : parts) {
            pose.pushPose();
            model.root().translateAndRotate(pose);
            part.translateAndRotate(pose);
            SceneItems.submit(scene, pose, collector, light, OverlayTexture.NO_OVERLAY, SceneItems.PART);
            pose.popPose();
        }
    }
}
