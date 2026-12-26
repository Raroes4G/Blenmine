package blendermine.core.client;

import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.solid.SolidScene;
import blendermine.core.world.SceneEntry;

/** A scene as a player's Minecraft knows it. */
public final class ClientScene {
    private SceneEntry entry;
    private SceneModel model;
    private int revision;
    private boolean fetching;
    private boolean live;
    private float water;
    private final SolidScene solid = new SolidScene();
    private final Motion motion = new Motion();

    ClientScene(SceneEntry entry) {
        this.entry = entry;
    }

    /** One that is in no world: what an item of a creation looks like. */
    public static ClientScene still(String id, String name, SceneModel model) {
        ClientScene scene = new ClientScene(new SceneEntry(id, name, "", 0, 0, 0, 0, 1, "", false, true, false, "", 1, -1, ""));
        scene.model = model;
        return scene;
    }

    public SceneEntry entry() {
        return entry;
    }

    /** As if it were there, for who is placing it: the server has the last word. */
    public void preview(SceneEntry entry) {
        this.entry = entry;
    }

    void entry(SceneEntry entry) {
        this.entry = entry;
    }

    /** What to draw, or null as long as it is not there. */
    public SceneModel model() {
        return model;
    }

    /** Where the scripts of the world put its objects. */
    public Motion motion() {
        motion.scripts(model == null ? null : model.scripts());
        motion.physical(model == null ? null : model.physical());
        return motion;
    }

    /** What one cannot walk through, or null. */
    SolidScene solid(boolean moves) {
        if (model == null) {
            return null;
        }
        solid.update(model);
        solid.place(entry);
        solid.motion(moves ? motion() : null);
        return solid;
    }

    void model(SceneModel model, int revision) {
        this.model = model;
        this.revision = revision;
        this.fetching = false;
    }

    int revision() {
        return revision;
    }

    void revision(int revision) {
        this.revision = revision;
    }

    /** How far from it the water is its own, in blocks: none is 0, the whole dimension is infinite. */
    float water() {
        return water;
    }

    void water(float reach) {
        water = reach;
    }

    boolean outdated() {
        return !live && !fetching && entry.revision() > 0 && (model == null || revision != entry.revision());
    }

    /** It was asked for because it is near. */
    boolean fetched() {
        return fetching;
    }

    void fetching(boolean fetching) {
        this.fetching = fetching;
    }

    /** Blender is sending this scene: it shows the state of the editor, not the saved one. */
    public boolean live() {
        return live;
    }

    void live(boolean live) {
        this.live = live;
    }
}
