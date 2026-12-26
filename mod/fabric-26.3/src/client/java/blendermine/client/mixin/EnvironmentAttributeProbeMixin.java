package blendermine.client.mixin;

import blendermine.client.render.Zones;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** What the eyes see of a place (only the camera has such a probe): in a zone of ambience of Blender, that is another sky. */
@Mixin(EnvironmentAttributeProbe.class)
public abstract class EnvironmentAttributeProbeMixin {
    @ModifyReturnValue(method = "getValue", at = @At("RETURN"))
    private Object blendermine$zone(Object value, EnvironmentAttribute<?> attribute, float partial) {
        return blendermine$change(attribute, value);
    }

    @SuppressWarnings("unchecked")
    private static <V> Object blendermine$change(EnvironmentAttribute<V> attribute, Object value) {
        return Zones.change(attribute, (V) value);
    }
}
