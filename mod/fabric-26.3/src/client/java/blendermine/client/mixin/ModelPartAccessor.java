package blendermine.client.mixin;

import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The parts of a model of the game, and their boxes: for a skeleton in Blender. */
@Mixin(ModelPart.class)
public interface ModelPartAccessor {
    @Accessor("children")
    Map<String, ModelPart> blendermine$children();

    @Accessor("cubes")
    List<ModelPart.Cube> blendermine$cubes();
}
