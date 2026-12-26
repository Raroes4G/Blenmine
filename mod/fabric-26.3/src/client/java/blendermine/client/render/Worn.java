package blendermine.client.render;

import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.world.SceneEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/** Scenes that are the look of mobs and players. */
public final class Worn {
    /** A loop of the animation goes with two steps of the legs of the game. */
    private static final float STRIDE = (float) (2 * Math.PI / 0.6662);

    /** Creatures with the look of a scene: their uuid, the id of the scene. Told by the server. */
    private static final java.util.Map<String, String> LOOKS = new java.util.concurrent.ConcurrentHashMap<>();

    /** What creatures do now, told by the server: the clip, and when it began. */
    private record Playing(String clip, long since) {}

    private static final java.util.Map<String, Playing> PLAYING = new java.util.concurrent.ConcurrentHashMap<>();

    private Worn() {}

    public static void plays(String entity, String clip) {
        PLAYING.put(entity, new Playing(clip, System.nanoTime()));
    }

    /** The frame of a strike of who holds this scene, or -1 when it does not strike. */
    static float strike(ClientScene scene, LivingEntity holder, float partial) {
        com.google.gson.JsonObject clips = holder == null || scene.model() == null || scene.model().animation() == null ? null : clips(scene);
        float swing = clips == null ? 0 : holder.getSwingAnimation(partial);
        float[] chosen = swing <= 0 ? null : clip(clips, "attack", swing, false);
        return chosen == null ? -1 : chosen[0];
    }

    public static void looks(com.google.gson.JsonObject items) {
        LOOKS.clear();
        items.entrySet().forEach(e -> LOOKS.put(e.getKey(), e.getValue().getAsString()));
        blendermine.Hitboxes.client = Worn::hitbox;
    }

    /** As big as the scene it looks like, if the scene says so (see {@link blendermine.Hitboxes}). */
    static float[] hitbox(Entity entity) {
        String look = LOOKS.get(entity.getUUID().toString());
        Studio studio = BlenderMineClient.studio();
        if (look == null || studio == null) {
            return null;
        }
        ClientScene scene = studio.scene(look);
        return scene == null ? null : blendermine.Hitboxes.of(scene.model());
    }

    /** Now and then: creatures whose look changed size take it, as the server does. */
    public static void sizes(Minecraft mc) {
        if (mc.level == null || LOOKS.isEmpty() || mc.level.getGameTime() % 40 != 0) {
            return;
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            float[] box = entity instanceof LivingEntity living ? hitbox(entity) : null;
            if (box != null && (Math.abs(entity.getBbWidth() - box[0] * ((LivingEntity) entity).getScale()) > 0.01F)) {
                entity.refreshDimensions();
            }
        }
    }

    public static void clear() {
        LOOKS.clear();
        PLAYING.clear();
    }

