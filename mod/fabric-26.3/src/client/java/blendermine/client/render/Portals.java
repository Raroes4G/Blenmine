package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.client.Cutscenes;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.portal.Gate;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import blendermine.net.ScenePayload;
import blendermine.server.Portals.Holes;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Portals, as the player sees them: {@link Views} draws the other side, and here the player goes through, in the very frame where
 * the eyes do. The server is told, and moves the player without a word (see {@code blendermine.server.Portals}).
 */
public final class Portals {
    public static final Portals INSTANCE = new Portals();

    /** From how far, in blocks, the other side of a portal is asked for; how many parts of the world are kept. */
    private static final double NEAR = 40;
    private static final int MOST = 2;
    /** Seconds the other side is shown over the game, at the most, once one is through. */
    private static final double COVER = 6;

    /** A portal, and where it leads. */
    public final class Link {
        final String scene, object, in, dimension;
        private final boolean both;
        private Gate gate, exit;
        private long asked;
        double distance = 1e9;

        private Link(String scene, String object, String in, String dimension, boolean both) {
            this.scene = scene;
            this.object = object;
            this.in = in;
            this.dimension = dimension;
            this.both = both;
        }

        boolean open() {
            return exit != null && gate != null;
        }

        /** The other side is in what the player has. */
        boolean here(Minecraft mc) {
            if (mc.level == null || !dimension.equals(name(mc))) {
                return false;
            }
            Vec3 eyes = mc.gameRenderer.mainCamera().position();
            double reach = (mc.options.getEffectiveRenderDistance() - 2) * 16;
            return Math.abs(exit.at()[0] - eyes.x) < reach && Math.abs(exit.at()[2] - eyes.z) < reach
                    && mc.level.getChunkSource().hasChunk(SectionPos.blockToSectionCoord(exit.at()[0]), SectionPos.blockToSectionCoord(exit.at()[2]));
        }

        /** The part of the world that is on the other side, or null when the player has it, or not yet. */
        Realm realm(Minecraft mc) {
            if (here(mc)) {
                return null;
            }
            return realms.values().stream().filter(realm -> realm.dimension.equals(dimension) && realm.holds(exit.at()[0], exit.at()[2])).findFirst().orElse(null);
        }

        Vec3 through(Vec3 p) {
            double[] q = through(new double[] {p.x, p.y, p.z});
            return new Vec3(q[0], q[1], q[2]);
        }

        double[] through(double[] p) {
            return gate.through(exit, p);
        }

        Vector3f turn(Vector3f v) {
            double[] w = gate.turn(exit, new double[] {v.x, v.y, v.z});
            return new Vector3f((float) w[0], (float) w[1], (float) w[2]);
        }

        Vec3 turn(Vec3 v) {
            double[] w = gate.turn(exit, new double[] {v.x, v.y, v.z});
            return new Vec3(w[0], w[1], w[2]);
        }
    }

    private Map<String, Link> links = Map.of();
    private final Map<String, Realm> realms = new LinkedHashMap<>();
    private final Map<SceneModel.Mesh, Gate.Face> faces = new WeakHashMap<>();
    private Vec3 lastEyes;
    private String lastDimension = "";
    private long pause;

    // once through, while the game does not have the place yet
    private Realm covering;
    private long since;
    private Link crossed;
    private String left = "";
    /** Times the player went through: for the tests; and pictures shown over the game meanwhile. */
    public int passes, covered;

    private Portals() {}

    private static String name(Minecraft mc) {
        return mc.level.dimension().identifier().toString();
    }

    // ---------------------------------------------------------------- what the server says

