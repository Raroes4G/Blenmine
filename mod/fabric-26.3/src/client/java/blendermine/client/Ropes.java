package blendermine.client;

import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.rope.Rope;
import blendermine.core.world.SceneEntry;
import blendermine.net.ScenePayload;
import blendermine.server.Holding;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * What the player hangs from: the curves of Blender that are ziplines or climbing ropes, and the grapple. As for any
 * movement of a player, it is worked out here, in their own game, instead of walking and falling.
 */
public final class Ropes {
    private static final double GRAVITY = 0.08, REACH = 48, SHORTEST = 1.4;
    private static final int COLOR = 0xFF6B4A2B;

    private record Known(Message extra, SceneEntry entry, List<Rope> ropes) {}

    private static final Map<String, Known> known = new HashMap<>();
    /** The line one is on, how far along it, and how fast one goes. */
    private static Rope rope;
    private static double at, speed;
    /** The side of a steep rope one climbs on. */
    private static Vec3 side = Vec3.ZERO;
    /** Where the grapple holds, and how long its rope is. */
    private static Vec3 hook;
    private static double length;
    private static boolean jumped, sneaked;
    private static int told;
    /** Those of the other players. */
    private static final Map<UUID, Vec3> hooks = new HashMap<>();

    private Ropes() {}

    public static boolean holding() {
        return rope != null || hook != null;
    }

    /** How far along its line the player is, or -1: for the tests. */
    public static double along() {
        return rope == null ? -1 : at;
    }

    public static Vec3 hook() {
        return hook;
    }

    /** Grapples of the other players that hold: for the tests. */
    public static int others() {
        return (int) hooks.keySet().stream().filter(id -> !id.equals(Minecraft.getInstance().player.getUUID())).count();
    }

    static void clear() {
        rope = null;
        hook = null;
        known.clear();
        hooks.clear();
    }

    private static List<Rope> of(ClientScene scene) {
        Message extra = scene.model() == null ? null : scene.model().extra("ropes");
        if (extra == null) {
            return List.of();
        }
        Known one = known.get(scene.entry().id());
        if (one == null || one.extra != extra || !one.entry.equals(scene.entry())) {
            known.put(scene.entry().id(), one = new Known(extra, scene.entry(), Rope.of(extra, scene.entry())));
        }
        return one.ropes;
    }

    // ---------------------------------------------------------------- taking hold

    /** The right button: true if it was for a rope or the grapple. */
    static boolean click(Minecraft mc, Studio studio) {
        LocalPlayer player = mc.player;
        if (player.isSpectator() || player.isPassenger()) {
            return false;
        }
        if (hook != null) {
            release(player, Vec3.ZERO);
            return true;
        }
        if (rope != null) {
            return false;
        }
        if (grab(mc, studio)) {
            return true;
        }
        ItemStack held = player.getMainHandItem();
        if (!Holding.isGrapple(held)) {
            return false;
        }
        fire(mc);
        return true;
    }

    private static boolean grab(Minecraft mc, Studio studio) {
        LocalPlayer player = mc.player;
        Vec3 eyes = player.getEyePosition(), look = player.getViewVector(1);
        double reach = player.blockInteractionRange();
        if (mc.hitResult != null && mc.hitResult.getType() != HitResult.Type.MISS) {
            reach = Math.min(reach, mc.hitResult.getLocation().distanceTo(eyes) + 0.3); // the rope itself may be solid
        }
        String dimension = mc.level.dimension().identifier().toString();
        double best = 0.3;
        Rope found = null;
        double[] where = null;
        for (ClientScene scene : studio.scenes()) {
            if (!scene.entry().shownIn(dimension)) {
                continue;
            }
            for (Rope one : of(scene)) {
                double[] seen = one.seen(new double[] {eyes.x, eyes.y, eyes.z}, new double[] {look.x, look.y, look.z}, reach, best);
                if (seen != null) {
                    best = seen[2];
                    found = one;
                    where = seen;
                }
            }
        }
        if (found == null) {
            return false;
        }
        rope = found;
        at = where[0];
        double[] way = rope.way(at), place = rope.place(at);
        double ahead = way[0] * look.x + way[1] * look.y + way[2] * look.z;
        speed = !rope.slides ? 0 : player.getDeltaMovement().dot(new Vec3(way[0], way[1], way[2])) + (Math.abs(way[1]) < 0.05 ? Math.copySign(0.2, ahead) : 0);
        Vec3 beside = new Vec3(player.getX() - place[0], 0, player.getZ() - place[2]);
        side = beside.lengthSqr() < 1e-4 ? new Vec3(-look.x, 0, -look.z).normalize() : beside.normalize();
        hold(mc);
        player.playSound(SoundEvents.CHAIN_PLACE, 0.6F, 1.2F);
        BlenderMineClient.overlay(rope.slides ? "rope.zipline" : "rope.climb");
        return true;
    }

