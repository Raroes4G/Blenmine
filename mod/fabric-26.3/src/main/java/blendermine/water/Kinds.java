package blendermine.water;

import blendermine.core.water.Ground;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/** What each block of Minecraft is for a flood ({@link Ground}): worked out once, from its shape and what it is made of. */
public final class Kinds {
    private static final short UNKNOWN = -1;
    /** By the number of the state. Any thread: the worst is to work it out twice. */
    private static volatile short[] known = new short[0];

    private Kinds() {}

    public static short of(BlockState state) {
        if (state.isAir()) {
            return 0;
        }
        int id = Block.getId(state);
        short[] kinds = known;
        if (id >= kinds.length) {
            short[] more = new short[Math.max(id + 1, 32768)];
            java.util.Arrays.fill(more, UNKNOWN);
            System.arraycopy(kinds, 0, more, 0, kinds.length);
            known = kinds = more;
        }
        short kind = kinds[id];
        if (kind == UNKNOWN) {
            kinds[id] = kind = find(state);
        }
        return kind;
    }

    private static short find(BlockState state) {
        if (state.is(Blocks.LIGHT) || state.is(Blocks.STRUCTURE_VOID)) {
            return 0; // nobody sees it
        }
        boolean water = state.getFluidState().is(FluidTags.WATER);
        if (!state.getFluidState().isEmpty() && !water) {
            return Ground.cell(Ground.SOLID, false, false, false, 0, 0); // lava
        }
        VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (water) {
            return Ground.cell(0, true, !shape.isEmpty(), true, 0, 0);
        }
        int walls = 0, top = 0;
        if (!shape.isEmpty() && !state.is(BlockTags.LEAVES)) { // water goes through leaves
            walls = (covers(shape, Direction.Axis.X) ? Ground.WALL_X : 0) | (covers(shape, Direction.Axis.Y) ? Ground.WALL_Y : 0)
                    | (covers(shape, Direction.Axis.Z) ? Ground.WALL_Z : 0);
            if ((walls & Ground.WALL_Y) != 0 && shape.min(Direction.Axis.Y) <= 0) {
                top = (int) Math.round(shape.max(Direction.Axis.Y) * 16) & 15;
            }
        }
        return Ground.cell(walls, false, true, !state.canOcclude(), tough(state), top);
    }

    /** Seen along this axis, the shape fills the whole square of the block. */
    private static boolean covers(VoxelShape shape, Direction.Axis axis) {
        Direction.Axis u = axis == Direction.Axis.X ? Direction.Axis.Y : Direction.Axis.X, v = axis == Direction.Axis.Z ? Direction.Axis.Y : Direction.Axis.Z;
        boolean[] seen = new boolean[256];
        int missing = 256;
        for (AABB box : shape.toAabbs()) {
            for (int i = 0; i < 256; i++) {
                double a = (i % 16 + 0.5) / 16, b = (i / 16 + 0.5) / 16;
                if (!seen[i] && a > box.min(u) && a < box.max(u) && b > box.min(v) && b < box.max(v)) {
                    seen[i] = true;
                    missing--;
                }
            }
        }
        return missing == 0;
    }

    /** 1 for what is weak, 2 for what is light, 3 for wood, 0 for the rest: earth, stone, metal. */
    private static int tough(BlockState state) {
        float hard = state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (hard < 0 || state.is(BlockTags.ICE)) {
            return 0;
        }
        if (hard == 0 || state.getSoundType() == SoundType.GLASS) {
            return 1;
        }
        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.WOOL) || state.is(BlockTags.WOOL_CARPETS) || state.is(BlockTags.MINEABLE_WITH_HOE)) {
            return 2;
        }
        return state.is(BlockTags.MINEABLE_WITH_AXE) ? 3 : 0;
    }
}
