package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * When the camera of a scene takes the view of a player (extra "cutscene", see {@code gameplay.py}): a player comes near,
 * a block under the scene gets power, or a command. The player's game plays it (Cutscenes.java on the client). Who has seen a
 * cutscene that plays once is remembered with the world.
 */
public final class SceneCutscenes {
    private static final Map<String, Set<String>> seen = new HashMap<>();
    /** Until when a player is watching, in ticks of the server. */
    private static final Map<String, Long> watching = new HashMap<>();
    private static final Map<String, Boolean> powered = new HashMap<>();
    /** Who is near a scene: it plays when one comes, not as long as one stays. */
    private static final Set<String> near = new HashSet<>();
    private static Path file;

    private SceneCutscenes() {}

    static void start(Path folder) {
        file = folder.resolve("cutscenes.json");
        seen.clear();
        watching.clear();
        powered.clear();
        try {
            if (Files.exists(file)) {
                JsonParser.parseString(Files.readString(file)).getAsJsonObject().entrySet().forEach(e -> {
                    Set<String> players = new HashSet<>();
                    e.getValue().getAsJsonArray().forEach(p -> players.add(p.getAsString()));
                    seen.put(e.getKey(), players);
                });
            }
        } catch (IOException | RuntimeException e) {
            BlenderMine.LOG.warn("Who saw the cutscenes is forgotten", e);
        }
    }

    private static void store() {
        if (file == null) {
            return;
        }
        JsonObject json = new JsonObject();
        seen.forEach((scene, players) -> {
            JsonArray list = new JsonArray();
            players.forEach(list::add);
            json.add(scene, list);
        });
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, json.toString());
        } catch (IOException e) {
            BlenderMine.LOG.warn("Who saw the cutscenes is not remembered", e);
        }
    }

    /** The player's game plays the cutscene of the scene, now. */
    static boolean play(ServerPlayer player, SceneEntry entry, Message cutscene) {
        if (!WorldScenes.hasMod(player)) {
            return false;
        }
        JsonObject json = Message.json("cutscene_play");
        json.addProperty("id", entry.id());
        WorldScenes.peer(player).send(Message.of(json));
        long until = player.level().getServer().getTickCount() + (long) Math.ceil(cutscene.number("duration", 5) * 20) + 20;
        watching.put(player.getUUID() + "/" + entry.id(), until);
        if (cutscene.flag("once")) {
            seen.computeIfAbsent(entry.id(), k -> new HashSet<>()).add(player.getUUID().toString());
            store();
        }
        return true;
    }

    static void tick(MinecraftServer server, SceneServer scenes) {
        if (server.getTickCount() % 5 != 0) {
            return;
        }
        long now = server.getTickCount();
        watching.values().removeIf(until -> until < now);
        scenes.extras("cutscene", (entry, model) -> {
            Message cutscene = model.extra("cutscene");
            String trigger = cutscene.string("trigger");
            for (ServerLevel level : server.getAllLevels()) {
                if (!entry.shownIn(level.dimension().identifier().toString())) {
                    continue;
                }
                if (trigger.equals("near")) {
                    double radius = cutscene.number("radius", 8);
                    for (ServerPlayer player : level.players()) {
                        String key = player.getUUID() + "/" + entry.id();
                        boolean in = entry.distanceTo(player.getX(), player.getY(), player.getZ()) < radius;
                        if (in && near.add(key) && may(player, entry, cutscene)) {
                            play(player, entry, cutscene);
                        } else if (!in && entry.distanceTo(player.getX(), player.getY(), player.getZ()) > radius + 2) {
                            near.remove(key);
                        }
                    }
                } else if (trigger.equals("redstone")) {
                    BlockPos under = BlockPos.containing(entry.x(), entry.y() - 0.5, entry.z());
                    boolean power = level.isLoaded(under) && level.hasNeighborSignal(under);
                    Boolean before = powered.put(entry.id(), power);
                    if (power && Boolean.FALSE.equals(before)) {
                        for (ServerPlayer player : level.players()) {
                            if (entry.distanceTo(player.getX(), player.getY(), player.getZ()) < 64 && may(player, entry, cutscene)) {
                                play(player, entry, cutscene);
                            }
                        }
                    }
                }
            }
        });
    }

    private static boolean may(ServerPlayer player, SceneEntry entry, Message cutscene) {
        if (watching.containsKey(player.getUUID() + "/" + entry.id())) {
            return false;
        }
        return !cutscene.flag("once") || !seen.getOrDefault(entry.id(), Set.of()).contains(player.getUUID().toString());
    }
}
