package blendermine.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Another world is drawn instead of the player's, for a moment (see {@code Realm}). */
@Mixin(Minecraft.class)
public interface MinecraftAccessor {
    @Mutable
    @Accessor("levelRenderer")
    void blendermine$renderer(LevelRenderer renderer);

    @Mutable
    @Accessor("levelExtractor")
    void blendermine$extractor(LevelExtractor extractor);
}