    private static void fire(Minecraft mc) {
        LocalPlayer player = mc.player;
        Vec3 eyes = player.getEyePosition();
        BlockHitResult hit = mc.level.clip(new ClipContext(eyes, eyes.add(player.getViewVector(1).scale(REACH)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), true);
        if (hit.getType() == HitResult.Type.MISS) {
            player.playSound(SoundEvents.FISHING_BOBBER_THROW, 0.5F, 0.6F);
            BlenderMineClient.overlay("rope.far", (int) REACH);
            return;
        }
        hook = hit.getLocation();
        length = Math.max(SHORTEST, hook.distanceTo(chest(player)));
        hold(mc);
        player.playSound(SoundEvents.CROSSBOW_SHOOT, 0.6F, 1.4F);
        mc.level.playLocalSound(hook.x, hook.y, hook.z, SoundEvents.CHAIN_HIT, net.minecraft.sounds.SoundSource.PLAYERS, 1, 0.8F, false);
        BlenderMineClient.overlay("rope.grapple");
    }

    private static void hold(Minecraft mc) {
        LocalPlayer player = mc.player;
        jumped = player.input.keyPresses.jump();
        sneaked = player.input.keyPresses.shift();
        if (player.getAbilities().flying) {
            player.getAbilities().flying = false;
            player.onUpdateAbilities();
        }
        tell(true);
    }

    /** @param push added to the speed one has */
    private static void release(LocalPlayer player, Vec3 push) {
        rope = null;
        hook = null;
        player.setDeltaMovement(player.getDeltaMovement().add(push));
        player.resetFallDistance();
        tell(false);
    }

    private static void tell(boolean holds) {
        told = 0;
        if (!ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
            return;
        }
        JsonObject json = Message.json("scene_hold");
        json.addProperty("hold", holds);
        if (holds && hook != null) {
            json.addProperty("hook", true);
            json.addProperty("x", hook.x);
            json.addProperty("y", hook.y);
            json.addProperty("z", hook.z);
        }
        ClientPlayNetworking.send(new ScenePayload(Message.of(json)));
    }

    // ---------------------------------------------------------------- hanging

    static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (!holding()) {
            return;
        }
        boolean lost = player.isSpectator() || player.isDeadOrDying() || player.isPassenger() || player.getAbilities().flying || player.isFallFlying()
                || hook != null && !Holding.isGrapple(player.getMainHandItem()) && !Holding.isGrapple(player.getOffhandItem());
        if (lost) {
            release(player, Vec3.ZERO);
        } else if (++told > 20) {
            tell(true);
        }
    }

