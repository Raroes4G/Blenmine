package blendermine.server;

import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import blendermine.net.ScenePayload;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * What scripts do beyond moving their object: creatures they make and lead, particles, redstone they give, the
 * inventory and health of players, buttons on their screen. Places come already in the world.
 */
final class ScriptMore {
    private static final int MAX_SPAWNED = 64;
    /** Blocks of redstone a script put, and what was there. */
    private record Powered(ServerLevel level, BlockState before) {}

    private static final Map<BlockPos, Powered> powered = new HashMap<>();
    private static final Map<String, Integer> spawned = new HashMap<>();

    private ScriptMore() {}

    /** @return the answer, or null if the question is not one of these */
    static JsonElement answer(ServerLevel level, SceneEntry entry, JsonObject q, java.util.function.Function<JsonObject, ServerPlayer> player) {
        String kind = q.get("q").getAsString();
        switch (kind) {
            case "shatter" -> {
                return new JsonPrimitive(WorldScenes.get().physics().smash(entry.id(), q.get("name").getAsString(), null));
            }
            case "mend" -> {
                return new JsonPrimitive(WorldScenes.get().physics().mend(entry.id(), q.get("name").getAsString()));
            }
            case "spawn" -> {
                int count = spawned.getOrDefault(entry.id(), 0);
                if (count >= MAX_SPAWNED) {
                    throw new IllegalArgumentException("more than " + MAX_SPAWNED + " creatures made by this scene");
                }
                EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(id(q.get("type").getAsString()));
                Entity entity = type == null ? null : type.create(level, EntitySpawnReason.COMMAND);
                if (entity == null || entity instanceof Player) {
                    throw new IllegalArgumentException("no creature is called " + q.get("type").getAsString());
                }
                Vec3 at = vec(q, "at");
                entity.snapTo(at.x, at.y, at.z, (float) q.get("yaw").getAsDouble(), 0);
                if (q.has("name") && !q.get("name").isJsonNull()) {
                    entity.setCustomName(Component.literal(q.get("name").getAsString()));
                    entity.setCustomNameVisible(true);
                }
                if (entity instanceof Mob mob) {
                    mob.setNoAi(!q.get("ai").getAsBoolean());
                    mob.setPersistenceRequired();
                }
                entity.addTag("blendermine:" + entry.id());
                if (q.has("look") && !q.get("look").isJsonNull()) {
                    String look = q.get("look").getAsString();
                    var scene = WorldScenes.get().scenes().stream().filter(s -> s.name().equals(look) || s.id().equals(look)).findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("no scene is called " + look));
                    SceneLooks.give(entity, scene.id());
                    if (scene.wearer().isEmpty()) {
                        WorldScenes.get().update(scene.wornBy(SceneLooks.WEARER));
                    }
                }
                level.addFreshEntity(entity);
                spawned.put(entry.id(), count + 1);
                return describe(entity);
            }
            case "creatures" -> {
                Vec3 at = vec(q, "at");
                double radius = Math.min(q.get("radius").getAsDouble(), 64);
                String wanted = q.has("kind") && !q.get("type").isJsonNull() ? id(q.get("type").getAsString()).toString() : null;
                List<Entity> found = level.getEntities((Entity) null, new AABB(at, at).inflate(radius),
                        e -> e instanceof LivingEntity && !(e instanceof Player) && e.position().distanceTo(at) <= radius
                                && (wanted == null || BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString().equals(wanted)));
                found.sort(Comparator.comparingDouble(e -> e.position().distanceTo(at)));
                JsonArray out = new JsonArray();
                found.stream().limit(64).forEach(e -> out.add(describe(e)));
                return out;
            }
            case "creature" -> {
                return describe(entity(level, q));
            }
            case "creature_move" -> {
                if (entity(level, q) instanceof Mob mob) {
                    Vec3 at = vec(q, "at");
                    return new JsonPrimitive(mob.getNavigation().moveTo(at.x, at.y, at.z, Math.clamp(q.get("speed").getAsDouble(), 0.1, 3)));
                }
                return new JsonPrimitive(false);
            }
            case "creature_look" -> {
                Vec3 at = vec(q, "at");
                if (entity(level, q) instanceof Mob mob) {
                    mob.getLookControl().setLookAt(at.x, at.y, at.z);
                }
            }
            case "creature_teleport" -> {
                Vec3 at = vec(q, "at");
                entity(level, q).teleportTo(at.x, at.y, at.z);
            }
            case "creature_remove" -> entity(level, q).discard();
            case "creature_health" -> {
                if (entity(level, q) instanceof LivingEntity living) {
                    living.setHealth((float) Math.clamp(q.get("value").getAsDouble(), 0, living.getMaxHealth()));
                }
            }
            case "creature_damage" -> {
                if (entity(level, q) instanceof LivingEntity living) {
                    living.hurtServer(level, level.damageSources().magic(), (float) q.get("amount").getAsDouble());
                }
            }
            case "particles" -> {
                ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.getValue(id(q.get("type").getAsString()));
                if (!(type instanceof SimpleParticleType simple)) {
                    throw new IllegalArgumentException("not a simple particle: " + q.get("type").getAsString());
                }
                Vec3 at = vec(q, "at");
                double spread = q.get("spread").getAsDouble();
                level.sendParticles(simple, at.x, at.y, at.z, Math.clamp(q.get("count").getAsInt(), 1, 200), spread, spread, spread, q.get("speed").getAsDouble());
            }
            case "redstone" -> {
                BlockPos pos = BlockPos.containing(vec(q, "at"));
                if (!level.isLoaded(pos)) {
                    return JsonNull.INSTANCE;
                }
                if (q.get("on").getAsBoolean()) {
                    if (!powered.containsKey(pos.immutable())) {
                        powered.put(pos.immutable(), new Powered(level, level.getBlockState(pos)));
                        level.setBlockAndUpdate(pos, Blocks.REDSTONE_BLOCK.defaultBlockState());
                    }
                } else {
                    Powered before = powered.remove(pos.immutable());
                    if (before != null && level.getBlockState(pos).is(Blocks.REDSTONE_BLOCK)) {
                        level.setBlockAndUpdate(pos, before.before());
                    }
                }
            }
            case "give" -> {
                ServerPlayer p = player.apply(q);
                ItemStack stack = new ItemStack(item(q), Math.clamp(q.get("count").getAsInt(), 1, 64 * 36));
                if (!p.getInventory().add(stack)) {
                    p.spawnAtLocation(p.level(), stack);
                }
            }
            case "count" -> {
                return new JsonPrimitive(count(player.apply(q), item(q), Integer.MAX_VALUE, false));
            }
            case "take" -> {
                ServerPlayer p = player.apply(q);
                Item item = item(q);
                int wanted = Math.max(1, q.get("count").getAsInt());
                if (count(p, item, wanted, false) < wanted) {
                    return new JsonPrimitive(false);
                }
                count(p, item, wanted, true);
                return new JsonPrimitive(true);
            }
            case "held" -> {
                ItemStack stack = player.apply(q).getInventory().getSelectedItem();
                return new JsonPrimitive(stack.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            }
            case "kills" -> {
                EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(id(q.get("type").getAsString()));
                return new JsonPrimitive(type == null ? 0 : player.apply(q).getStats().getValue(net.minecraft.stats.Stats.ENTITY_KILLED.get(type)));
            }
            case "health" -> {
                return new JsonPrimitive(player.apply(q).getHealth());
            }
            case "heal" -> player.apply(q).heal((float) q.get("amount").getAsDouble());
            case "damage" -> {
                ServerPlayer p = player.apply(q);
                p.hurtServer(level, level.damageSources().magic(), (float) q.get("amount").getAsDouble());
            }
            case "effect" -> {
                Holder<MobEffect> effect = BuiltInRegistries.MOB_EFFECT.get(id(q.get("effect").getAsString()))
                        .orElseThrow(() -> new IllegalArgumentException("no effect is called " + q.get("effect").getAsString()));
                player.apply(q).addEffect(new MobEffectInstance(effect, (int) Math.clamp(q.get("seconds").getAsDouble() * 20, 1, 20 * 3600),
                        Math.clamp(q.get("level").getAsInt() - 1, 0, 9)));
            }
            case "buttons" -> {
                JsonObject json = Message.json("script_buttons");
                json.addProperty("scene", entry.id());
                json.addProperty("object", q.get("object").getAsString());
                json.addProperty("title", q.get("title").getAsString());
                if (q.has("text")) {
                    json.addProperty("text", q.get("text").getAsString());
                }
                json.add("labels", q.getAsJsonArray("labels"));
                ServerPlayNetworking.send(player.apply(q), new ScenePayload(Message.of(json)));
            }
            default -> {
                return null;
            }
        }
        return JsonNull.INSTANCE;
    }

