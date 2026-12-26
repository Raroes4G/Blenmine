package blendermine.client.mixin;

import blendermine.client.render.Leans;
import blendermine.client.render.Worn;
import blendermine.water.Leaning;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A scene of Blender is drawn instead; while a take is played again, the creatures of the moment are not there. */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void blendermine$worn(Entity entity, Frustum frustum, double x, double y, double z, float partial, CallbackInfoReturnable<Boolean> ci) {
        if (Worn.of(entity) != null || blendermine.client.Replay.hides(entity)) {
            ci.setReturnValue(false);
        }
    }

    /** A boat leans with the waves, and who is in it with it. The same state is used again for each frame. */
    @ModifyReturnValue(method = "extractEntity", at = @At("RETURN"))
    private EntityRenderState blendermine$leans(EntityRenderState state, Entity entity, float partial) {
        Quaternionf turn = null;
        Vector3f around = null;
        Entity boat = entity instanceof Leaning ? entity : entity.getVehicle();
        if (boat instanceof Leaning leaning) {
            double[] lean = leaning.blendermine$lean(partial);
            if (lean[0] != 0 || lean[1] != 0) {
                turn = new Quaternionf().rotationTo(0, 1, 0, (float) lean[0], 1, (float) lean[1]);
                Vec3 from = boat.getPosition(partial).subtract(entity.getPosition(partial));
                around = new Vector3f((float) from.x, (float) from.y, (float) from.z);
            }
        }
        ((Leans) state).blendermine$lean(turn, around);
        return state;
    }

    @WrapOperation(method = "submit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private void blendermine$lean(EntityRenderer<?, ?> renderer, EntityRenderState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera,
            Operation<Void> original) {
        Quaternionf turn = ((Leans) state).blendermine$turn();
        if (turn == null) {
            original.call(renderer, state, pose, collector, camera);
            return;
        }
        Vector3f around = ((Leans) state).blendermine$around();
        pose.pushPose();
        pose.translate(around.x, around.y, around.z);
        pose.rotate(turn);
        pose.translate(-around.x, -around.y, -around.z);
        original.call(renderer, state, pose, collector, camera);
        pose.popPose();
    }
}
