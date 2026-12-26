package blendermine.solid;

import blendermine.core.solid.SolidWorld;
import blendermine.core.solid.Triangles;
import blendermine.server.WorldScenes;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** The solid objects of the Blender scenes in the movement of players and mobs. */
public final class Solids {
    /** What the client knows; set by the client. */
    public static Supplier<SolidWorld> client = () -> null;

    private Solids() {}

    private static SolidWorld of(Level level) {
        return level.isClientSide() ? client.get() : WorldScenes.get();
    }

    private static String dimension(Level level) {
        return level.dimension().identifier().toString();
    }

    /**
     * The moment an entity moves to. It is drawn at its new place one tick later than the objects of a scene would
     * be, and the client moves its entities before it counts the tick.
     */
    private static double time(Level level) {
        return level.getGameTime() + (level.isClientSide() ? 2 : 1);
    }

    private static boolean passes(Entity entity) {
        return entity != null && (entity.noPhysics || entity.isSpectator());
    }

    /** The surfaces in an area, or null. */
    public static MeshShape shape(Level level, Entity source, AABB area) {
        SolidWorld solids = of(level);
        if (solids == null || passes(source)) {
            return null;
        }
        Triangles triangles = solids.near(dimension(level), MeshShape.box(area), time(level));
        if (triangles == null) {
            return null;
        }
        MeshShape shape = new MeshShape(triangles, area);
        // a low box is the space under some feet: the ground at its very top is in it, as a block would be
        return shape.touches(area.getYsize() < 0.7 ? area.setMaxY(area.maxY + 5e-5) : area) ? shape : null;
    }

    /** Walking down a slope is not falling: the feet stay on it. */
    public static Vec3 stick(Entity entity, Vec3 wanted, Vec3 movement) {
        if (!entity.onGround() || wanted.y > 0 || movement.y != wanted.y || passes(entity)) {
            return movement;
        }
        double reach = Math.min(entity.maxUpStep(), movement.horizontalDistance() * 1.3 + 0.02);
        if (reach <= 0.02) {
            return movement;
        }
        AABB box = entity.getBoundingBox().move(movement);
        MeshShape below = shape(entity.level(), entity, box.expandTowards(0, -reach, 0));
        if (below == null) {
            return movement;
        }
        double down = below.collide(net.minecraft.core.Direction.Axis.Y, box, -reach);
        return down > -reach ? movement.add(0, down, 0) : movement;
    }

    /** The surface that a segment meets before {@code blocks} does, or {@code blocks}. */
    public static BlockHitResult clip(Level level, Vec3 from, Vec3 to, BlockHitResult blocks) {
        SolidWorld solids = of(level);
        if (solids == null || from.equals(to) || !solids.any(dimension(level))) {
            return blocks;
        }
        Vec3 end = blocks.getType() == HitResult.Type.MISS ? to : blocks.getLocation();
        double[] hit = solids.ray(dimension(level), point(from), point(end), time(level), false);
        return hit == null ? blocks : new MeshHit(from.lerp(end, hit[0]), new Vec3(hit[1], hit[2], hit[3]));
    }

    /** Nothing to look for otherwise. */
    public static boolean any(Level level) {
        SolidWorld solids = of(level);
        return solids != null && solids.any(dimension(level));
    }

    private static double[] point(Vec3 p) {
        return new double[] {p.x, p.y, p.z};
    }

    /** What a place is for a mob that looks for its way. */
    public static Triangles.Cell cell(Level level, int x, int y, int z) {
        return cell(level, x, y, z, 0.6);
    }

    /** @param width of the mob, in blocks: a narrow one goes through narrow ways */
    public static Triangles.Cell cell(Level level, int x, int y, int z, double width) {
        SolidWorld solids = of(level);
        return solids == null ? Triangles.Cell.FREE : solids.cell(dimension(level), x, y, z, time(level), width);
    }

    /** A wall between two places next to each other. */
    public static boolean walled(Level level, Vec3 from, Vec3 to) {
        SolidWorld solids = of(level);
        return solids != null && solids.ray(dimension(level), point(from), point(to), time(level), true) != null;
    }

    /** The height of the ground a mesh makes where a path goes, or NaN. */
    public static double floor(Level level, double x, double y, double z) {
        SolidWorld solids = of(level);
        return solids == null ? Double.NaN : solids.floor(dimension(level), x, y - 1, y + 0.5, z, time(level));
    }

    /** The place to walk to for something that is in the air above a mesh; or null. */
    public static BlockPos surface(Level level, BlockPos target) {
        for (int y = target.getY(); y > target.getY() - 64 && y >= level.getMinY(); y--) {
            BlockPos pos = target.atY(y);
            if (cell(level, pos.getX(), y, pos.getZ()) == Triangles.Cell.GROUND || cell(level, pos.getX(), y - 1, pos.getZ()) == Triangles.Cell.BLOCKED
                    && cell(level, pos.getX(), y, pos.getZ()) == Triangles.Cell.FREE) {
                return pos;
            }
            if (!level.getBlockState(pos.below()).isAir()) {
                return null;
            }
        }
        return null;
    }

    /** The object with a script that a segment meets first, or null. */
    public static SolidWorld.Pick pick(Level level, Vec3 from, Vec3 to) {
        SolidWorld solids = of(level);
        return solids == null ? null : solids.pick(dimension(level), point(from), point(to), time(level));
    }

    /** Where an entity that is a seat on an object is, and how much it turned this tick: x, y, z, degrees; or null. */
    public static double[] seat(Entity entity) {
        SolidWorld solids = entity instanceof net.minecraft.world.entity.Display ? of(entity.level()) : null;
        return solids == null ? null : solids.seat(entity.getId());
    }

    /** What an animated object does to an entity this tick: the movement, and the turn in {@code turn[0]}; or null. */
    public static Vec3 carry(Entity entity, float[] turn) {
        Level level = entity.level();
        SolidWorld solids = of(level);
        if (solids == null || passes(entity) || entity.isPassenger()) {
            return null;
        }
        // a player moves in their own game, everything else on the server
        if (level.isClientSide() ? !entity.isLocalInstanceAuthoritative() : entity instanceof ServerPlayer) {
            return null;
        }
        double[] moved = solids.carry(dimension(level), MeshShape.box(entity.getBoundingBox()), time(level));
        if (moved == null) {
            return null;
        }
        turn[0] = (float) moved[3];
        return new Vec3(moved[0], moved[1], moved[2]);
    }
}
