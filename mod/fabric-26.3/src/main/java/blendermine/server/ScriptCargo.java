package blendermine.server;

import blendermine.core.script.Motion;
import blendermine.core.script.SceneScripts;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.mojang.math.Transformation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Matrix4f;
import org.joml.Vector3d;

/**
 * Vehicles that take blocks with them: the blocks on an object leave the world and ride it, as block displays, until
 * the script puts them down where the object stopped. Blocks with contents (chests, furnaces) and unbreakable ones stay.
 */
final class ScriptCargo {
    static final String TAG = "blendermine_cargo";
    private static final int MAX_BLOCKS = 512;

    /** @param rest the middle of the block in the scene, as the object was in Blender */
    private record Block_(Display.BlockDisplay display, double[] rest, BlockState state) {}

    private static final class Load {
        final ServerLevel level;
        final String scene, object;
        final List<Block_> blocks;
        /** The turn the displays show. */
        Matrix4f shown = new Matrix4f();

        Load(ServerLevel level, String scene, String object, List<Block_> blocks) {
            this.level = level;
            this.scene = scene;
            this.object = object;
            this.blocks = blocks;
        }
    }

    private static final Map<String, Load> loads = new HashMap<>();
    /** A display being made now is not one left by a crash. */
    private static boolean adding;

    private ScriptCargo() {}

    private static String key(String scene, String object) {
        return scene + "/" + object;
    }

