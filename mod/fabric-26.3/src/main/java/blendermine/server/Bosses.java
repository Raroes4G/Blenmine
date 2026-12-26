package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import blendermine.mixin.MobAccessor;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Creatures with the look of a scene that fight (extra "boss", see {@code combat.py}): a creature of the game gives them its
 * way to walk and to hunt; the bar of life, the phases and the attacks, each with its Action of Blender, come from the scene.
 */
public final class Bosses {
    private static final String TAG = "blendermine_boss.", HELPER = "blendermine_helper.";
    private static final Identifier PACE = Identifier.fromNamespaceAndPath("blendermine", "boss_pace");
    private static final int SEEN = 48, MAX_HELPERS = 12;

    private static final class Boss {
        final Mob mob;
        final String scene;
        final ServerBossEvent bar;
        final Map<String, Long> ready = new HashMap<>();
        int phase = -1;
        JsonObject attack;
        long since, rest;
        boolean struck;
        Vec3 dash;
        final Set<Integer> touched = new HashSet<>();

        Boss(Mob mob, String scene) {
            this.mob = mob;
            this.scene = scene;
            bar = new ServerBossEvent(UUID.randomUUID(), mob.getDisplayName(), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS);
        }
    }

    /** What is kept of the boss of a scene: who it is, and when it was beaten (or -1). */
    private record Kept(String mob, long beaten) {}

    private static final Map<UUID, Boss> bosses = new HashMap<>();
    private static final Map<String, Kept> kept = new HashMap<>();
    private static Path file;

    private Bosses() {}

