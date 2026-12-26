package blendermine.client.mixin;

import blendermine.client.render.Leans;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityRenderState.class)
public abstract class EntityRenderStateMixin implements Leans {
    @Unique
    private Quaternionf blendermine$turn;
    @Unique
    private Vector3f blendermine$around;

    @Override
    public void blendermine$lean(Quaternionf turn, Vector3f around) {
        blendermine$turn = turn;
        blendermine$around = around;
    }

    @Override
    public Quaternionf blendermine$turn() {
        return blendermine$turn;
    }

    @Override
    public Vector3f blendermine$around() {
        return blendermine$around;
    }
}