    /** Instead of the movement of the game. False to walk and fall as usual. */
    public static boolean travel(LocalPlayer player, Vec3 input) {
        if (!holding()) {
            return false;
        }
        boolean jump = player.input.keyPresses.jump(), sneak = player.input.keyPresses.shift(), press = jump && !jumped, drop = sneak && !sneaked;
        jumped = jump;
        sneaked = sneak;
        if (hook != null) {
            return swing(player, input, jump, sneak);
        }
        if (press || drop && rope.slides) {
            release(player, press ? new Vec3(0, 0.42, 0).add(rope.slides ? Vec3.ZERO : player.getViewVector(1).multiply(0.25, 0, 0.25)) : Vec3.ZERO);
            return false;
        }
        double[] way = rope.way(at);
        double before = at, steep = Math.abs(way[1]);
        if (rope.slides) {
            if (rope.speed > 0) {
                speed += Math.clamp(Math.copySign(rope.speed / 20, speed == 0 ? 1 : speed) - speed, -0.05, 0.05);
            } else {
                speed = (speed - way[1] * GRAVITY * 0.8) * 0.992;
            }
            speed = Math.clamp(speed, -1.6, 1.6);
        } else {
            double ahead = (player.input.keyPresses.forward() ? 1 : 0) - (player.input.keyPresses.backward() ? 1 : 0);
            Vec3 look = player.getViewVector(1);
            // up a steep rope; along a flat one, the way one looks
            double toward = steep > 0.6 ? Math.signum(way[1]) * (look.y < -0.7 ? -1 : 1) : Math.signum(way[0] * look.x + way[2] * look.z);
            speed = sneak ? -Math.signum(way[1]) * 0.25 : ahead * toward * (player.isSprinting() ? 0.2 : 0.13);
        }
        at = Math.clamp(at + speed, 0, rope.length());
        boolean end = at == 0 || at == rope.length();
        double[] p = rope.place(at);
        double under = rope.slides || steep < 0.6 ? player.getBbHeight() + 0.15 : 1.1;
        Vec3 feet = new Vec3(p[0], p[1] - under, p[2]).add(rope.slides || steep < 0.6 ? Vec3.ZERO : side.scale(0.42));
        Vec3 goes = feet.subtract(player.position());
        double most = Math.abs(speed) + 0.45;
        if (goes.length() > most) {
            goes = goes.normalize().scale(most); // one gets there, rather than being there
        }
        player.setDeltaMovement(goes);
        player.move(MoverType.SELF, goes);
        player.resetFallDistance();
        Vec3 left = feet.subtract(player.position());
        Vec3 pace = new Vec3(way[0], way[1], way[2]).scale(at == before && !end ? 0 : speed);
        player.setDeltaMovement(pace);
        if (left.horizontalDistance() > 1.5 || left.y > 1.6 || left.y < -(under + 1)) {
            release(player, Vec3.ZERO); // something is in the way
        } else if (end && at != before) {
            boolean over = !rope.slides && steep > 0.6 && p[1] >= Math.max(rope.place(0)[1], rope.place(rope.length())[1]) - 1e-6;
            release(player, over ? new Vec3(-side.x * 0.2, 0.42, -side.z * 0.2) : Vec3.ZERO); // up on what the rope hangs from
        } else if (rope != null && rope.slides && player.onGround() && Math.abs(speed) < 0.02 && at != before) {
            release(player, Vec3.ZERO);
        }
        return true;
    }

    private static Vec3 chest(Player player) {
        return player.position().add(0, player.getBbHeight() * 0.75, 0);
    }

    private static boolean swing(LocalPlayer player, Vec3 input, boolean in, boolean out) {
        length = Math.clamp(length + (in ? -0.45 : out ? 0.35 : 0), SHORTEST, REACH + 4);
        Vec3 chest = chest(player);
        double now = chest.distanceTo(hook);
        if (player.onGround() && !in && now < length - 0.05) {
            return false; // on one's feet, with a slack rope
        }
        player.moveRelative(0.025F, input);
        Vec3 v = player.getDeltaMovement().add(0, -GRAVITY, 0).scale(0.995);
        Vec3 next = chest.add(v), d = next.subtract(hook);
        if (d.length() > length) {
            next = hook.add(d.normalize().scale(Math.max(length, now - 0.75)));
            v = next.subtract(chest);
        }
        if (v.length() > 1.8) {
            v = v.normalize().scale(1.8);
        }
        player.setDeltaMovement(v);
        player.move(MoverType.SELF, v);
        player.resetFallDistance();
        if (length <= SHORTEST && in && now < SHORTEST + 0.3) {
            player.setDeltaMovement(player.getDeltaMovement().scale(0.6)); // at the end of it, one stays there
        }
        return true;
    }

    // ---------------------------------------------------------------- seeing them

    static void hooks(Message message) {
        hooks.clear();
        for (JsonElement element : message.json.getAsJsonArray("items")) {
            JsonArray one = element.getAsJsonArray();
            hooks.put(UUID.fromString(one.get(0).getAsString()), new Vec3(one.get(1).getAsDouble(), one.get(2).getAsDouble(), one.get(3).getAsDouble()));
        }
    }

    /** The ropes of the grapples, in each frame. */
    public static void draw(LevelRenderer renderer) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || hook == null && hooks.isEmpty()) {
            return;
        }
        float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        try (var ignored = renderer.collectPerFrameRenderThreadGizmos()) {
            for (Player player : mc.level.players()) {
                Vec3 to = player == mc.player ? hook : hooks.get(player.getUUID());
                if (to != null) {
                    float yaw = (float) Math.toRadians(player.getViewYRot(partial));
                    boolean own = player == mc.player && mc.options.getCameraType().isFirstPerson();
                    Vec3 hand = player.getPosition(partial).add(-Math.cos(yaw) * 0.35, player.getBbHeight() * (own ? 0.72 : 0.62), -Math.sin(yaw) * 0.35)
                            .add(player.getViewVector(partial).scale(0.45));
                    Gizmos.line(hand, to, COLOR, 4);
                    Gizmos.point(to, 0xFF9A9AA0, 9);
                }
            }
        }
    }
}
