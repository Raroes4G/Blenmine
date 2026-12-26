package blendermine.client;

import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.world.SceneEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** With the mouse, in the world: put a scene somewhere else, turn it, resize it; or choose the blocks to bring in Blender. */
public final class PlaceTool {
    public static final PlaceTool INSTANCE = new PlaceTool();
    private static final double REACH = 64;

    private enum Mode {OFF, PLACE, SELECT}

    private Mode mode = Mode.OFF;
    private String scene = "";
    private SceneEntry before, now;
    private BlockPos first, second;

    private PlaceTool() {}

    public boolean active() {
        return mode != Mode.OFF;
    }

    /** The key: takes the scene at hand, or with the sneak key, starts a selection; again, stops. */
    void toggle(Minecraft mc, Studio studio) {
        if (active()) {
            cancel(studio);
            return;
        }
        if (mc.options.keyShift.isDown()) {
            mode = Mode.SELECT;
            first = second = null;
            BlenderMineClient.overlay("tool.select");
            return;
        }
        ClientScene near = BlenderMineClient.nearest(mc);
        if (near == null) {
            BlenderMineClient.overlay("tool.nothing");
            return;
        }
        begin(near);
    }

    /** Takes this scene at hand, from wherever it is. */
    public void begin(ClientScene near) {
        mode = Mode.PLACE;
        scene = near.entry().id();
        before = now = near.entry();
        BlenderMineClient.overlay("tool.place", now.name());
    }

    public void cancel(Studio studio) {
        ClientScene placed = studio == null || mode != Mode.PLACE ? null : studio.scene(scene);
        if (placed != null) {
            placed.preview(before);
        }
        if (active() && Minecraft.getInstance().level != null) {
            BlenderMineClient.overlay("tool.cancelled");
        }
        mode = Mode.OFF;
    }

    private static BlockHitResult look(Minecraft mc) {
        Vec3 from = mc.player.getEyePosition();
        return mc.level.clip(new ClipContext(from, from.add(mc.player.getViewVector(1).scale(REACH)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
    }

    void tick(Minecraft mc, Studio studio) {
        if (mode == Mode.PLACE) {
            ClientScene placed = studio.scene(scene);
            if (placed == null) {
                mode = Mode.OFF;
                return;
            }
            BlockHitResult hit = look(mc);
            Vec3 at = hit.getType() == HitResult.Type.MISS ? mc.player.getEyePosition().add(mc.player.getViewVector(1).scale(12)) : hit.getLocation();
            if (!mc.options.keySprint.isDown()) { // on the grid of the blocks
                at = new Vec3(Math.round(at.x), hit.getType() == HitResult.Type.MISS ? Math.round(at.y) : at.y, Math.round(at.z));
            }
            now = now.at(mc.level.dimension().identifier().toString(), at.x, at.y, at.z, now.yaw());
            placed.preview(now);
            try (var ignored = mc.collectPerTickGizmos()) {
                Vec3 up = new Vec3(at.x, at.y + 2, at.z);
                Gizmos.line(at, up, 0xFFE8913A, 3);
                Gizmos.arrow(at, at.add(Vec3.directionFromRotation(0, now.yaw() + 180).scale(1.5)), 0xFFE8913A, 3);
            }
        } else if (mode == Mode.SELECT) {
            BlockHitResult hit = look(mc);
            BlockPos corner = second != null ? second : hit.getType() == HitResult.Type.MISS ? null : hit.getBlockPos();
            if (corner == null && first == null) {
                return;
            }
            BlockPos a = first == null ? corner : first, b = corner == null ? first : corner;
            AABB box = AABB.encapsulatingFullBlocks(a, b).inflate(0.01);
            try (var ignored = mc.collectPerTickGizmos()) {
                Gizmos.cuboid(box, GizmoStyle.strokeAndFill(0xFFE8913A, 3, second != null ? 0x40E8913A : 0x18E8913A));
            }
            if (first != null && second == null) {
                BlenderMineClient.overlay("tool.size", (int) Math.round(box.getXsize()), (int) Math.round(box.getYsize()), (int) Math.round(box.getZsize()));
            }
        }
    }

    /** Left button. True if it was for the tool. */
    public boolean leftClick() {
        Minecraft mc = Minecraft.getInstance();
        if (mode == Mode.PLACE) {
            BlenderMineClient.studio().place(now);
            BlenderMineClient.overlay("tool.placed", now.name());
            mode = Mode.OFF;
            return true;
        }
        if (mode == Mode.SELECT) {
            BlockHitResult hit = look(mc);
            if (hit.getType() != HitResult.Type.MISS) {
                if (first == null || second != null) {
                    first = hit.getBlockPos();
                    second = null;
                    BlenderMineClient.overlay("tool.second");
                } else {
                    second = hit.getBlockPos();
                    BlenderMineClient.overlay("tool.import");
                }
            }
            return true;
        }
        return false;
    }

    /** Right button. */
    public boolean rightClick() {
        Minecraft mc = Minecraft.getInstance();
        if (mode == Mode.SELECT && second != null) {
            mode = Mode.OFF;
            mc.player.connection.sendCommand(String.format("blenmine import %d %d %d %d %d %d", first.getX(), first.getY(), first.getZ(), second.getX(),
                    second.getY(), second.getZ()));
            return true;
        }
        if (active()) {
            cancel(BlenderMineClient.studio());
            return true;
        }
        return false;
    }

    public boolean scroll(double amount) {
        if (mode != Mode.PLACE || amount == 0) {
            return false;
        }
        if (Minecraft.getInstance().options.keyShift.isDown()) {
            float scale = now.scale() * (amount > 0 ? 1.1F : 1 / 1.1F);
            scale = Math.abs(scale - 1) < 0.04F ? 1 : Math.clamp(scale, 0.01F, 100);
            now = now.scaled(scale);
            BlenderMineClient.overlay("tool.scale", Math.round(scale * 100));
        } else {
            float yaw = (float) Math.IEEEremainder(now.yaw() + (amount > 0 ? 15 : -15), 360);
            now = now.at(now.dimension(), now.x(), now.y(), now.z(), yaw);
            BlenderMineClient.overlay("tool.yaw", Math.round(yaw));
        }
        return true;
    }
}