    /** A scene closes: what its scripts powered goes back. */
    static void release() {
        powered.forEach((pos, p) -> {
            if (p.level().isLoaded(pos) && p.level().getBlockState(pos).is(Blocks.REDSTONE_BLOCK)) {
                p.level().setBlockAndUpdate(pos, p.before());
            }
        });
        powered.clear();
        spawned.clear();
    }

    private static int count(ServerPlayer player, Item item, int limit, boolean remove) {
        int found = 0;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize() && found < limit; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.is(item)) {
                int take = Math.min(stack.getCount(), limit - found);
                found += take;
                if (remove) {
                    stack.shrink(take);
                }
            }
        }
        return found;
    }

    private static Item item(JsonObject q) {
        Identifier name = id(q.get("item").getAsString());
        if (!BuiltInRegistries.ITEM.containsKey(name)) {
            throw new IllegalArgumentException("no item is called " + q.get("item").getAsString());
        }
        return BuiltInRegistries.ITEM.getValue(name);
    }

    private static Entity entity(ServerLevel level, JsonObject q) {
        Entity entity = level.getEntity(UUID.fromString(q.get("id").getAsString()));
        if (entity == null || entity.isRemoved()) {
            throw new IllegalArgumentException("this creature is gone");
        }
        return entity;
    }

    private static JsonObject describe(Entity entity) {
        JsonObject out = new JsonObject();
        out.addProperty("id", entity.getUUID().toString());
        out.addProperty("kind", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
        out.addProperty("name", entity.getName().getString());
        JsonArray at = new JsonArray();
        at.add(entity.getX());
        at.add(entity.getY());
        at.add(entity.getZ());
        out.add("at", at);
        out.addProperty("health", entity instanceof LivingEntity living ? living.getHealth() : 0);
        out.addProperty("alive", entity.isAlive());
        return out;
    }

    private static Identifier id(String name) {
        Identifier id = Identifier.tryParse(name.contains(":") ? name : "minecraft:" + name);
        if (id == null) {
            throw new IllegalArgumentException("not a name: " + name);
        }
        return id;
    }

    private static Vec3 vec(JsonObject q, String key) {
        JsonArray a = q.getAsJsonArray(key);
        return new Vec3(a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble());
    }
}
