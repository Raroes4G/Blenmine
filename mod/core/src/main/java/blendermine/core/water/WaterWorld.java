package blendermine.core.water;

import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.world.SceneEntry;

/** The scenes that change the water, as one side (the client or the server) knows them. */
public interface WaterWorld {
    interface Visitor {
        /**
         * @param model     all of the scene
         * @param animation what plays, or null
         * @param still     the time is the one of Blender's timeline
         * @param motion    what its scripts move, or null
         */
        void water(SceneEntry entry, Water water, SceneModel model, SceneModel.Animation animation, boolean still, Motion motion);
    }

    void waters(String dimension, Visitor visitor);
}
