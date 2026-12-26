package blendermine.core.water;

import blendermine.core.scene.SceneModel;
import blendermine.core.water.Water.Key;
import blendermine.core.world.SceneEntry;
import java.util.Set;

/**
 * The waves of a scene from their beginning: what they have filled and broken at a moment is worked out from here, and from
 * nothing else. To go back in time is therefore to undo it, and everyone finds the same.
 */
public final class Story {
    /** Waves without an animation are followed this long, in seconds and in waves: after that, nothing new happens. */
    private static final double SHORTEST = 30, LONGEST = 120, WAVES = 12;
    private static final int STEPS = 240;

    private final SceneEntry entry;
    private final Water water;
    private final SceneModel.Animation animation;
    private final Water.Flow flow;
    /** In seconds. */
    public final double length;
    /** At which its waves began, in ticks of the world; where no timeline says it. */
    private final long since;

    private Story(SceneEntry entry, Water water, SceneModel.Animation animation, Water.Flow flow) {
        this.entry = entry;
        this.water = water;
        this.animation = animation;
        this.flow = flow;
        since = entry.since();
        if (flow != null) {
            length = flow.steps / flow.fps;
        } else if (animation != null) {
            length = animation.seconds();
        } else {
            length = Math.clamp(WAVES * 2 * Math.PI / Math.max(1e-3, Water.phaseRate(water.value(Key.WAVE_LENGTH), water.value(Key.WAVE_SPEED))), SHORTEST, LONGEST);
        }
    }

    /** The state of a water at a moment of the world, with its story if its waves pass the shore. */
    public static WaterState at(SceneEntry entry, Water water, SceneModel model, SceneModel.Animation animation, boolean still, double ticks) {
        Water.Flow flow = still && model != null ? model.flow() : null;
        if (flow != null) {
            if (flow.floods()) {
                Story story = new Story(entry, water, null, flow);
                return story.state(story.clamp((model.frame() - flow.start) / (double) flow.step / flow.fps), Double.NaN);
            }
        } else if (water.floods(animation) && !still) {
            if (animation != null && animation.changesWater()) {
                Story story = new Story(entry, water, animation, null);
                return story.state(ticks / 20 * animation.fps % animation.frames / animation.fps, ticks);
            }
            Story story = new Story(entry, water, null, null);
            return story.state(Math.max(0, (ticks - story.since) / 20), ticks);
        }
        return new WaterState(entry, water, animation, ticks, still);
    }

    private double clamp(double seconds) {
        return Math.clamp(seconds, 0, length);
    }

    /** In steps of this many seconds. */
    public double step() {
        return length / steps();
    }

    public int steps() {
        double there = flow != null ? flow.steps : animation != null ? animation.frames : STEPS;
        return (int) Math.clamp(there, 1, STEPS);
    }

    /** At a step from the beginning. */
    public WaterState at(int step) {
        double seconds = step * step();
        return state(seconds, since + seconds * 20);
    }

    /** @param ticks of the world, where no timeline says where the waves are; NaN for the water of the moment, as Blender says */
    WaterState state(double seconds, double ticks) {
        double[] grown = new double[Water.GROWN];
        if (flow != null) {
            return Double.isNaN(ticks) ? new WaterState(entry, water, grown, g -> water.at(null, 0, true, g), true, this, seconds)
                    : new WaterState(entry, water, grown, g -> flow.at(seconds * flow.fps, g), true, this, seconds);
        }
        return new WaterState(entry, water, grown, g -> water.at(animation, animation == null ? ticks : seconds * 20, false, g), true, this, seconds);
    }

    /** At any moment of Blender's timeline: for its renders. */
    public static WaterState frame(SceneEntry entry, Water water, SceneModel model, double frame) {
        Water.Flow flow = model.flow();
        if (flow == null || !flow.floods()) {
            return null;
        }
        Story story = new Story(entry, water, null, flow);
        double seconds = story.clamp((frame - flow.start) / flow.step / flow.fps);
        return story.state(seconds, 0);
    }

    /** The objects that move, as Blender says; null if it does not. */
    public Set<String> moving() {
        return flow == null ? null : flow.moving;
    }

    /** The highest a setting gets. */
    public float most(Key key) {
        return flow != null ? flow.most(key) : Math.max(water.value(key), animation == null ? 0 : animation.mostWater(key));
    }

    /** The same waves from the same place. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Story story && story.flow == flow && story.animation == animation && (flow != null || story.water == water && story.since == since)
                && story.entry.id().equals(entry.id()) && story.entry.x() == entry.x() && story.entry.z() == entry.z() && story.entry.yaw() == entry.yaw()
                && story.entry.scale() == entry.scale();
    }

    @Override
    public int hashCode() {
        return entry.id().hashCode();
    }
}
