package blendermine.server;

import blendermine.core.link.Message;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.entity.Entity;

/**
 * Creatures of the game that have the look of a scene: a mob keeps what it does (a wolf follows, a zombie attacks)
 * and the players who have Blenmine see the scene instead. The look is kept in a tag of the entity, so it lasts;
 * those without Blenmine see the mob as it is.
 */
final class SceneLooks {
    static final String TAG = "blendermine_look:";
    /** What a scene is worn by once it is the look of creatures: it is no longer shown where it stands. */
    static final String WEARER = "creatures";

    private static final Map<UUID, String> looks = new HashMap<>();
    private static boolean changed;

    private SceneLooks() {}

    /** The entity looks like the scene from now on; "" for its own look. */
    static void give(Entity entity, String scene) {
        entity.entityTags().stream().filter(t -> t.startsWith(TAG)).toList().forEach(entity::removeTag);
        if (!scene.isEmpty()) {
            entity.addTag(TAG + scene);
        }
        loaded(entity);
        if (scene.isEmpty() && looks.remove(entity.getUUID()) != null) {
            changed = true;
        }
        entity.refreshDimensions(); // as big as its look, or as itself again
    }

    static void loaded(Entity entity) {
        for (String tag : entity.entityTags()) {
            if (tag.startsWith(TAG) && !tag.substring(TAG.length()).equals(looks.put(entity.getUUID(), tag.substring(TAG.length())))) {
                changed = true;
            }
        }
    }

    static void unloaded(Entity entity) {
        if (looks.remove(entity.getUUID()) != null) {
            changed = true;
        }
    }

    /** Once a tick at most, what changed goes to every player. */
    static void tick(SceneServer scenes) {
        if (changed) {
            changed = false;
            scenes.broadcast(message());
        }
    }

    /** A scene saved with another size: its creatures take it. */
    static void sizes(net.minecraft.server.MinecraftServer server) {
        if (server.getTickCount() % 40 != 0 || looks.isEmpty()) {
            return;
        }
        for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
            for (UUID uuid : looks.keySet()) {
                Entity entity = level.getEntity(uuid);
                float[] box = entity == null ? null : blendermine.Hitboxes.of(entity);
                if (entity instanceof net.minecraft.world.entity.LivingEntity living && box != null
                        && (Math.abs(entity.getBbWidth() - box[0] * living.getScale()) > 0.01F || Math.abs(entity.getBbHeight() - box[1] * living.getScale()) > 0.01F)) {
                    entity.refreshDimensions();
                }
            }
        }
    }

    static Message message() {
        JsonObject json = Message.json("scene_looks");
        JsonObject items = new JsonObject();
        looks.forEach((uuid, scene) -> items.addProperty(uuid.toString(), scene));
        json.add("items", items);
        return Message.of(json);
    }

    static void clear() {
        looks.clear();
        changed = false;
    }
}
