package blendermine.client.mixin;

import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A creature played again walks as it did. */
@Mixin(WalkAnimationState.class)
public interface WalkAnimationStateAccessor {
    @Accessor("position")
    void blendermine$setPosition(float position);

    @Accessor("speed")
    void blendermine$setSpeed(float speed);

    @Accessor("speedOld")
    void blendermine$setSpeedOld(float speed);
}
