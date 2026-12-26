package blendermine.client.render;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/** What is drawn of an entity, when it leans with a boat: the boat, and who sits in it. */
public interface Leans {
    /** @param around the place of the boat from the entity, or null when it does not lean */
    void blendermine$lean(Quaternionf turn, Vector3f around);

    Quaternionf blendermine$turn();

    Vector3f blendermine$around();
}
