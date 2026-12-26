package blendermine.mixin;

import java.util.Optional;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A boss leaves what its scene says, not what the creature of the game does. */
@Mixin(Mob.class)
public interface MobAccessor {
    @Accessor("lootTable")
    void blendermine$lootTable(Optional<ResourceKey<LootTable>> table);
}
