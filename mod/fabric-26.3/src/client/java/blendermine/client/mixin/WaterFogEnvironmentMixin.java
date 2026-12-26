package blendermine.client.mixin;

import blendermine.core.water.Water.Key;
import blendermine.core.water.WaterState;
import blendermine.water.Waters;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.WaterFogEnvironment;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Under the water of Blender: its colour, and how far one sees. */
@Mixin(WaterFogEnvironment.class)
public abstract class WaterFogEnvironmentMixin {
    @Inject(method = "setupFog", at = @At("TAIL"))
    private void blendermine$clarity(FogData fog, Camera camera, ClientLevel level, float renderDistance, DeltaTracker delta, CallbackInfo ci) {
        WaterState water = Waters.at(level, camera.position().x, camera.position().z);
        if (water != null) {
            float far = water.get(Key.CLARITY) / Key.CLARITY.normal / Math.max(0.2F, water.get(Key.OPACITY) / Key.OPACITY.normal);
            fog.environmentalStart *= Math.min(1, far);
            fog.environmentalEnd = Math.max(0.5F, fog.environmentalEnd * far);
            fog.skyEnd = fog.cloudEnd = fog.environmentalEnd;
        }
    }

    @Inject(method = "getBaseColor", at = @At("RETURN"), cancellable = true)
    private void blendermine$color(ClientLevel level, Camera camera, int renderDistance, float partial, CallbackInfoReturnable<Vector3fc> ci) {
        WaterState water = Waters.at(level, camera.position().x, camera.position().z);
        if (water != null) {
            Vector3f own = new Vector3f(water.get(Key.COLOR_R), water.get(Key.COLOR_G), water.get(Key.COLOR_B)).mul(0.55F);
            own.add(water.get(Key.GLOW_R) * 0.5F, water.get(Key.GLOW_G) * 0.5F, water.get(Key.GLOW_B) * 0.5F).min(new Vector3f(1));
            ci.setReturnValue(new Vector3f(ci.getReturnValue()).lerp(own, water.get(Key.COLOR_MIX)));
        }
    }
}