    /** The scene to show instead of this entity, or null. One for this very entity comes first. */
    public static ClientScene of(Entity entity) {
        Studio studio = BlenderMineClient.studio();
        if (studio == null) {
            return null;
        }
        String look = LOOKS.get(entity.getUUID().toString());
        if (look != null) {
            for (ClientScene scene : studio.scenes()) {
                if (scene.entry().id().equals(look) && !scene.entry().hidden() && scene.model() != null) {
                    return scene;
                }
            }
        }
        ClientScene found = null;
        for (ClientScene scene : studio.scenes()) {
            String wearer = scene.entry().wearer();
            if (wearer.isEmpty() || scene.entry().hidden() || scene.model() == null) {
                continue;
            }
            if (wearer.indexOf(':') < 0) {
                if (wearer.equals(entity.getUUID().toString())) {
                    return scene;
                }
            } else if (wearer.equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString())) {
                found = scene;
            }
        }
        return found;
    }

    static boolean visible(Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        return !entity.isInvisible() && (entity != mc.getCameraEntity() || !mc.options.getCameraType().isFirstPerson() || Picture.now() != null || Views.now() != null);
    }

    static SceneEntry place(SceneEntry entry, Entity entity, float partial) {
        Vec3 at = entity.getPosition(partial);
        float yaw = entity instanceof LivingEntity living ? Mth.rotLerp(partial, living.yBodyRotO, living.yBodyRot) : entity.getViewYRot(partial);
        return entry.at(entry.dimension(), at.x, at.y, at.z, yaw).scaled(entry.scale() * (entity instanceof LivingEntity living ? living.getScale() * living.getAgeScale() : 1));
    }

    /** How far in a loop of the animation, from 0 to 1; or -1 to follow the time of the world. */
    static float stride(Entity entity, float partial) {
        return entity instanceof LivingEntity living ? Mth.positiveModulo(living.walkAnimation.position(partial), STRIDE) / STRIDE : -1;
    }

    /**
     * The frame of the animation of the scene to show for this creature, or -1 for the time of the world. With actions or
     * markers named after what it does (see {@code bake.py}, "clips"), the one it does now: it dies, is hurt, attacks, is in
     * the air or swims, runs, walks, or rests. Without any, the whole timeline is two steps.
     */
    public static float frame(ClientScene scene, Entity entity, float partial) {
        blendermine.core.scene.SceneModel.Animation animation = scene.model().animation();
        float stride = stride(entity, partial);
        if (animation == null || stride < 0) {
            return stride < 0 ? -1 : 0;
        }
        com.google.gson.JsonObject clips = clips(scene);
        if (clips == null || !(entity instanceof LivingEntity living)) {
            return stride * (animation.frames - 1);
        }
        float seconds = (entity.tickCount + partial) / 20F, speed = living.walkAnimation.speed(partial);
        float[] chosen = null;
        if (living.deathTime > 0 || living.isDeadOrDying()) {
            chosen = clip(clips, "death", Math.min(1, (living.deathTime + partial) / 20F), false);
        }
        Playing playing = chosen == null ? PLAYING.get(entity.getUUID().toString()) : null;
        if (playing != null && clips.has(playing.clip)) {
            float since = (System.nanoTime() - playing.since) / 1e9F;
            int count = clips.getAsJsonArray(playing.clip).get(1).getAsInt();
            float fps = clips.has("fps") ? clips.get("fps").getAsFloat() : 24;
            if (since * fps < count) {
                chosen = clip(clips, playing.clip, since * fps / Math.max(1, count - 1), false);
            } else {
                PLAYING.remove(entity.getUUID().toString());
            }
        }
        if (chosen == null && living.hurtTime > 0) {
            chosen = clip(clips, "hurt", 1 - (living.hurtTime - partial) / Math.max(1, living.hurtDuration), false);
        }
        if (chosen == null && living.getSwingAnimation(partial) > 0) {
            chosen = clip(clips, "attack", living.getSwingAnimation(partial), false);
        }
        if (chosen == null && living.isInWater() && !living.onGround()) {
            chosen = clip(clips, "swim", seconds, true);
        }
        if (chosen == null && !living.onGround() && !living.isPassenger() && !living.isInWater()) {
            chosen = clip(clips, "jump", seconds, true);
        }
        if (chosen == null && speed > 0.6F) {
            chosen = clip(clips, "run", stride, true);
        }
        if (chosen == null && speed > 0.05F) {
            chosen = clip(clips, "walk", stride, true);
        }
        if (chosen == null) {
            chosen = clip(clips, "idle", seconds, true);
        }
        if (chosen != null) {
            return chosen[0];
        }
        return speed > 0.05F ? stride * (animation.frames - 1) : 0;
    }

    private static com.google.gson.JsonObject clips(ClientScene scene) {
        blendermine.core.link.Message message = scene.model().extra("clips");
        return message == null || !message.json.has("clips") ? null : message.json.getAsJsonObject("clips");
    }

    /** @param at from 0 to 1 for what is done once; in seconds, or a part of a stride, for what loops */
    private static float[] clip(com.google.gson.JsonObject clips, String kind, float at, boolean loop) {
        if (!clips.has(kind)) {
            return null;
        }
        com.google.gson.JsonArray range = clips.getAsJsonArray(kind);
        int first = range.get(0).getAsInt(), count = Math.max(1, range.get(1).getAsInt());
        float fps = clips.has("fps") ? clips.get("fps").getAsFloat() : 24;
        float into = loop ? (at <= 1.0001F && kind.matches("walk|run") ? at * (count - 1) : Mth.positiveModulo(at * fps, count)) : Math.clamp(at, 0, 1) * (count - 1);
        return new float[] {first + Math.min(into, count - 1)};
    }
}
