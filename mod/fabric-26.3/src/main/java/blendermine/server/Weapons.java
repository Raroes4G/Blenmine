package blendermine.server;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Unit;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SwingAnimationType;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.component.Weapon;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/**
 * Scenes that are weapons and tools (extra "weapon", see {@code combat.py}): items of the game, with the numbers that Blender
 * gives. Who has no Blenmine sees a sword or a tool of iron, as strong.
 */
final class Weapons {
    /** What the item was made from: when the scene changes, those that players have change too. */
    private static final String MADE = "blendermine_weapon";

    private Weapons() {}

    static void register() {
        UseItemCallback.EVENT.register((player, level, hand) -> {
            if (!(player instanceof ServerPlayer server) || !(level instanceof ServerLevel serverLevel) || player.isSpectator()) {
                return InteractionResult.PASS;
            }
            ItemStack held = player.getItemInHand(hand);
            Message weapon = weapon(held);
            if (weapon == null || weapon.string("shot").isEmpty() || player.getCooldowns().isOnCooldown(held)) {
                return InteractionResult.PASS;
            }
            return shoot(server, serverLevel, held, weapon, hand);
        });
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            Message weapon = level.isClientSide() || player.isSpectator() ? null : weapon(player.getItemInHand(hand));
            if (weapon != null && weapon.number("fire", 0) > 0 && entity instanceof LivingEntity) {
                entity.igniteForSeconds(weapon.number("fire", 0));
            }
            return InteractionResult.PASS;
        });
    }

    /** What the scene of an item says of it, or null when it is no weapon. */
    static Message weapon(ItemStack stack) {
        String id = SurvivalItems.scene(stack);
        SceneServer scenes = WorldScenes.get();
        SceneModel model = id == null || scenes == null ? null : scenes.shown(id);
        return model == null ? null : model.extra("weapon");
    }

    private static InteractionResult shoot(ServerPlayer player, ServerLevel level, ItemStack held, Message weapon, net.minecraft.world.InteractionHand hand) {
        String ammo = weapon.string("ammo");
        Identifier wanted = ammo.isEmpty() ? null : Identifier.tryParse(ammo.contains(":") ? ammo : "minecraft:" + ammo);
        Item item = wanted == null ? null : BuiltInRegistries.ITEM.getValue(wanted);
        if (item != null && item != Items.AIR && !player.isCreative()) {
            var inventory = player.getInventory();
            ItemStack found = ItemStack.EMPTY;
            for (int i = 0; i < inventory.getContainerSize() && found.isEmpty(); i++) {
                found = inventory.getItem(i).is(item) ? inventory.getItem(i) : ItemStack.EMPTY;
            }
            if (found.isEmpty()) {
                player.sendOverlayMessage(Component.translatableWithFallback("blendermine.weapon.empty", "No %s left", new ItemStack(item).getHoverName()));
                return InteractionResult.FAIL;
            }
            found.shrink(1);
        }
        SceneEntry entry = WorldScenes.get().get(SurvivalItems.scene(held));
        Vec3 look = player.getLookAngle(), from = player.getEyePosition().add(look.scale(0.6)).add(0, -0.12, 0);
        for (int i = 0; i < Math.clamp(weapon.integer("shots"), 1, 24); i++) {
            Shots.fire(level, player, entry.id(), weapon.string("shot"), from, Shots.beside(look, weapon.number("spread", 0), level.getRandom()).scale(weapon.number("shot_speed", 40)),
                    weapon.number("shot_gravity", 10), new Shots.Load(weapon.number("shot_damage", 5), weapon.number("fire", 0), weapon.number("explosion", 0),
                            1 + weapon.number("knockback", 0)));
        }
        level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.CROSSBOW_SHOOT, SoundSource.PLAYERS, 1, 1);
        player.getCooldowns().addCooldown(held, Math.max(1, Math.round(weapon.number("cooldown", 0.5F) * 20)));
        player.swing(hand, swing(weapon), true);
        if (weapon.integer("durability") > 0) {
            held.hurtAndBreak(1, player, hand);
        }
        return InteractionResult.SUCCESS;
    }

    private static SwingAnimation swing(Message weapon) {
        return new SwingAnimation(weapon.string("weapon").equals("shoot") ? SwingAnimationType.NONE : SwingAnimationType.WHACK, Math.max(1, Math.round(weapon.number("swing", 0.3F) * 20)));
    }

    private static AttributeModifier more(Identifier id, double much) {
        return new AttributeModifier(id, much, AttributeModifier.Operation.ADD_VALUE);
    }

    static ItemStack stack(SceneEntry entry, Message weapon) {
        String kind = weapon.string("weapon"), level = weapon.string("level");
        ItemStack stack = new ItemStack(switch (kind) {
            case "pickaxe" -> Items.IRON_PICKAXE;
            case "axe" -> Items.IRON_AXE;
            case "shovel" -> Items.IRON_SHOVEL;
            default -> Items.IRON_SWORD;
        });
        CompoundTag tag = new CompoundTag();
        tag.putString(SurvivalItems.KEY, entry.id());
        tag.putInt(MADE, made(entry, weapon));
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(entry.name()).withStyle(style -> style.withItalic(false)));
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        int lasts = weapon.integer("durability");
        if (lasts > 0) {
            stack.set(DataComponents.MAX_DAMAGE, lasts);
        } else {
            stack.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        }
        Identifier reach = Identifier.fromNamespaceAndPath("blendermine", "weapon_reach"), push = Identifier.fromNamespaceAndPath("blendermine", "weapon_push");
        ItemAttributeModifiers.Builder numbers = ItemAttributeModifiers.builder()
                .add(Attributes.ATTACK_DAMAGE, more(Item.BASE_ATTACK_DAMAGE_ID, weapon.number("damage", 7) - 1), EquipmentSlotGroup.MAINHAND)
                .add(Attributes.ATTACK_SPEED, more(Item.BASE_ATTACK_SPEED_ID, weapon.number("speed", 1.6F) - 4), EquipmentSlotGroup.MAINHAND);
        if (Math.abs(weapon.number("reach", 3) - 3) > 0.01) {
            numbers.add(Attributes.ENTITY_INTERACTION_RANGE, more(reach, weapon.number("reach", 3) - 3), EquipmentSlotGroup.MAINHAND);
        }
        if (weapon.number("knockback", 0) > 0) {
            numbers.add(Attributes.ATTACK_KNOCKBACK, more(push, weapon.number("knockback", 0)), EquipmentSlotGroup.MAINHAND);
        }
        stack.set(DataComponents.ATTRIBUTE_MODIFIERS, numbers.build());
        stack.set(DataComponents.WEAPON, new Weapon(1, kind.equals("axe") ? 5 : 0));
        stack.set(DataComponents.ATTACK_ANIMATION, swing(weapon));
        TagKey<Block> digs = switch (kind) {
            case "pickaxe" -> BlockTags.MINEABLE_WITH_PICKAXE;
            case "axe" -> BlockTags.MINEABLE_WITH_AXE;
            case "shovel" -> BlockTags.MINEABLE_WITH_SHOVEL;
            default -> null;
        };
        if (digs != null) {
            TagKey<Block> not = switch (level) {
                case "wooden" -> BlockTags.INCORRECT_FOR_WOODEN_TOOL;
                case "stone" -> BlockTags.INCORRECT_FOR_STONE_TOOL;
                case "iron" -> BlockTags.INCORRECT_FOR_IRON_TOOL;
                case "netherite" -> BlockTags.INCORRECT_FOR_NETHERITE_TOOL;
                default -> BlockTags.INCORRECT_FOR_DIAMOND_TOOL;
            };
            var blocks = WorldScenes.server().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            stack.set(DataComponents.TOOL, new Tool(List.of(Tool.Rule.deniesDrops(blocks.getOrThrow(not)), Tool.Rule.minesAndDrops(blocks.getOrThrow(digs), weapon.number("dig", 8))), 1, 1, true));
        }
        if (!weapon.string("shot").isEmpty()) {
            stack.set(DataComponents.LORE, new ItemLore(List.of(Component.translatableWithFallback("blendermine.weapon.shoots", "Right click: shoot (%s damage)",
                    weapon.number("shot_damage", 0)))));
        }
        return stack;
    }

    private static int made(SceneEntry entry, Message weapon) {
        return (entry.name() + weapon.json).hashCode();
    }

    /** The result of its recipe. */
    static JsonObject result(SceneEntry entry, Message weapon) {
        var ops = WorldScenes.server().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        return ItemStack.CODEC.encodeStart(ops, stack(entry, weapon)).getOrThrow().getAsJsonObject();
    }

    /** A scene was saved again: the weapons that players have of it follow, as worn as they were. */
    static void tick(MinecraftServer server, SceneServer scenes) {
        if (server.getTickCount() % 20 != 3) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            var inventory = player.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                CustomData data = stack.isEmpty() ? null : stack.get(DataComponents.CUSTOM_DATA);
                Optional<Integer> known = data == null ? Optional.empty() : data.copyTag().getInt(MADE);
                Message weapon = known.isEmpty() ? null : weapon(stack);
                SceneEntry entry = weapon == null ? null : scenes.get(SurvivalItems.scene(stack));
                if (entry != null && known.get() != made(entry, weapon)) {
                    ItemStack now = stack(entry, weapon);
                    now.setDamageValue(Math.min(stack.getDamageValue(), Math.max(0, now.getMaxDamage() - 1)));
                    var spells = stack.get(DataComponents.ENCHANTMENTS);
                    if (spells != null) {
                        now.set(DataComponents.ENCHANTMENTS, spells);
                    }
                    inventory.setItem(i, now);
                }
            }
        }
    }
}
