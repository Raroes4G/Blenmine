package blendermine.client.mixin;

import blendermine.client.render.Picture;
import blendermine.client.render.Views;
import blendermine.client.render.WaterRenderer;
import blendermine.client.screen.BlenderScreen;
import blendermine.water.Leaning;
import blendermine.water.Waters;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Next to Blender, what the player looks at moves to the middle of the part of the window that is left. */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow
    @Final
    private Quaternionf rotation;
    @Shadow
    @Final
    private Vector3f forwards, up, left;
    @Shadow
    private boolean detached;
    @Shadow
    private Entity entity;

    @Shadow
    protected abstract void setPosition(Vec3 position);

    @Shadow
    protected abstract void setRotation(float yRot, float xRot);

    /** A render of Blender: the view is the one of its camera. */
    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void blendermine$picture(float partial, CallbackInfo ci) {
        Picture picture = Picture.now();
        blendermine.client.Cutscenes.Shot shot = picture != null ? new blendermine.client.Cutscenes.Shot(picture.position, picture.rotation, picture.fov)
                : Views.now() != null ? Views.now().shot() : blendermine.client.Cutscenes.shot();
        if (shot == null) {
            return;
        }
        Vector3f ahead = new Vector3f(0, 0, -1).rotate(shot.rotation());
        setRotation((float) Math.toDegrees(Math.atan2(-ahead.x, ahead.z)), (float) Math.toDegrees(-Math.asin(Math.clamp(ahead.y, -1, 1))));
        rotation.set(shot.rotation()); // it may lean
        forwards.set(ahead);
        up.set(0, 1, 0).rotate(rotation);
        left.set(-1, 0, 0).rotate(rotation);
        setPosition(shot.position());
        detached = !blendermine.client.PhotoMode.inside(); // the player is in the picture
    }

    /** Behind a boat that goes down a wave, the camera would be in the wave. */
    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void blendermine$behind(float partial, CallbackInfo ci) {
        if (detached && Picture.now() == null && Views.now() == null && entity != null && entity.getVehicle() instanceof Leaning) {
            Waters.Surface here = WaterRenderer.INSTANCE.over(position()), there = here == null ? null : WaterRenderer.INSTANCE.over(entity.getEyePosition(partial));
            if (there != null && here.open() > 0 && position().y < here.y() + 0.4 && entity.getEyePosition(partial).y > there.y()) {
                setPosition(new Vec3(position().x, here.y() + 0.4, position().z));
            }
        }
    }

    /** Between waves, the eyes may be over a water that Minecraft thinks higher, or under a crest. */
    @Inject(method = "getFluidInCamera", at = @At("HEAD"), cancellable = true)
    private void blendermine$waves(CallbackInfoReturnable<FogType> ci) {
        Boolean under = WaterRenderer.INSTANCE.covers(position());
        if (under != null) {
            ci.setReturnValue(under ? FogType.WATER : FogType.NONE);
        }
    }

    @Shadow
    public abstract Vec3 position();

    @ModifyReturnValue(method = "calculateFov", at = @At("RETURN"))
    private float blendermine$lens(float fov) {
        if (Picture.now() != null) {
            return Picture.now().fov;
        }
        blendermine.client.Cutscenes.Shot shot = blendermine.client.Cutscenes.shot();
        return shot == null ? fov : shot.fov();
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void blendermine$shift(CameraRenderState state, DeltaTracker delta, CallbackInfo ci) {
        if (Views.now() != null) {
            state.projectionMatrix.set(Views.now().projection());
            state.isFrustumCaptured = true; // what Minecraft keeps for the player's eyes is not worked out again
            state.entityRenderState.isLiving = state.entityRenderState.isPlayer = false; // nor does it walk
            return;
        }
        float shift = Picture.now() != null ? 0 : BlenderScreen.viewShift();
        if (shift != 0) {
            state.projectionMatrix.translateLocal(shift, 0, 0);
        }
    }

    @ModifyReturnValue(method = "createProjectionMatrixForCulling", at = @At("RETURN"))
    private Matrix4f blendermine$shiftCulling(Matrix4f matrix) {
        if (Views.now() != null) {
            return new Matrix4f(Views.now().culling());
        }
        float shift = Picture.now() != null ? 0 : BlenderScreen.viewShift();
        return shift == 0 ? matrix : matrix.translateLocal(shift, 0, 0);
    }
}
