package blendermine;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneServer;
import net.minecraft.world.entity.Entity;

/**
 * A creature with the look of a scene may be touched where the scene is, rather than where the mob would be: the scene
 * says how wide and how high (extra "look", see {@code gameplay.py}). The server and the players work it out the same.
 */
public final class Hitboxes {
    public static final String TAG = "blendermine_look:";
    /** On the client: the width and height of the look of an entity, or null. Set by the client side. */
    public static volatile java.util.function.Function<Entity, float[]> client = entity -> null;

    private Hitboxes() {}

    public static float[] of(Entity entity) {
        return entity.level().isClientSide() ? client.apply(entity) : server(entity);
    }

    private static float[] server(Entity entity) {
        SceneServer scenes = blendermine.server.WorldScenes.get();
        if (scenes == null) {
            return null;
        }
        for (String tag : entity.entityTags()) {
            if (tag.startsWith(TAG)) {
                return of(scenes.shown(tag.substring(TAG.length())));
            }
        }
        return null;
    }

    /** Width and height, in blocks, before the scale of the creature; or null. */
    public static float[] of(SceneModel model) {
        Message look = model == null ? null : model.extra("look");
        if (look == null || !look.json.has("hitbox")) {
            return null;
        }
        var box = look.json.getAsJsonArray("hitbox");
        return new float[] {Math.clamp(box.get(0).getAsFloat(), 0.1F, 16), Math.clamp(box.get(1).getAsFloat(), 0.1F, 32)};
    }
}