    /** Takes the blocks standing on the object, and up to {@code above} blocks over it. Returns how many. */
    static int carry(ServerLevel level, SceneEntry entry, Motion motion, String object, double[] matrix, double above) {
        if (loads.containsKey(key(entry.id(), object))) {
            return loads.get(key(entry.id(), object)).blocks.size();
        }
        SceneScripts.Item item = motion.scripts().item(object);
        if (item == null || item.bounds() == null) {
            throw new IllegalArgumentException("no object " + object + " with a script");
        }
        double[] b = item.bounds();
        double top = b[5] + Math.max(0, Math.min(above, 16)) / entry.scale();
        // the box in the world, wide enough whatever the object turned
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            double[] corner = {(i & 1) == 0 ? b[0] : b[3], (i & 2) == 0 ? b[1] : b[4], (i & 4) == 0 ? b[2] : top};
            double[] w = Motion.world(entry, moved(matrix, corner));
            minX = Math.min(minX, w[0]);
            minY = Math.min(minY, w[1]);
            minZ = Math.min(minZ, w[2]);
            maxX = Math.max(maxX, w[0]);
            maxY = Math.max(maxY, w[1]);
            maxZ = Math.max(maxZ, w[2]);
        }
        double[] back = inverse(matrix);
        List<Block_> taken = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(minX, minY, minZ), BlockPos.containing(maxX, maxY, maxZ))) {
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || !state.getFluidState().isEmpty() && state.getBlock() == Blocks.WATER || state.hasBlockEntity()
                    || state.getDestroySpeed(level, pos) < 0 || !level.isLoaded(pos)) {
                continue;
            }
            double[] scene = scene(entry, Vec3.atCenterOf(pos));
            double[] rest = moved(back, scene);
            double margin = 0.25 / entry.scale();
            if (rest[0] < b[0] - margin || rest[0] > b[3] + margin || rest[1] < b[1] - margin || rest[1] > b[4] + margin || rest[2] < b[2]
                    || rest[2] > top + margin) {
                continue;
            }
            if (taken.size() >= MAX_BLOCKS) {
                break;
            }
            Display.BlockDisplay display = EntityTypes.BLOCK_DISPLAY.create(level, EntitySpawnReason.COMMAND);
            if (display == null) {
                break;
            }
            display.setBlockState(state);
            display.addTag(TAG);
            display.setPos(Vec3.atCenterOf(pos));
            display.setTransformation(new Transformation(new Matrix4f().translate(-0.5F, -0.5F, -0.5F)));
            display.setPosRotInterpolationDuration(1);
            adding = true;
            try {
                level.addFreshEntity(display);
            } finally {
                adding = false;
            }
            level.setBlock(pos.immutable(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            taken.add(new Block_(display, rest, state));
        }
        for (Block_ block : taken) { // the neighbours learn only now, once every block has gone
            level.updateNeighborsAt(BlockPos.containing(block.display.position()), Blocks.AIR);
        }
        if (!taken.isEmpty()) {
            loads.put(key(entry.id(), object), new Load(level, entry.id(), object, taken));
        }
        return taken.size();
    }

    /** Puts the blocks down where they are; those that find no room drop as items. Returns how many. */
    static int drop(String scene, String object) {
        Load load = loads.remove(key(scene, object));
        return load == null ? 0 : put(load);
    }

    private static int put(Load load) {
        int count = 0;
        for (Block_ block : load.blocks) {
            Display.BlockDisplay display = block.display;
            BlockPos pos = BlockPos.containing(display.position());
            BlockState state = block.state.rotate(turn(load.shown));
            if (load.level.getBlockState(pos).canBeReplaced()) {
                load.level.setBlockAndUpdate(pos, state);
                count++;
            } else {
                Block.dropResources(state, load.level, pos);
            }
            display.discard();
        }
        return count;
    }

    /** Every tick: the blocks go where the object went. */
    static void tick(SceneServer scenes) {
        for (Iterator<Load> it = loads.values().iterator(); it.hasNext(); ) {
            Load load = it.next();
            SceneEntry entry = scenes.get(load.scene);
            Motion motion = scenes.scripts().motion(load.scene);
            if (entry == null || motion == null || load.blocks.stream().anyMatch(b -> b.display.isRemoved())) {
                it.remove();
                put(load);
                continue;
            }
            double[] matrix = motion.placeOf(load.object);
            Matrix3d turn = turn(entry, matrix);
            Matrix4f shape = new Matrix4f().set(new org.joml.Matrix4d().set(turn));
            boolean turned = !shape.equals(load.shown, 1e-5F);
            load.shown = shape;
            Transformation now = new Transformation(new Matrix4f(shape).translate(-0.5F, -0.5F, -0.5F));
            for (Block_ block : load.blocks) {
                double[] w = Motion.world(entry, moved(matrix, block.rest));
                Display.BlockDisplay display = block.display;
                if (display.position().distanceToSqr(w[0], w[1], w[2]) > 1e-8) {
                    display.setPos(w[0], w[1], w[2]);
                }
                if (turned) {
                    display.setTransformation(now);
                    display.setTransformationInterpolationDuration(1);
                    display.setTransformationInterpolationDelay(0);
                }
            }
        }
    }

    /** The scripts of a scene stopped: what its objects carry is put down. */
    static void stopped(String scene) {
        loads.entrySet().removeIf(e -> {
            if (e.getValue().scene.equals(scene)) {
                put(e.getValue());
                return true;
            }
            return false;
        });
    }

    static void release() {
        loads.values().forEach(ScriptCargo::put);
        loads.clear();
    }

    /** A block that was carried when the game stopped without warning: it comes back as a block. */
    static void loaded(Entity entity) {
        if (!adding && entity instanceof Display.BlockDisplay display && display.entityTags().contains(TAG)
                && loads.values().stream().noneMatch(l -> l.blocks.stream().anyMatch(b -> b.display == display))
                && entity.level() instanceof ServerLevel level) {
            BlockPos pos = BlockPos.containing(display.position());
            BlockState state = display.getBlockState();
            level.getServer().execute(() -> {
                if (level.getBlockState(pos).canBeReplaced()) {
                    level.setBlockAndUpdate(pos, state);
                }
            });
            display.discard();
        }
    }

    // ---------------------------------------------------------------- geometry

    private static double[] moved(double[] m, double[] p) {
        return new double[] {m[0] * p[0] + m[1] * p[1] + m[2] * p[2] + m[3], m[4] * p[0] + m[5] * p[1] + m[6] * p[2] + m[7],
                m[8] * p[0] + m[9] * p[1] + m[10] * p[2] + m[11]};
    }

    private static double[] scene(SceneEntry entry, Vec3 w) {
        return Motion.turnToScene(entry, new double[] {w.x - entry.x(), w.y - entry.y(), w.z - entry.z()});
    }

    private static double[] inverse(double[] m) {
        Matrix3d r = new Matrix3d(m[0], m[4], m[8], m[1], m[5], m[9], m[2], m[6], m[10]).invert();
        Vector3d t = r.transform(new Vector3d(m[3], m[7], m[11])).negate();
        return new double[] {r.m00, r.m10, r.m20, t.x, r.m01, r.m11, r.m21, t.y, r.m02, r.m12, r.m22, t.z};
    }

    /** The turn of the object, in the axes of the world. */
    private static Matrix3d turn(SceneEntry entry, double[] m) {
        Matrix3d out = new Matrix3d();
        for (int c = 0; c < 3; c++) {
            double[] axis = new double[3];
            axis[c] = 1;
            double[] s = Motion.turnToScene(entry, axis);
            double[] r = {m[0] * s[0] + m[1] * s[1] + m[2] * s[2], m[4] * s[0] + m[5] * s[1] + m[6] * s[2], m[8] * s[0] + m[9] * s[1] + m[10] * s[2]};
            double[] w = Motion.turnToWorld(entry, r);
            out.setColumn(c, new Vector3d(w[0], w[1], w[2]));
        }
        return out;
    }

    /** The quarter turns about the height that the display made. */
    private static Rotation turn(Matrix4f m) {
        double angle = Math.toDegrees(Math.atan2(m.m20(), m.m00()));
        int quarters = Math.floorMod(Math.round(angle / 90), 4);
        return switch (quarters) {
            case 1 -> Rotation.COUNTERCLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.CLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }
}