    static void register() {
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            Boss boss = bosses.remove(entity.getUUID());
            if (boss != null) {
                beaten(boss);
            }
        });
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, base, taken, blocked) -> {
            Boss boss = bosses.get(entity.getUUID());
            Message said = boss == null ? null : said(boss.scene);
            if (said != null && !said.string("sound").isEmpty() && entity.level() instanceof ServerLevel level) {
                BuiltInRegistries.SOUND_EVENT.get(id(said.string("sound"))).ifPresent(sound ->
                        level.playSound(null, entity.getX(), entity.getY(), entity.getZ(), sound.value(), SoundSource.HOSTILE, 1.5F, 1));
            }
        });
    }

    private static Message said(String scene) {
        SceneModel model = WorldScenes.get() == null ? null : WorldScenes.get().shown(scene);
        return model == null ? null : model.extra("boss");
    }

    private static Identifier id(String name) {
        Identifier id = Identifier.tryParse(name.contains(":") ? name : "minecraft:" + name);
        return id == null ? Identifier.withDefaultNamespace("air") : id;
    }

    static void start(Path folder) {
        file = folder.resolve("bosses.json");
        kept.clear();
        try {
            if (Files.exists(file)) {
                JsonParser.parseString(Files.readString(file)).getAsJsonObject().entrySet().forEach(e -> {
                    JsonObject one = e.getValue().getAsJsonObject();
                    kept.put(e.getKey(), new Kept(one.get("mob").getAsString(), one.get("beaten").getAsLong()));
                });
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("The bosses that were beaten are forgotten", e);
        }
    }

    private static void keep(String scene, Kept now) {
        kept.put(scene, now);
        JsonObject json = new JsonObject();
        kept.forEach((id, one) -> {
            JsonObject o = new JsonObject();
            o.addProperty("mob", one.mob);
            o.addProperty("beaten", one.beaten);
            json.add(id, o);
        });
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, json.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("The bosses that were beaten are not remembered", e);
        }
    }

    static void loaded(Entity entity) {
        if (entity instanceof Mob mob && mob.isAlive()) {
            for (String tag : entity.entityTags()) {
                if (tag.startsWith(TAG)) {
                    bosses.putIfAbsent(entity.getUUID(), new Boss(mob, tag.substring(TAG.length())));
                }
            }
        }
    }

    static void unloaded(Entity entity) {
        Boss boss = bosses.remove(entity.getUUID());
        if (boss != null) {
            boss.bar.removeAllPlayers();
        }
    }

    /** The boss of the scene stands where the scene is, now; the one that was there leaves. Null if the scene has none. */
    static Mob summon(ServerLevel level, SceneEntry entry) {
        Message said = said(entry.id());
        if (said == null) {
            return null;
        }
        for (Boss boss : List.copyOf(bosses.values())) {
            if (boss.scene.equals(entry.id())) {
                boss.mob.discard();
                unloaded(boss.mob);
            }
        }
        var type = BuiltInRegistries.ENTITY_TYPE.getValue(id(said.string("mob")));
        Entity made = type == null ? null : type.create(level, EntitySpawnReason.COMMAND);
        if (!(made instanceof Mob mob)) {
            BlenderMine.LOG.warn("The boss {}: no creature is called {}", entry.name(), said.string("mob"));
            return null;
        }
        mob.snapTo(entry.x(), entry.y(), entry.z(), entry.yaw(), 0);
        mob.setYBodyRot(entry.yaw());
        mob.setYHeadRot(entry.yaw());
        mob.setPersistenceRequired();
        mob.setSilent(true);
        mob.setCanPickUpLoot(false);
        ((MobAccessor) mob).blendermine$lootTable(Optional.empty());
        mob.addTag(TAG + entry.id());
        base(mob, Attributes.MAX_HEALTH, Math.clamp(said.number("health", 200), 1, 1024));
        base(mob, Attributes.ARMOR, said.number("armor", 0));
        base(mob, Attributes.KNOCKBACK_RESISTANCE, said.number("firm", 0));
        base(mob, Attributes.FOLLOW_RANGE, SEEN);
        mob.setHealth(mob.getMaxHealth());
        SceneLooks.give(mob, entry.id());
        if (entry.wearer().isEmpty()) {
            WorldScenes.get().update(entry.wornBy(SceneLooks.WEARER));
        }
        level.addFreshEntity(mob);
        loaded(mob);
        keep(entry.id(), new Kept(mob.getUUID().toString(), -1));
        level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), SoundEvents.WITHER_SPAWN, SoundSource.HOSTILE, 0.8F, 1.2F);
        return mob;
    }

    private static void base(Mob mob, Holder<Attribute> attribute, double value) {
        var found = mob.getAttribute(attribute);
        if (found != null) {
            found.setBaseValue(value);
        }
    }

    private static void beaten(Boss boss) {
        boss.bar.removeAllPlayers();
        ServerLevel level = (ServerLevel) boss.mob.level();
        keep(boss.scene, new Kept(boss.mob.getUUID().toString(), level.getServer().overworld().getGameTime()));
        Message said = said(boss.scene);
        if (said == null) {
            return;
        }
        for (JsonElement one : said.json.getAsJsonArray("loot")) {
            JsonArray loot = one.getAsJsonArray();
            Item item = BuiltInRegistries.ITEM.getValue(id(loot.get(0).getAsString()));
            for (int left = Math.clamp(loot.get(1).getAsInt(), 0, 640); left > 0; left -= item.getDefaultMaxStackSize()) {
                boss.mob.spawnAtLocation(level, new ItemStack(item, Math.min(left, item.getDefaultMaxStackSize())));
            }
        }
        level.playSound(null, boss.mob.getX(), boss.mob.getY(), boss.mob.getZ(), SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.HOSTILE, 1, 1);
    }

    static void tick(MinecraftServer server, SceneServer scenes) {
        if (server.getTickCount() % 10 == 4) {
            scenes.extras("boss", (entry, model) -> come(server, entry, model.extra("boss")));
        }
        for (Boss boss : List.copyOf(bosses.values())) {
            Message said = said(boss.scene);
            if (said == null) { // its scene is gone, or is no boss any longer
                if (scenes.get(boss.scene) == null || scenes.shown(boss.scene) != null) {
                    boss.mob.discard();
                    unloaded(boss.mob);
                }
                continue;
            }
            if (boss.mob.isAlive()) {
                fight(boss, said, (ServerLevel) boss.mob.level());
            }
        }
    }

    private static boolean fights(ServerPlayer player) {
        return player.isAlive() && !player.isCreative() && !player.isSpectator();
    }

    private static void come(MinecraftServer server, SceneEntry entry, Message said) {
        if (!said.string("trigger").equals("near")) {
            return;
        }
        Kept known = kept.get(entry.id());
        if (known != null) {
            double again = said.number("again", 0);
            if (known.beaten < 0 || again <= 0 || server.overworld().getGameTime() - known.beaten < again * 20) {
                return; // it is somewhere, or beaten
            }
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (entry.dimension().equals(level.dimension().identifier().toString())
                    && level.players().stream().anyMatch(p -> fights(p) && entry.distanceTo(p.getX(), p.getY(), p.getZ()) < said.number("radius", 12))) {
                summon(level, entry);
            }
        }
    }

    private static void fight(Boss boss, Message said, ServerLevel level) {
        Mob mob = boss.mob;
        long now = level.getGameTime();
        if (now % 10 == 0) {
            boss.bar.setName(Component.literal(said.string("name")));
            boss.bar.setColor(BossEvent.BossBarColor.valueOf(said.string("color").toUpperCase(Locale.ROOT)));
            boss.bar.setDarkenScreen(said.flag("dark"));
            for (ServerPlayer player : level.players()) {
                if (player.distanceTo(mob) < SEEN) {
                    boss.bar.addPlayer(player);
                }
            }
            for (ServerPlayer player : List.copyOf(boss.bar.getPlayers())) {
                if (player.level() != level || player.distanceTo(mob) > SEEN + 8 || player.isRemoved()) {
                    boss.bar.removePlayer(player);
                }
            }
        }
        float life = mob.getHealth() / mob.getMaxHealth();
        boss.bar.setProgress(Math.clamp(life, 0, 1));
        JsonArray phases = said.json.getAsJsonArray("phases");
        int phase = 0;
        while (phase < phases.size() && life <= phases.get(phase).getAsJsonObject().get("below").getAsFloat()) {
            phase++;
        }
        JsonObject own = phase == 0 ? null : phases.get(phase - 1).getAsJsonObject();
        double pace = own == null ? 1 : own.get("speed").getAsDouble(), force = own == null ? 1 : own.get("damage").getAsDouble(), haste = own == null ? 1 : own.get("haste").getAsDouble();
        if (phase != boss.phase || now % 40 == 0) {
            base(mob, Attributes.ATTACK_DAMAGE, said.number("damage", 6) * force);
            var speed = mob.getAttribute(Attributes.MOVEMENT_SPEED);
            if (speed != null) {
                speed.removeModifier(PACE);
                speed.addTransientModifier(new AttributeModifier(PACE, said.number("speed", 1) * pace - 1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
        }
        if (phase != boss.phase) {
            if (phase > boss.phase && boss.phase >= 0) {
                String text = own.get("text").getAsString();
                for (ServerPlayer player : boss.bar.getPlayers()) {
                    if (!text.isEmpty()) {
                        player.sendSystemMessage(Component.literal("<" + said.string("name") + "> " + text));
                    }
                }
                level.sendParticles(ParticleTypes.ANGRY_VILLAGER, mob.getX(), mob.getY(0.8), mob.getZ(), 12, mob.getBbWidth() / 2, 0.4, mob.getBbWidth() / 2, 0);
                level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), SoundEvents.RAVAGER_ROAR, SoundSource.HOSTILE, 1.5F, 0.8F);
            }
            boss.phase = phase;
        }
        LivingEntity target = mob.getTarget();
        if (target == null || !target.isAlive()) {
            target = level.players().stream().filter(p -> fights(p) && p.distanceTo(mob) < 32).min(java.util.Comparator.comparingDouble(p -> p.distanceTo(mob))).orElse(null);
            mob.setTarget(target);
        }
        if (boss.attack != null) {
            attack(boss, said, level, target, now, force, haste);
        } else if (target != null && now >= boss.rest) {
            choose(boss, said, target, now);
        }
    }

    private static void choose(Boss boss, Message said, LivingEntity target, long now) {
        List<JsonObject> may = new ArrayList<>();
        double away = Math.max(0, target.distanceTo(boss.mob) - boss.mob.getBbWidth() / 2);
        for (JsonElement e : said.json.getAsJsonArray("attacks")) {
            JsonObject one = e.getAsJsonObject();
            if (one.get("phase").getAsInt() <= boss.phase + 1 && away <= one.get("reach").getAsDouble() && now >= boss.ready.getOrDefault(one.get("name").getAsString(), 0L)
                    && !(one.get("do").getAsString().equals("summon") && helpers(boss) >= MAX_HELPERS)) {
                may.add(one);
            }
        }
        if (may.isEmpty()) {
            return;
        }
        boss.attack = may.get(boss.mob.getRandom().nextInt(may.size()));
        boss.since = now;
        boss.struck = false;
        boss.dash = null;
        boss.touched.clear();
        JsonObject json = Message.json("scene_clip");
        json.addProperty("entity", boss.mob.getUUID().toString());
        json.addProperty("clip", boss.attack.get("clip").getAsString());
        WorldScenes.get().broadcast(Message.of(json));
    }

    private static int helpers(Boss boss) {
        return boss.mob.level().getEntities(boss.mob, boss.mob.getBoundingBox().inflate(SEEN), e -> e.entityTags().contains(HELPER + boss.scene)).size();
    }

    private static void attack(Boss boss, Message said, ServerLevel level, LivingEntity target, long now, double force, double haste) {
        Mob mob = boss.mob;
        JsonObject one = boss.attack;
        String kind = one.get("do").getAsString();
        double seconds = (now - boss.since) / 20.0, moment = one.get("moment").getAsDouble(), damage = one.get("damage").getAsDouble() * force, push = one.get("push").getAsDouble();
        boolean charges = kind.equals("charge");
        if (boss.dash == null) { // it stays where it is, and looks at whom it attacks
            mob.getNavigation().stop();
            mob.setDeltaMovement(mob.getDeltaMovement().multiply(0.4, 1, 0.4));
            if (target != null && !boss.struck) {
                double dx = target.getX() - mob.getX(), dz = target.getZ() - mob.getZ();
                float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                mob.setYRot(yaw);
                mob.setYBodyRot(yaw);
                mob.setYHeadRot(yaw);
            }
        }
        if (!boss.struck && seconds >= moment) {
            boss.struck = true;
            strike(boss, one, kind, level, target, damage, push);
        }
        if (boss.dash != null) {
            mob.setDeltaMovement(boss.dash.x, mob.getDeltaMovement().y, boss.dash.z);
            mob.needsSync = true;
            for (Entity near : level.getEntities(mob, mob.getBoundingBox().inflate(0.6), e -> e instanceof LivingEntity && !friend(boss, e))) {
                if (boss.touched.add(near.getId())) {
                    Shots.hurt(level, mob, (LivingEntity) near, damage, push * 2, boss.dash);
                }
            }
            level.sendParticles(ParticleTypes.CLOUD, mob.getX(), mob.getY() + 0.1, mob.getZ(), 2, 0.3, 0.05, 0.3, 0.02);
        }
        if (seconds >= Math.max(one.get("seconds").getAsDouble(), moment + (charges ? 0.8 : 0.3))) {
            boss.ready.put(one.get("name").getAsString(), now + Math.round(one.get("every").getAsDouble() * 20 / haste));
            boss.rest = now + Math.round(15 / haste);
            boss.attack = null;
            boss.dash = null;
        }
    }

    private static boolean friend(Boss boss, Entity e) {
        return e == boss.mob || !e.isAlive() || e.entityTags().contains(HELPER + boss.scene) || e instanceof ServerPlayer player && !fights(player);
    }

    private static void strike(Boss boss, JsonObject one, String kind, ServerLevel level, LivingEntity target, double damage, double push) {
        Mob mob = boss.mob;
        double reach = one.get("reach").getAsDouble() + mob.getBbWidth() / 2;
        Vec3 ahead = Vec3.directionFromRotation(0, mob.yBodyRot), at = mob.position();
        switch (kind) {
            case "strike", "slam" -> {
                boolean around = kind.equals("slam");
                for (Entity near : level.getEntities(mob, mob.getBoundingBox().inflate(reach), e -> e instanceof LivingEntity && !friend(boss, e))) {
                    Vec3 to = near.position().subtract(at).multiply(1, 0, 1);
                    if (to.length() - near.getBbWidth() / 2 > reach || !around && to.length() > 0.8 && to.normalize().dot(ahead) < 0.35) {
                        continue;
                    }
                    if (Shots.hurt(level, mob, (LivingEntity) near, damage, push, to) && around && push > 0) {
                        near.setDeltaMovement(near.getDeltaMovement().add(0, 0.35 + 0.25 * push, 0));
                        Shots.moved(near);
                    }
                }
                if (around) {
                    for (int i = 0; i < 24; i++) {
                        double a = Math.PI * 2 * i / 24;
                        level.sendParticles(ParticleTypes.CLOUD, at.x + Math.cos(a) * reach * 0.7, at.y + 0.15, at.z + Math.sin(a) * reach * 0.7, 2, 0.2, 0.05, 0.2, 0.05);
                    }
                    level.sendParticles(ParticleTypes.EXPLOSION, at.x, at.y + 0.3, at.z, 3, 0.8, 0.1, 0.8, 0);
                    level.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE, SoundSource.HOSTILE, 1, 0.8F);
                } else {
                    level.playSound(null, at.x, at.y, at.z, SoundEvents.PLAYER_ATTACK_SWEEP, SoundSource.HOSTILE, 1, 0.6F);
                }
            }
            case "charge" -> {
                Vec3 to = target == null ? ahead : target.position().subtract(at).multiply(1, 0, 1);
                boss.dash = (to.length() < 0.1 ? ahead : to.normalize()).scale(Math.clamp(one.get("reach").getAsDouble() / 16, 0.4, 1.4));
                level.playSound(null, at.x, at.y, at.z, SoundEvents.RAVAGER_ATTACK, SoundSource.HOSTILE, 1.2F, 0.8F);
            }
            case "shoot" -> {
                if (!one.has("shot")) {
                    return;
                }
                Vec3 from = new Vec3(at.x, mob.getY(0.75), at.z).add(ahead.scale(mob.getBbWidth() / 2 + 0.3));
                Vec3 to = target == null ? ahead : target.getBoundingBox().getCenter().subtract(from);
                int many = Math.clamp(one.get("many").getAsInt(), 1, 24);
                for (int i = 0; i < many; i++) {
                    Vec3 way = to.normalize().yRot((float) Math.toRadians((i - (many - 1) / 2.0) * 9));
                    Shots.fire(level, mob, boss.scene, one.get("shot").getAsString(), from, way.scale(22), 0,
                            new Shots.Load(damage, 0, one.has("explosion") ? one.get("explosion").getAsDouble() : 0, push));
                }
                level.playSound(null, at.x, at.y, at.z, SoundEvents.BLAZE_SHOOT, SoundSource.HOSTILE, 1, 0.8F);
            }
            case "summon" -> {
                var type = BuiltInRegistries.ENTITY_TYPE.getValue(id(one.get("creature").getAsString()));
                int many = Math.min(Math.clamp(one.get("many").getAsInt(), 1, 24), MAX_HELPERS - helpers(boss));
                for (int i = 0; i < many; i++) {
                    double a = Math.PI * 2 * i / many + 0.4;
                    if (!(type.create(level, EntitySpawnReason.MOB_SUMMONED) instanceof Mob helper)) {
                        return;
                    }
                    helper.snapTo(at.x + Math.cos(a) * (mob.getBbWidth() / 2 + 1.5), at.y + 0.1, at.z + Math.sin(a) * (mob.getBbWidth() / 2 + 1.5), mob.getYRot(), 0);
                    helper.addTag(HELPER + boss.scene);
                    ((MobAccessor) helper).blendermine$lootTable(Optional.empty());
                    level.addFreshEntity(helper);
                    if (target != null) {
                        helper.setTarget(target);
                    }
                    level.sendParticles(ParticleTypes.POOF, helper.getX(), helper.getY(0.5), helper.getZ(), 12, 0.3, 0.5, 0.3, 0.02);
                }
                level.playSound(null, at.x, at.y, at.z, SoundEvents.EVOKER_CAST_SPELL, SoundSource.HOSTILE, 1, 1);
            }
            default -> {
            }
        }
    }

    /** For the tests: the creature, its phase, and what it is doing. */
    public static String state(String scene) {
        return bosses.values().stream().filter(b -> b.scene.equals(scene)).findFirst()
                .map(b -> b.mob.getHealth() + " " + b.phase + " " + (b.attack == null ? "-" : b.attack.get("do").getAsString()) + " " + b.bar.getPlayers().size()).orElse("none");
    }

    static void clear() {
        bosses.clear();
        kept.clear();
        file = null;
    }
}
