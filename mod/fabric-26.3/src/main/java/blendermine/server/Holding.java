package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

/**
 * The players who hold on to a rope, a zipline or their grapple. They move by themselves (see {@code Ropes} of the client);
 * here, that is neither falling nor flying, and the others are told where each grapple is.
 */
public final class Holding {
    private static final String KEY = "blendermine_grapple";
    /** How long one may hang without saying so again, in ticks. */
    private static final int FORGET = 100;

    private static final class Hold {
        double[] hook;
        int since;
    }

    private static final Map<UUID, Hold> holds = new LinkedHashMap<>();

    private Holding() {}

    static void clear() {
        holds.clear();
    }

    /** What the grapple is: an item of the game with a name of its own, for players without the mod too. */
    public static ItemStack grapple() {
        ItemStack stack = new ItemStack(Items.TRIPWIRE_HOOK);
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(KEY, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.translatableWithFallback("blendermine.grapple", "Grapple"));
        stack.set(DataComponents.LORE, new ItemLore(List.of(Component.translatableWithFallback("blendermine.grapple.lore", "Right click: throw, let go. Space: up. Sneak: down"))));
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        return stack;
    }

    public static boolean isGrapple(ItemStack stack) {
        CustomData data = stack.is(Items.TRIPWIRE_HOOK) ? stack.get(DataComponents.CUSTOM_DATA) : null;
        return data != null && data.copyTag().getBooleanOr(KEY, false);
    }

    /** The recipe that makes one. */
    static String recipe() {
        JsonObject components = new JsonObject(), data = new JsonObject(), name = new JsonObject(), lore = new JsonObject(), result = new JsonObject();
        data.addProperty(KEY, true);
        components.add("minecraft:custom_data", data);
        name.addProperty("translate", "blendermine.grapple");
        name.addProperty("fallback", "Grapple");
        components.add("minecraft:custom_name", name);
        lore.addProperty("translate", "blendermine.grapple.lore");
        lore.addProperty("fallback", "Right click: throw, let go. Space: up. Sneak: down");
        JsonArray lines = new JsonArray();
        lines.add(lore);
        components.add("minecraft:lore", lines);
        components.addProperty("minecraft:max_stack_size", 1);
        result.addProperty("id", "minecraft:tripwire_hook");
        result.add("components", components);
        JsonObject item = Message.json("item");
        JsonArray slots = new JsonArray();
        for (String slot : new String[] {"iron_ingot", "", "iron_ingot", "", "tripwire_hook", "", "", "lead", ""}) {
            slots.add(slot);
        }
        item.add("recipe", slots);
        item.addProperty("count", 1);
        return SurvivalItems.recipe(Message.of(item), result);
    }

    /** A player takes hold, goes on, or lets go. */
    static void receive(ServerPlayer player, Message message) {
        Hold before = holds.get(player.getUUID());
        if (!message.flag("hold") || player.isSpectator()) {
            holds.remove(player.getUUID());
            if (before != null) {
                player.resetFallDistance();
                if (before.hook != null) {
                    tell();
                }
            }
            return;
        }
        Hold hold = before == null ? new Hold() : before;
        double[] hook = message.flag("hook") ? new double[] {message.real("x"), message.real("y"), message.real("z")} : null;
        if (hook != null && !(player.position().distanceToSqr(hook[0], hook[1], hook[2]) < 80 * 80 && isHolding(player))) {
            return;
        }
        boolean changed = hook == null != (hold.hook == null) || hook != null && !java.util.Arrays.equals(hook, hold.hook);
        hold.hook = hook;
        hold.since = 0;
        holds.put(player.getUUID(), hold);
        if (changed) {
            tell();
        }
    }

    private static boolean isHolding(ServerPlayer player) {
        return isGrapple(player.getMainHandItem()) || isGrapple(player.getOffhandItem());
    }

    static void tick(MinecraftServer server) {
        boolean gone = false;
        for (Iterator<Map.Entry<UUID, Hold>> it = holds.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Hold> one = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(one.getKey());
            if (player == null || player.isDeadOrDying() || ++one.getValue().since > FORGET) {
                gone |= one.getValue().hook != null;
                it.remove();
                continue;
            }
            player.resetFallDistance();
            player.connection.resetFlyingTicks();
        }
        if (gone) {
            tell();
        }
    }

    /** Where the grapples are, for all. */
    static void tell() {
        SceneServer scenes = WorldScenes.get();
        if (scenes == null) {
            return;
        }
        JsonObject json = Message.json("scene_hooks");
        JsonArray items = new JsonArray();
        holds.forEach((player, hold) -> {
            if (hold.hook != null) {
                JsonArray one = new JsonArray();
                one.add(player.toString());
                for (double v : hold.hook) {
                    one.add(v);
                }
                items.add(one);
            }
        });
        json.add("items", items);
        scenes.broadcast(Message.of(json));
        BlenderMine.LOG.debug("{} grapples", items.size());
    }
}
