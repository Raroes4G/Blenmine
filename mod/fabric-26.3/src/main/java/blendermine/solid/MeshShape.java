package blendermine.solid;

import blendermine.core.solid.Triangles;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.Direction.Axis;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The Blender meshes near an entity, as Minecraft's movement code sees them: one more shape to collide with. It holds
 * triangles rather than boxes, so it answers {@link #collide} itself.
 */
public final class MeshShape extends VoxelShape {
    private final Triangles triangles;
    private final double[] area;

    MeshShape(Triangles triangles, AABB area) {
        super(BitSetDiscreteVoxelShape.withFilledBounds(1, 1, 1, 0, 0, 0, 1, 1, 1));
        this.triangles = triangles;
        this.area = box(area);
    }

    static double[] box(AABB box) {
        return new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ};
    }

    @Override
    public double collide(Axis axis, AABB moving, double distance) {
        return triangles.sweep(axis.ordinal(), box(moving), distance);
    }

    public boolean touches(AABB box) {
        return triangles.touches(box(box));
    }

    /** Only asked for the height of a step: that of the ground ahead, if one can walk on it. */
    @Override
    public DoubleList getCoords(Axis axis) {
        int i = axis.ordinal();
        if (axis != Axis.Y) {
            return DoubleArrayList.of(area[i], area[i + 3]);
        }
        double ground = triangles.ground(area);
        return DoubleArrayList.of(area[1], ground > area[1] + 1e-4 ? ground : area[1] + 1e-4);
    }
}