    /** True if it was about portals. */
    public boolean receive(Message message) {
        switch (message.type()) {
            case "portals" -> list(message);
            case "portal_moved" -> {
                Minecraft mc = Minecraft.getInstance();
                net.minecraft.world.entity.Entity one = mc.level == null ? null : mc.level.getEntity(message.integer("id"));
                Vec3 place = new Vec3(message.real("x"), message.real("y"), message.real("z"));
                if (one != null && one != mc.player && one.distanceToSqr(place) < 1e6) {
                    one.getInterpolation().cancel();
                    one.getPositionCodec().setBase(place);
                    one.snapTo(place, (float) message.real("yaw"), (float) message.real("pitch"));
                }
            }
            case "realm" -> {
                Realm old = realms.remove(message.string("realm"));
                if (old != null) {
                    old.close();
                }
                try {
                    realms.put(message.string("realm"), new Realm(message));
                } catch (RuntimeException e) {
                    BlenderMine.LOG.error("The other side of a portal cannot be shown", e);
                }
            }
            case "realm_chunk", "realm_entities" -> {
                Realm realm = realms.get(message.string("realm"));
                if (realm != null) {
                    try {
                        if (message.type().equals("realm_chunk")) {
                            realm.chunk(message);
                        } else {
                            realm.entities(message);
                        }
                    } catch (RuntimeException e) {
                        BlenderMine.LOG.error("The other side of a portal cannot be shown", e);
                        realms.remove(realm.id);
                        realm.close();
                    }
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void list(Message message) {
        Map<String, Link> now = new HashMap<>();
        Map<String, List<Gate>> holes = new HashMap<>();
        for (JsonElement element : message.json.getAsJsonArray("items")) {
            JsonObject one = element.getAsJsonObject();
            String scene = one.get("scene").getAsString(), object = one.get("object").getAsString(), key = scene + "|" + object;
            Link link = links.get(key);
            if (link == null || !link.dimension.equals(one.get("dimension").getAsString()) || !link.in.equals(one.get("in").getAsString()) || link.both != one.get("both").getAsBoolean()) {
                link = new Link(scene, object, one.get("in").getAsString(), one.get("dimension").getAsString(), one.get("both").getAsBoolean());
            }
            link.gate = Gate.of(one.getAsJsonArray("gate"));
            link.exit = Gate.of(one.getAsJsonArray("exit"));
            now.put(key, link);
            holes.computeIfAbsent(link.in, d -> new ArrayList<>()).add(link.gate);
        }
        links = now;
        Holes.client = holes;
    }

    /** An object of a scene that is about to be drawn: the portal it is, or null. */
    Link seen(SceneEntry entry, SceneModel.Instance instance, SceneModel.Mesh mesh, float[] matrix) {
        if (links.isEmpty()) {
            return null;
        }
        Link link = links.get(entry.id() + "|" + instance.key());
        if (link == null) {
            return null;
        }
        Gate.Face face = faces.computeIfAbsent(mesh, m -> Gate.face(m, instance.matrix()));
        Gate gate = face == null ? null : Gate.of(face, entry, matrix);
        link.gate = gate != null ? gate : link.gate; // where it is in this very frame
        return link;
    }

    // ---------------------------------------------------------------- every frame

    /** Before anything is drawn: the eyes may have gone through one since the last frame. */
    void frame(Minecraft mc, DeltaTracker delta) {
        if (mc.level == null || mc.player == null || Views.now() != null) {
            lastEyes = null;
            return;
        }
        if (covering != null) {
            boolean there = name(mc).equals(covering.dimension) && (left.isEmpty() || crossed == null);
            if ((System.nanoTime() - since) / 1e9 > COVER || there && compiled(mc)) {
                BlenderMine.LOG.info("Through the portal: the game has the place after {} ms", (System.nanoTime() - since) / 1_000_000);
                covering = null;
                crossed = null;
            } else {
                covered++;
            }
        }
        LocalPlayer player = mc.player;
        Vec3 eyes = player.getEyePosition(delta.getGameTimeDeltaPartialTick(true));
        String dimension = name(mc);
        if (lastEyes == null || !dimension.equals(lastDimension) || lastEyes.distanceToSqr(eyes) > 36) {
            lastEyes = eyes;
            lastDimension = dimension;
            return;
        }
        double[] from = {lastEyes.x, lastEyes.y, lastEyes.z}, to = {eyes.x, eyes.y, eyes.z};
        lastEyes = eyes;
        if (player.isPassenger() || player.isSpectator() || crossed != null) {
            return;
        }
        for (Link link : links.values()) {
            if (!link.open() || !link.in.equals(dimension)) {
                continue;
            }
            int side = link.gate.crossed(from, to, 0.02);
            if (side != 0 && (side > 0 || link.both)) {
                pass(mc, delta, link);
                return;
            }
        }
    }

    private void pass(Minecraft mc, DeltaTracker delta, Link link) {
        LocalPlayer player = mc.player;
        boolean here = link.here(mc);
        Realm realm = here ? null : link.realm(mc);
        if (!here && (realm == null || !realm.ready())) {
            BlenderMine.LOG.info("The other side of the portal has not come yet: the server moves the player");
        }
        Vec3 offset = player.position().subtract(player.getEyePosition()), look = link.turn(player.getViewVector(1));
        float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z)), pitch = (float) -Math.toDegrees(Math.asin(Math.clamp(look.y, -1, 1)));
        if (Math.abs(look.y) > 0.999) {
            Vec3 up = link.turn(Vec3.directionFromRotation(player.getXRot() - 90, player.getYRot()));
            yaw = (float) Math.toDegrees(Math.atan2(-up.x, up.z));
        }
        Vec3 at = link.through(player.getEyePosition()).add(offset), old = link.through(new Vec3(player.xo, player.yo, player.zo).subtract(offset)).add(offset), goes = link.turn(player.getDeltaMovement());
        JsonObject json = Message.json("portal_pass");
        json.addProperty("scene", link.scene);
        json.addProperty("object", link.object);
        json.addProperty("x", at.x);
        json.addProperty("y", at.y);
        json.addProperty("z", at.z);
        json.addProperty("yaw", yaw);
        json.addProperty("pitch", pitch);
        json.addProperty("vx", goes.x);
        json.addProperty("vy", goes.y);
        json.addProperty("vz", goes.z);
        if (!ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
            return;
        }
        ClientPlayNetworking.send(new ScenePayload(Message.of(json)));
        passes++;
        left = "";
        if (!link.dimension.equals(name(mc))) { // the game makes another world: until then, the one we have of it
            crossed = link;
            left = name(mc);
            covering = realm != null && realm.ready() ? realm : null;
            since = System.nanoTime();
            if (covering == null) {
                crossed = null;
            }
            return;
        }
        float turn = yaw - player.getYRot();
        player.setPos(at);
        player.xo = player.xOld = old.x;
        player.yo = player.yOld = old.y;
        player.zo = player.zOld = old.z;
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
        player.yHeadRot = player.yHeadRotO = yaw;
        player.yBodyRot += turn;
        player.yBodyRotO += turn;
        player.setDeltaMovement(goes);
        if (realm != null && realm.ready()) {
            realm.give(mc);
            covering = realm;
            since = System.nanoTime();
        }
        lastEyes = player.getEyePosition(delta.getGameTimeDeltaPartialTick(true));
        mc.gameRenderer.update(delta);
    }

    /** The game makes the world that is on the other side: it needs no screen to wait, for it is seen already. */
    public boolean arrives(String dimension) {
        return covering != null && covering.dimension.equals(dimension);
    }

    /** The player of the new world is there. */
    public void arrived(Minecraft mc) {
        if (covering != null) {
            crossed = null;
            left = "";
            covering.give(mc);
            lastEyes = null;
        }
    }

    /** What is around the eyes is drawn by the game. */
    private static boolean compiled(Minecraft mc) {
        var area = mc.levelRenderer.viewArea();
        if (area == null) {
            return false;
        }
        BlockPos eyes = mc.player.blockPosition();
        int waits = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    var section = area.getRenderSectionAt(eyes.offset(dx * 16, dy * 16, dz * 16));
                    waits += section != null && section.sectionMesh.get() == net.minecraft.client.renderer.chunk.CompiledSectionMesh.UNCOMPILED ? 1 : 0;
                }
            }
        }
        return waits <= 4;
    }

    boolean covers() {
        return covering != null;
    }

    Realm covering() {
        return covering;
    }

    /** From where that is seen: the eyes of the player, or, as long as these are in the old world, what they would be. */
    Cutscenes.Shot shot(DeltaTracker delta) {
        var camera = Minecraft.getInstance().gameRenderer.mainCamera();
        Vec3 at = camera.position();
        Quaternionf turn = new Quaternionf(camera.rotation());
        if (crossed != null) {
            at = crossed.through(at);
            Vector3f right = crossed.turn(new Vector3f(1, 0, 0).rotate(turn)), up = crossed.turn(new Vector3f(0, 1, 0).rotate(turn)), back = crossed.turn(new Vector3f(0, 0, 1).rotate(turn));
            turn.setFromUnnormalized(new Matrix3f(right, up, back));
        }
        return new Cutscenes.Shot(at, turn, camera.getFov());
    }

    // ---------------------------------------------------------------- every tick

    public void tick(Minecraft mc, Studio studio) {
        List<Studio.Spot> spots = new ArrayList<>();
        if (mc.level != null && mc.player != null) {
            Vec3 eyes = mc.player.getEyePosition();
            String here = name(mc);
            long now = System.nanoTime();
            List<Link> near = new ArrayList<>();
            for (Link link : links.values()) {
                link.distance = link.open() && link.in.equals(here) ? new Vec3(link.gate.at()[0], link.gate.at()[1], link.gate.at()[2]).distanceTo(eyes) : 1e9;
                if (link.distance < NEAR && (!link.here(mc))) {
                    near.add(link);
                }
            }
            near.sort(java.util.Comparator.comparingDouble(link -> link.distance));
            for (Link link : near.subList(0, Math.min(MOST, near.size()))) {
                Realm realm = link.realm(mc);
                if (now - link.asked > 1_000_000_000L) {
                    link.asked = now;
                    JsonObject json = Message.json("realm_want");
                    json.addProperty("scene", link.scene);
                    json.addProperty("object", link.object);
                    json.addProperty("fresh", realm == null);
                    if (ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
                        ClientPlayNetworking.send(new ScenePayload(Message.of(json)));
                    }
                }
                if (realm != null) {
                    realm.used = Math.max(realm.used, now - 2_000_000_000L);
                    spots.add(new Studio.Spot(link.dimension, link.exit.at()[0], link.exit.at()[1], link.exit.at()[2]));
                }
            }
            for (Iterator<Realm> it = realms.values().iterator(); it.hasNext(); ) {
                Realm realm = it.next();
                if (realm != covering && now - realm.used > 6_000_000_000L) {
                    realm.close();
                    it.remove();
                } else {
                    realm.tick();
                }
            }
        }
        studio.elsewhere(spots);
    }

    /** After a frame of the game. */
    public String drawn() {
        return realms.values().stream().map(realm -> realm.id + ": " + realm.drawn()).toList().toString();
    }

    public void ended() {
        realms.values().forEach(Realm::ended);
    }

    /** For the tests. */
    public int[] state() {
        return new int[] {links.size(), realms.size(), realms.values().stream().mapToInt(Realm::count).sum(), realms.values().stream().mapToInt(Realm::creatures).sum()};
    }

    public void clear() {
        realms.values().forEach(Realm::close);
        realms.clear();
        links = Map.of();
        Holes.client = Map.of();
        covering = null;
        crossed = null;
        lastEyes = null;
    }
}
