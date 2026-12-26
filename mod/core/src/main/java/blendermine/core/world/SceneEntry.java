package blendermine.core.world;

import com.google.gson.JsonObject;

/**
 * A Blender scene placed in a Minecraft world. Immutable.
 *
 * @param linked   the project outside of the world it comes from (a path of the computer that edits it), or ""
 * @param ahead    the world's copy has changes the linked project does not have
 * @param playing  its animation plays in the world
 * @param hidden   nothing of it is in the world, until it is shown or opened in Blender again
 * @param wearer   what this scene is the look of, instead of being somewhere: the UUID of an entity, a type like
 *                 {@code minecraft:pig} for all of them, or ""
 * @param revision raised every time its display is saved; 0 before the first
 * @param of       the scene whose display it shows, when it appeared by itself in the world: it has no files of its own. "" for all the others
 * @param since    the tick of the world at which its water was last changed, for waves that go on without an animation; -1 before
 */
public record SceneEntry(String id, String name, String dimension, double x, double y, double z, float yaw, float scale, String linked, boolean ahead,
                         boolean playing, boolean hidden, String wearer, int revision, long since, String of) {

    public SceneEntry {
        if (!validId(id)) {
            throw new IllegalArgumentException("Bad scene id");
        }
    }

    /** Ids are names of folders: nothing else may get there. */
    public static boolean validId(String id) {
        return id.matches("[0-9a-z]{1,32}");
    }

    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("id", id);
        json.addProperty("name", name);
        json.addProperty("dimension", dimension);
        json.addProperty("x", x);
        json.addProperty("y", y);
        json.addProperty("z", z);
        json.addProperty("yaw", yaw);
        json.addProperty("scale", scale);
        json.addProperty("linked", linked);
        json.addProperty("ahead", ahead);
        json.addProperty("playing", playing);
        json.addProperty("hidden", hidden);
        json.addProperty("wearer", wearer);
        json.addProperty("revision", revision);
        json.addProperty("since", since);
        if (!of.isEmpty()) {
            json.addProperty("of", of);
        }
        return json;
    }

    public static SceneEntry fromJson(JsonObject json) {
        return new SceneEntry(json.get("id").getAsString(), json.get("name").getAsString(), json.get("dimension").getAsString(), json.get("x").getAsDouble(),
                json.get("y").getAsDouble(), json.get("z").getAsDouble(), json.get("yaw").getAsFloat(), json.get("scale").getAsFloat(),
                json.get("linked").getAsString(), json.get("ahead").getAsBoolean(), json.get("playing").getAsBoolean(),
                json.has("hidden") && json.get("hidden").getAsBoolean(), json.has("wearer") ? json.get("wearer").getAsString() : "", json.get("revision").getAsInt(),
                json.has("since") ? json.get("since").getAsLong() : -1, json.has("of") ? json.get("of").getAsString() : "");
    }

    public SceneEntry at(String dimension, double x, double y, double z, float yaw) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    public SceneEntry named(String name) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    public SceneEntry scaled(float scale) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    public SceneEntry playing(boolean playing) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    public SceneEntry hidden(boolean hidden) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    public SceneEntry wornBy(String wearer) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    public SceneEntry linkedTo(String linked, boolean ahead) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    /** Its template was saved again. */
    SceneEntry revised(int revision) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, since, of);
    }

    /** It appeared by itself in a new part of the world. */
    public boolean generated() {
        return !of.isEmpty();
    }

    SceneEntry since(long tick) {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision, tick, of);
    }

    SceneEntry saved() {
        return new SceneEntry(id, name, dimension, x, y, z, yaw, scale, linked, ahead, playing, hidden, wearer, revision + 1, since, of);
    }

    /** It has a place of its own in the world. */
    public boolean placed() {
        return !hidden && wearer.isEmpty();
    }

    public boolean shownIn(String dimension) {
        return placed() && this.dimension.equals(dimension);
    }

    public double distanceTo(double px, double py, double pz) {
        return Math.sqrt((px - x) * (px - x) + (py - y) * (py - y) + (pz - z) * (pz - z));
    }
}
