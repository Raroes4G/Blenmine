package blendermine.core.water;

/**
 * How open the water is at a corner between blocks: waves are high far from the shore and over deep water, and die where
 * there is neither. Counted from the blocks, in the same way for the surface that is drawn and for what floats on it.
 */
public final class Shore {
    /** Waves have their whole height this far from the shore, and over this much water, in blocks. */
    public static final int REACH = 6;

    /** The blocks around, at one height. */
    public interface Blocks {
        /** Water that does not flow, with no water over it. */
        boolean open(int x, int z);

        /** Blocks of water from this one down, {@link #REACH} at most. */
        int depth(int x, int z);

        /** The same, {@link #DEEP} at most. */
        int deep(int x, int z);
    }

    /** No deeper is looked at: a section is drawn from what is one section around it. The waves are hardly held there. */
    public static final int DEEP = 16;

    /**
     * How far the surface may go down at a corner: between two waves, the water keeps a part of its depth. Otherwise high waves
     * emptied rivers and ponds down to the ground, block after block.
     */
    public static float fall(Blocks blocks, int x, int z) {
        int depth = DEEP;
        for (int i = 0; i < 4 && depth > 0; i++) {
            depth = Math.min(depth, blocks.deep(x - (i & 1), z - (i >> 1)));
        }
        return depth == 0 ? 0 : KEPT * (depth - 1 / 9F) / (1 - (float) Math.pow(depth / (DEEP + 1.0), 6));
    }

    /** The part of its depth that the hollow of a wave may take. */
    public static final float KEPT = 0.6F;

    private Shore() {}

    /** At the corner where four blocks meet, the one with the greatest x and z being this one. */
    public static float corner(Blocks blocks, int x, int z) {
        int near = REACH;
        for (int r = 0; r < near; r++) {
            for (int i = -r - 1; i <= r; i++) {
                if (!blocks.open(x + i, z - r - 1) || !blocks.open(x + i, z + r) || !blocks.open(x - r - 1, z + i) || !blocks.open(x + r, z + i)) {
                    near = r;
                    break;
                }
            }
        }
        if (near == 0) {
            return 0;
        }
        for (int i = 0; i < 4 && near > 0; i++) {
            near = Math.min(near, blocks.depth(x - (i & 1), z - (i >> 1)));
        }
        float s = (float) near / REACH;
        return s * s * (3 - 2 * s);
    }

    /** Between four corners, in the order x then z; {@code fx} and {@code fz} from 0 to 1. */
    public static double between(float a, float b, float c, float d, double fx, double fz) {
        return (a * (1 - fx) + b * fx) * (1 - fz) + (c * (1 - fx) + d * fx) * fz;
    }
}
