package blendermine.core.world;

import blendermine.core.client.Parcel;
import blendermine.core.link.Message;
import blendermine.core.physics.PhysicsServer;
import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.script.ScriptServer;
import blendermine.core.solid.SolidScene;
import blendermine.core.solid.SolidWorld;
import blendermine.core.water.Water;
import blendermine.core.water.WaterWorld;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The scenes of a world, on the server's side: where they are, their files, who edits which. The server never
 * needs Blender: it keeps and hands out files.
 *
 * <p>In the world folder: {@code blendermine/scenes.json}, and for each scene {@code blendermine/scenes/<id>/scene.blend}
 * (written by Blender) and {@code display.bmd} (what Minecraft draws).
 *
 * <p>Knows nothing of Minecraft: the adapter gives it peers and messages. Methods belong to the server thread,
 * except {@link #saveDisplay}.
 */
public final class SceneServer implements SolidWorld, WaterWorld {
    /** A player with the mod. */
    public interface Peer {
        String id();

        void send(Message message);

        boolean canEdit();

        /** For the others. */
        default String name() {
            return id();
        }

        /** Runs on this computer, with this very world folder: Blender reads and writes it directly. */
        boolean local();
    }

    public static final int MAX_NAME = 64;

    private final Path folder;
    private final Consumer<String> log;
    private final Map<String, SceneEntry> scenes = new LinkedHashMap<>();
    private final Map<String, Peer> peers = new LinkedHashMap<>();
    /** Who has each scene in Blender: the first one saves it and shows it, the others work with them. */
    private final Map<String, List<String>> editors = new LinkedHashMap<>();
    /** Of those, who has it on their screen: its scripts and its physics wait. */
    private final Map<String, java.util.Set<String>> looking = new LinkedHashMap<>();
    /** What Minecraft draws of scenes that their editor shows without saving them. */
    private final Map<String, byte[]> unsaved = new ConcurrentHashMap<>();
    /** The scene each player edited last. */
    private final Map<String, String> last = new LinkedHashMap<>();
    /** What mobs and players cannot walk through, from the saved scenes. */
    private final Map<String, SolidScene> solids = new ConcurrentHashMap<>();
    /** What the scenes do to the water. */
    private final Map<String, Wet> waters = new ConcurrentHashMap<>();
    /** What each scene shows, as the world has it: for what else it does (sun, items, cutscenes...). */
    private final Map<String, SceneModel> models = new ConcurrentHashMap<>();
    private volatile boolean watersChanged;
    private volatile long time;
    private final ScriptServer scripts;
    private final ScriptServer.World world;
    private final PhysicsServer physics;
    private final ExecutorService storage = Executors.newSingleThreadExecutor(task -> new Thread(task, "Blenmine storage"));

    /** @param world for the scripts, or null to run none */
    public SceneServer(Path folder, ScriptServer.World world, PhysicsServer.World nature, Consumer<String> log) {
        this.folder = folder;
        this.log = log;
        this.world = world;
        scripts = world == null ? null : new ScriptServer(world, this::get, id -> folderOf(id).resolve("scripts.json"), log);
        physics = world == null || nature == null ? null : new PhysicsServer(nature, this::get, id -> folderOf(id).resolve("physics.json"), log);
        load();
        for (SceneEntry entry : scenes.values()) {
            if (!entry.generated()) { // the others are read when someone comes near
                storage.execute(() -> solidify(entry.id(), read(displayFile(entry.id())), true));
            }
        }
    }

    // ---------------------------------------------------------------- those that appear by themselves

    /** Before the name of a creation: its display comes from a mod. */
    public static final String MOD = "mod:";
    /** What such a creation shows; set by the adapter. */
    private volatile java.util.function.Function<String, byte[]> creations = name -> new byte[0];
    private final java.util.Set<String> awake = ConcurrentHashMap.newKeySet();
    private final Map<String, java.lang.ref.SoftReference<SceneModel>> templates = new ConcurrentHashMap<>();

    public void creations(java.util.function.Function<String, byte[]> displays) {
        creations = displays;
    }

    private byte[] displayOf(SceneEntry entry) {
        String from = entry.generated() ? entry.of() : entry.id();
        byte[] shown = entry.generated() ? null : unsaved.get(from);
        return shown != null ? shown : from.startsWith(MOD) ? creations.apply(from.substring(MOD.length())) : read(displayFile(from));
    }

    /**
     * A scene appears in a new part of the world: another one like its template, without files.
     *
     * @param of the id of the template, or {@link #MOD} and the name of a creation
     */
    public SceneEntry generate(String of, String name, String dimension, double x, double y, double z, float yaw, float scale, boolean playing) {
        SceneEntry template = of.startsWith(MOD) ? null : get(of);
        String id;
        synchronized (this) {
            do {
                id = UUID.randomUUID().toString().substring(0, 8);
            } while (scenes.containsKey(id));
            scenes.put(id, new SceneEntry(id, name, dimension, x, y, z, yaw, scale, "", false, playing, false, "", template == null ? 1 : Math.max(1, template.revision()), -1, of));
        }
        store();
        return get(id);
    }

    /** Now and then: those with a player near live, the others sleep. */
    public void wake(java.util.function.Predicate<SceneEntry> near) {
        boolean different = false;
        for (SceneEntry entry : scenes()) {
            if (!entry.generated()) {
                continue;
            }
            boolean now = near.test(entry);
            if (now && awake.add(entry.id())) {
                different = true;
                storage.execute(() -> live(entry.id()));
            } else if (!now && awake.remove(entry.id())) {
                different = true;
                String id = entry.id();
                storage.execute(() -> {
                    solids.remove(id);
                    models.remove(id);
                    waters.remove(id);
                    script(id, null, false);
                });
            }
        }
        if (different) {
            peers.values().forEach(peer -> peer.send(listFor(peer)));
        }
    }

    /** On the storage thread: all that are like the same one share its model. */
    private void live(String id) {
        SceneEntry entry = get(id);
        if (entry == null || !awake.contains(id)) {
            return;
        }
        var known = templates.get(entry.of());
        SceneModel model = known == null ? null : known.get();
        if (model == null) {
            byte[] display = displayOf(entry);
            if (display.length == 0) {
                return;
            }
            try {
                model = SceneModel.read(new ByteArrayInputStream(display));
            } catch (IOException e) {
                log.accept("The scene " + entry.of() + " cannot be read: " + e);
                return;
            }
            templates.put(entry.of(), new java.lang.ref.SoftReference<>(model));
        }
        put(id, model, true);
    }

    /** What a template shows, for who makes others like it; null if it cannot be read. On another thread. */
    public void template(String of, Consumer<SceneModel> then) {
        storage.execute(() -> {
            byte[] display = of.startsWith(MOD) ? creations.apply(of.substring(MOD.length())) : read(displayFile(of));
            SceneModel model = null;
            try {
                model = display.length == 0 ? null : SceneModel.read(new ByteArrayInputStream(display));
            } catch (IOException e) {
                log.accept("The scene " + of + " cannot be read: " + e);
            }
            then.accept(model);
        });
    }

    private record Wet(Water water, SceneModel model) {}

    private void wet(String id, SceneModel model) {
        Water water = model == null ? null : model.water();
        Wet before = water == null ? waters.remove(id) : waters.put(id, new Wet(water, model));
        if (before == null ? water != null : water == null || water.radius() != before.water.radius()) {
            watersChanged = true; // the players have to know from how far they see it
        }
        SceneEntry entry = get(id);
        if (water != null && entry != null && (entry.since() < 0 || before != null)) { // saved again: one wants to see it from the beginning
            synchronized (this) {
                scenes.put(id, get(id).since(time)); // its waves start now
            }
            watersChanged = true;
            store();
        }
    }

    /** Every tick. @param time of the world, in ticks */
    public void tick(long time) {
        this.time = time;
        if (watersChanged) {
            watersChanged = false;
            peers.values().forEach(peer -> peer.send(listFor(peer)));
        }
    }

    @Override
    public void waters(String dimension, WaterWorld.Visitor visitor) {
        for (Map.Entry<String, Wet> wet : waters.entrySet()) {
            SceneEntry entry = get(wet.getKey());
            if (entry != null && entry.shownIn(dimension)) {
                visitor.water(entry, wet.getValue().water, wet.getValue().model, entry.playing() ? wet.getValue().model.animation() : null, false,
                        scripts == null ? null : scripts.motion(entry.id()));
            }
        }
    }

    private Motion script(String id, SceneModel model, boolean saved) {
        SceneEntry entry = get(id);
        if (world != null) {
            world.lamps(id, model == null ? new JsonArray() : model.lamps());
        }
        int revision = saved && entry != null ? entry.revision() : 0;
        Motion motion = scripts == null ? null : scripts.loaded(id, model, revision);
        if (physics != null) {
            physics.loaded(id, model, motion, revision);
        }
        return motion;
    }

    /** Null if nothing falls here. */
    public PhysicsServer physics() {
        return physics;
    }

    /** Null if scripts cannot run here. */
    public ScriptServer scripts() {
        return scripts;
    }

    /** To everyone who has the mod. */
    public void broadcast(Message message) {
        peers.values().forEach(peer -> peer.send(message));
    }

    /** @param saved what the world keeps, rather than what its editor shows */
    private void solidify(String id, byte[] display, boolean saved) {
        if (display.length == 0) {
            solids.remove(id);
            models.remove(id);
            wet(id, null);
            script(id, null, saved);
            return;
        }
        try {
            put(id, SceneModel.read(new ByteArrayInputStream(display)), saved);
        } catch (IOException | RuntimeException e) {
            log.accept("The saved scene " + id + " cannot be read: " + e);
        }
    }

    private void put(String id, SceneModel model, boolean saved) {
        models.put(id, model);
        wet(id, model);
        SolidScene solid = SolidScene.of(model);
        solid.motion(script(id, model, saved));
        if (solid.empty()) {
            solids.remove(id);
        } else {
            solids.put(id, solid);
        }
    }

    /** Each placed scene and what it shows, for those that have something of this kind (see {@link SceneModel#extra}). */
    public void extras(String kind, java.util.function.BiConsumer<SceneEntry, SceneModel> visitor) {
        for (Map.Entry<String, SceneModel> one : models.entrySet()) {
            SceneEntry entry = get(one.getKey());
            if (entry != null && one.getValue().extra(kind) != null) {
                visitor.accept(entry, one.getValue());
            }
        }
    }

    /** Its solid objects, at their place, or null. */
    public SolidScene solid(String id) {
        SolidScene solid = solids.get(id);
        SceneEntry entry = get(id);
        if (solid != null && entry != null) {
            solid.place(entry);
        }
        return solid;
    }

    /** Someone has it on their screen in Blender: it waits. */
    public boolean looked(String id) {
        return looking.containsKey(id);
    }

    /** What the world shows of a scene, or null. */
    public SceneModel shown(String id) {
        return models.get(id);
    }

    @Override
    public void solids(String dimension, SolidWorld.Visitor visitor) {
        for (Map.Entry<String, SolidScene> solid : solids.entrySet()) {
            SceneEntry entry = get(solid.getKey());
            if (entry != null && entry.shownIn(dimension)) {
                solid.getValue().place(entry);
                visitor.scene(solid.getValue(), entry.playing());
            }
        }
    }

    @Override
    public double[] seat(int entity) {
        for (SceneEntry entry : scenes()) {
            Motion motion = scripts == null ? null : scripts.motion(entry.id());
            double[] seat = motion == null ? null : motion.seat(entry, entity);
            if (seat != null) {
                return seat;
            }
        }
        return null;
    }

    private void load() {
        Path file = folder.resolve("scenes.json");
        if (!Files.exists(file)) {
            return;
        }
        try {
            JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            for (JsonElement element : json.getAsJsonArray("scenes")) {
                SceneEntry entry = SceneEntry.fromJson(element.getAsJsonObject());
                if (entry.id().matches("[0-9a-f]{8}") && (entry.revision() > 0 || started(entry.id()))) {
                    scenes.put(entry.id(), entry);
                }
            }
            if (json.has("last")) {
                json.getAsJsonObject("last").entrySet().forEach(item -> last.put(item.getKey(), item.getValue().getAsString()));
            }
        } catch (IOException | RuntimeException e) {
            log.accept("Could not read " + file + ": " + e);
            try {
                Files.copy(file, folder.resolve("scenes.damaged.json"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // the original is still there until the next change
            }
        }
    }

    /** A scene that was never saved is only worth keeping if Blender left something of it. */
    private boolean started(String id) {
        try (var files = Files.exists(folderOf(id)) ? Files.list(folderOf(id)) : java.util.stream.Stream.<Path>empty()) {
            return files.anyMatch(file -> file.toString().endsWith(".blend"));
        } catch (IOException e) {
            return true;
        }
    }

    private synchronized void store() {
        JsonObject json = new JsonObject();
        json.addProperty("format", 1);
        JsonArray array = new JsonArray();
        scenes.values().forEach(s -> array.add(s.toJson()));
        json.add("scenes", array);
        JsonObject players = new JsonObject();
        last.forEach((player, id) -> {
            if (scenes.containsKey(id)) {
                players.addProperty(player, id);
            }
        });
        json.add("last", players);
        byte[] bytes = new GsonBuilder().setPrettyPrinting().create().toJson(json).getBytes(StandardCharsets.UTF_8);
        storage.execute(() -> write(folder.resolve("scenes.json"), bytes));
    }

    private void write(Path file, byte[] bytes) {
        try {
            Files.createDirectories(file.getParent());
            Path part = file.resolveSibling(file.getFileName() + ".part");
            Files.write(part, bytes);
            try {
                Files.move(part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.accept("Could not write " + file + ": " + e);
        }
    }

    /** Waits until everything is on the disk. */
    public void close() {
        if (physics != null) {
            physics.save();
        }
        if (scripts != null) {
            scripts.close();
        }
        storage.shutdown();
        try {
            if (!storage.awaitTermination(60, TimeUnit.SECONDS)) {
                log.accept("Scenes still being written after a minute");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public synchronized Collection<SceneEntry> scenes() {
        return List.copyOf(scenes.values());
    }

    public synchronized SceneEntry get(String id) {
        return scenes.get(id);
    }

    private Path folderOf(String id) {
        return folder.resolve("scenes").resolve(id);
    }

    public Path blendFile(String id) {
        return folderOf(id).resolve("scene.blend");
    }

    private Path displayFile(String id) {
        return folderOf(id).resolve("display.bmd");
    }

    // ---------------------------------------------------------------- peers

    public void join(Peer peer) {
        peers.put(peer.id(), peer);
        peer.send(listFor(peer));
        for (SceneEntry scene : scenes()) {
            Motion motion = scripts == null ? null : scripts.motion(scene.id());
            if (motion != null) {
                peer.send(moved(scene.id(), motion.snapshot(), true));
            }
        }
        if (physics != null) {
            physics.join(peer::send);
        }
    }

    public static Message moved(String id, JsonArray items, boolean full) {
        JsonObject json = Message.json("scene_motion");
        json.addProperty("id", id);
        json.add("items", items);
        if (full) {
            json.addProperty("full", true);
        }
        return Message.of(json);
    }

    public void leave(String peerId) {
        peers.remove(peerId);
        for (String id : List.copyOf(editors.keySet())) {
            quit(id, peerId, true);
        }
    }

    private String owner(String id) {
        List<String> all = editors.get(id);
        return all == null || all.isEmpty() ? null : all.getFirst();
    }

    /** Someone does not edit a scene any more. If others do, it goes on with them: what is not saved is theirs. */
    private void quit(String id, String peerId, boolean discard) {
        List<String> all = editors.get(id);
        if (all == null || !all.contains(peerId)) {
            return;
        }
        look(id, peerId, false);
        all.remove(peerId);
        if (!all.isEmpty()) {
            company(id, "");
        } else {
            editors.remove(id);
            if (discard) {
                discard(id, false);
            }
        }
    }

    private void look(String id, String peerId, boolean visible) {
        java.util.Set<String> eyes = looking.computeIfAbsent(id, k -> new java.util.HashSet<>());
        boolean before = !eyes.isEmpty();
        if (visible) {
            eyes.add(peerId);
        } else {
            eyes.remove(peerId);
        }
        if (before == eyes.isEmpty()) {
            edited(id, visible);
        }
        if (eyes.isEmpty()) {
            looking.remove(id);
        }
    }

    /** Tells all who edit a scene who they are. @param newest the name of who has just come, or "" */
    private void company(String id, String newest) {
        List<String> all = editors.getOrDefault(id, List.of());
        JsonArray players = new JsonArray();
        for (String one : all) {
            JsonObject player = new JsonObject();
            player.addProperty("id", one);
            player.addProperty("name", peers.containsKey(one) ? peers.get(one).name() : "?");
            players.add(player);
        }
        for (String one : all) {
            if (peers.containsKey(one)) {
                JsonObject json = Message.json("scene_company");
                json.addProperty("id", id);
                json.addProperty("me", one);
                json.addProperty("guest", !one.equals(all.getFirst()));
                json.addProperty("newest", newest);
                json.add("players", players);
                peers.get(one).send(Message.of(json));
            }
        }
    }

    /** The editor gives a scene back without saving it: it is again what was saved, or nothing. */
    private void discard(String id, boolean forget) {
        editors.remove(id);
        looking.remove(id);
        SceneEntry entry = get(id);
        if (forget && entry != null && entry.revision() == 0 && !started(id)) {
            synchronized (this) {
                scenes.remove(id);
            }
            unsaved.remove(id);
            solids.remove(id);
            waters.remove(id);
            changed();
        } else if (unsaved.remove(id) != null) {
            storage.execute(() -> solidify(id, read(displayFile(id)), true));
            JsonObject json = Message.json("scene_revert");
            json.addProperty("id", id);
            peers.values().forEach(peer -> peer.send(Message.of(json)));
        }
    }

    private synchronized Message listFor(Peer peer) {
        JsonObject json = Message.json("scenes");
        JsonArray array = new JsonArray();
        for (SceneEntry scene : scenes.values()) {
            if (scene.generated() && !awake.contains(scene.id())) {
                continue; // far from everyone
            }
            // the path of a project is nobody else's business
            JsonObject one = (peer.local() ? scene : scene.linkedTo("", false)).toJson();
            Wet wet = waters.get(scene.id());
            if (wet != null) {
                one.addProperty("water", wet.water.radius() <= 0 ? -1 : wet.water.radius() * scene.scale());
            }
            array.add(one);
        }
        json.add("scenes", array);
        json.addProperty("online", peers.size());
        json.addProperty("last", last.getOrDefault(peer.id(), ""));
        return Message.of(json);
    }

    private void changed() {
        store();
        peers.values().forEach(peer -> peer.send(listFor(peer)));
    }

    private static void refuse(Peer peer, String key) {
        JsonObject json = Message.json("scene_refused");
        json.addProperty("key", key);
        peer.send(Message.of(json));
    }

    // ---------------------------------------------------------------- changes

    public SceneEntry create(String name, String dimension, double x, double y, double z, float yaw) {
        String id;
        synchronized (this) {
            do {
                id = UUID.randomUUID().toString().substring(0, 8);
            } while (scenes.containsKey(id) || Files.exists(folderOf(id)));
            String title = name.isBlank() ? "Scene " + (scenes.size() + 1) : name.strip();
            scenes.put(id, new SceneEntry(id, title.substring(0, Math.min(title.length(), MAX_NAME)), dimension, x, y, z, yaw, 1, "", false, true, false, "", 0, -1, ""));
        }
        changed();
        return get(id);
    }

    public void update(SceneEntry entry) {
        synchronized (this) {
            if (!scenes.containsKey(entry.id())) {
                return;
            }
            scenes.put(entry.id(), entry);
        }
        changed();
    }

    /** Takes the scene out of the world. Its files go to {@code blendermine/deleted}: nothing is lost. */
    public void delete(String id) {
        synchronized (this) {
            if (scenes.remove(id) == null) {
                return;
            }
            scenes.values().removeIf(entry -> { // those that appeared by themselves are nothing without it
                boolean same = entry.of().equals(id);
                if (same) {
                    awake.remove(entry.id());
                    solids.remove(entry.id());
                    models.remove(entry.id());
                    waters.remove(entry.id());
                    storage.execute(() -> script(entry.id(), null, false));
                }
                return same;
            });
            awake.remove(id);
        }
        models.remove(id);
        templates.remove(id);
        editors.remove(id);
        unsaved.remove(id);
        solids.remove(id);
        waters.remove(id);
        storage.execute(() -> {
            script(id, null, false);
            try {
                if (Files.exists(folderOf(id))) {
                    Path trash = folder.resolve("deleted");
                    Files.createDirectories(trash);
                    Files.move(folderOf(id), trash.resolve(id));
                }
            } catch (IOException e) {
                log.accept("Could not move the files of " + id + ": " + e);
            }
        });
        changed();
    }

    /** Keeps what Minecraft draws of a scene. Any thread: a client that leaves its own world calls it directly. */
    public SceneEntry saveDisplay(String id, String linked, boolean ahead, byte[] display) {
        SceneEntry entry;
        synchronized (this) {
            entry = scenes.get(id);
            if (entry == null) {
                return null;
            }
            entry = entry.linkedTo(linked, ahead).saved();
            scenes.put(id, entry);
            unsaved.remove(id);
        }
        int revision = entry.revision();
        storage.execute(() -> {
            write(displayFile(id), display);
            solidify(id, display, true);
            templates.remove(id);
            List<String> like = new ArrayList<>();
            synchronized (this) {
                scenes.replaceAll((other, one) -> one.of().equals(id) ? one.revised(revision) : one);
                scenes.values().stream().filter(one -> one.of().equals(id)).forEach(one -> like.add(one.id()));
            }
            like.forEach(this::live);
        });
        store();
        return entry;
    }

    // ---------------------------------------------------------------- versions

    private static final int MAX_VERSIONS = 20;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    /** Names of folders: when they were saved. With a "u", it never was: found after a crash. */
    private static final String VERSION = "\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\du?";

    private Path versionsOf(String id) {
        return folderOf(id).resolve("versions");
    }

    /** What was saved of a scene, the last one first: names like {@code 2026-12-19_14-05-33}. */
    public List<String> versions(String id) {
        if (!SceneEntry.validId(id) || !Files.isDirectory(versionsOf(id))) {
            return List.of();
        }
        try (var folders = Files.list(versionsOf(id))) {
            return folders.map(folder -> folder.getFileName().toString()).filter(name -> name.matches(VERSION)).sorted(Comparator.reverseOrder()).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** After a save. Any thread. */
    public void keepVersion(String id) {
        storage.execute(() -> archive(id));
    }

    /** Keeps the scene as it is saved now, unless one of its versions is just that. On the storage thread. */
    private void archive(String id) {
        Path blend = blendFile(id);
        try {
            if (!Files.exists(blend)) {
                return;
            }
            for (String name : versions(id)) {
                Path other = versionsOf(id).resolve(name).resolve("scene.blend");
                if (Files.exists(other) && Files.size(other) == Files.size(blend) && Files.getLastModifiedTime(other).equals(Files.getLastModifiedTime(blend))) {
                    return;
                }
            }
            Path part = versionsOf(id).resolve("part");
            Parcel.delete(part);
            Files.createDirectories(part);
            Files.copy(blend, part.resolve("scene.blend"), StandardCopyOption.COPY_ATTRIBUTES);
            if (Files.exists(displayFile(id))) {
                Files.copy(displayFile(id), part.resolve("display.bmd"), StandardCopyOption.COPY_ATTRIBUTES);
            }
            Files.move(part, freeVersion(id, blend, ""));
            List<String> all = versions(id);
            for (String old : all.subList(Math.min(all.size(), MAX_VERSIONS), all.size())) {
                Parcel.delete(versionsOf(id).resolve(old));
            }
        } catch (IOException e) {
            log.accept("The versions of " + id + " are not kept: " + e);
        }
    }

    /** Named after the time of the file. */
    private Path freeVersion(String id, Path file, String suffix) throws IOException {
        LocalDateTime time = LocalDateTime.ofInstant(Files.getLastModifiedTime(file).toInstant(), ZoneId.systemDefault());
        Path target;
        do {
            target = versionsOf(id).resolve(STAMP.format(time) + suffix);
            time = time.plusSeconds(1);
        } while (Files.exists(target));
        return target;
    }

    /** The list goes to the one who edits the scene, for the menu of Blender. */
    private void tellVersions(Peer peer, String id) {
        storage.execute(() -> {
            JsonObject json = Message.json("scene_versions");
            json.addProperty("id", id);
            JsonArray items = new JsonArray();
            versions(id).forEach(items::add);
            json.add("items", items);
            peer.send(Message.of(json));
        });
    }

    /**
     * The scene is again as it was in one of its versions. What is saved now is one of them, so nothing is lost. False if it
     * cannot be.
     *
     * @param peer who wants it, and is told why it cannot be; or null for the console
     */
    public boolean restore(Peer peer, String id, String version) {
        SceneEntry entry = get(id);
        String editor = owner(id), problem = "";
        if (entry == null) {
            problem = "unknown_scene";
        } else if (peer != null && !peer.canEdit()) {
            problem = "not_allowed";
        } else if (!versions(id).contains(version)) {
            problem = "unknown_version";
        } else if (editor != null && peers.containsKey(editor) && (peer == null || !editor.equals(peer.id()))) {
            problem = "already_edited";
        }
        if (!problem.isEmpty()) {
            if (peer != null) {
                refuse(peer, problem);
            }
            return false;
        }
        synchronized (this) {
            entry = entry.linkedTo(entry.linked(), !entry.linked().isEmpty()).saved();
            scenes.put(id, entry);
            unsaved.remove(id);
        }
        storage.execute(() -> {
            archive(id);
            Path from = versionsOf(id).resolve(version);
            try {
                Path cut = folderOf(id).resolve("scene.unsaved.blend"); // of a crash: it would be opened instead
                if (Files.exists(cut)) {
                    Path kept = freeVersion(id, cut, "u");
                    Files.createDirectories(kept);
                    Files.move(cut, kept.resolve("scene.blend"));
                }
                for (String name : List.of("scene.blend", "display.bmd")) {
                    if (Files.exists(from.resolve(name))) {
                        Files.copy(from.resolve(name), folderOf(id).resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                    }
                }
            } catch (IOException e) {
                log.accept("The version " + version + " of " + id + " is not back: " + e);
            }
            solidify(id, read(displayFile(id)), true);
        });
        changed();
        JsonObject json = Message.json("scene_restored");
        json.addProperty("id", id);
        json.addProperty("version", version);
        peers.values().forEach(one -> one.send(Message.of(json)));
        if (peer != null) {
            tellVersions(peer, id);
        }
        return true;
    }

    // ---------------------------------------------------------------- one file

    /** Gives a player what they need to put the scene in a file. */
    private void share(Peer peer, String id) {
        SceneEntry entry = get(id);
        if (entry == null || !peer.canEdit() || entry.revision() == 0) {
            refuse(peer, entry == null ? "unknown_scene" : !peer.canEdit() ? "not_allowed" : "share_unsaved");
            return;
        }
        storage.execute(() -> {
            JsonObject json = Message.json("scene_package");
            json.addProperty("id", id);
            json.addProperty("name", entry.name());
            byte[] display = read(displayFile(id)), blend = new byte[0];
            if (peer.local()) { // where it is, so that the files next to it are found
                json.addProperty("file", blendFile(id).toAbsolutePath().normalize().toString());
            } else {
                blend = read(blendFile(id));
            }
            json.addProperty("display", display.length);
            byte[] both = Arrays.copyOf(display, display.length + blend.length);
            System.arraycopy(blend, 0, both, display.length, blend.length);
            peer.send(Message.of(json, both));
        });
    }

    /** A scene that comes from a file: a new one, in front of the player. */
    private void receiveShared(Peer peer, Message message) {
        if (!peer.canEdit()) {
            refuse(peer, "not_allowed");
            return;
        }
        Path unpacked = peer.local() && message.json.has("folder") ? Path.of(message.string("folder")) : null;
        byte[] bytes = message.bytes();
        int size = Math.clamp(message.integer("display"), 0, bytes.length);
        byte[] display = unpacked != null ? read(unpacked.resolve("display.bmd")) : Arrays.copyOf(bytes, size);
        SceneEntry entry = create(message.string("name"), message.string("dimension"), message.real("x"), message.real("y"), message.real("z"), 0);
        String id = entry.id();
        storage.execute(() -> {
            if (unpacked == null) {
                write(blendFile(id), Arrays.copyOfRange(bytes, size, bytes.length));
                return;
            }
            try (var files = Files.walk(unpacked)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Path target = folderOf(id).resolve(unpacked.relativize(file).toString());
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
                }
                Parcel.delete(unpacked);
            } catch (IOException e) {
                log.accept("The files of " + id + " are not all there: " + e);
            }
        });
        saveDisplay(id, "", false, display);
        changed();
        JsonObject json = Message.json("scene_received");
        json.addProperty("id", id);
        json.addProperty("name", entry.name());
        peer.send(Message.of(json));
    }

    /** Gives a scene to a player to edit, unless someone else has it. */
    public void edit(Peer peer, String id) {
        SceneEntry entry = get(id);
        if (entry == null) {
            refuse(peer, "unknown_scene");
            return;
        }
        if (!peer.canEdit()) {
            refuse(peer, "not_allowed");
            return;
        }
        if (entry.generated()) {
            refuse(peer, "generated"); // its template is the one to open
            return;
        }
        if (entry.revision() > 0 && !Files.exists(blendFile(id)) && Files.exists(displayFile(id)) && !started(id)) {
            refuse(peer, "sealed"); // it came as a mod: there is no project to open, and an empty one must not replace it
            return;
        }
        List<String> all = editors.computeIfAbsent(id, k -> new ArrayList<>());
        all.removeIf(one -> !peers.containsKey(one));
        if (!all.isEmpty() && !all.getFirst().equals(peer.id())) { // someone has it: they work together, from what it is now
            if (all.remove(peer.id())) {
                look(id, peer.id(), false);
            }
            JsonObject ask = Message.json("scene_ask_blend");
            ask.addProperty("id", id);
            ask.addProperty("for", peer.id());
            peers.get(all.getFirst()).send(Message.of(ask));
            return;
        }
        if (all.isEmpty()) {
            all.add(peer.id());
        }
        synchronized (this) {
            last.put(peer.id(), id);
        }
        if (entry.hidden()) {
            update(entry.hidden(false)); // what is in Blender is in the world
        }
        store();
        keepVersion(id); // what is there now can be found again, whatever happens to it
        tellVersions(peer, id);
        JsonObject json = Message.json("scene_open");
        json.addProperty("id", id);
        json.addProperty("revision", entry.revision());
        if (peer.local()) {
            json.addProperty("file", blendFile(id).toAbsolutePath().normalize().toString());
            json.addProperty("linked", entry.linked());
            json.addProperty("ahead", entry.ahead());
            storage.execute(() -> peer.send(Message.of(json))); // after a pending write
        } else {
            storage.execute(() -> peer.send(Message.of(json, read(blendFile(id)))));
        }
    }

    /** The first editor gives the scene as it is in their Blender to someone who joins. */
    private void welcome(Peer owner, Message message) {
        String id = message.string("id");
        Peer peer = peers.get(message.string("for"));
        byte[] blend = message.bytes();
        if (peer == null || !peer.canEdit() || !owner.id().equals(owner(id)) || peer.id().equals(owner.id())) {
            return;
        }
        if (blend.length == 0) {
            refuse(peer, "already_edited");
            return;
        }
        List<String> all = editors.get(id);
        if (!all.contains(peer.id())) {
            all.add(peer.id());
        }
        JsonObject json = Message.json("scene_open");
        json.addProperty("id", id);
        json.addProperty("revision", get(id).revision());
        json.addProperty("shared", true);
        peer.send(Message.of(json, blend));
        company(id, peer.name());
    }

    private byte[] read(Path file) {
        try {
            return Files.exists(file) ? Files.readAllBytes(file) : new byte[0];
        } catch (IOException e) {
            log.accept("Could not read " + file + ": " + e);
            return new byte[0];
        }
    }

    // ---------------------------------------------------------------- library

    /** Reads what the world shows of a scene, for whoever needs all of it; null if it cannot be read. On another thread. */
    public void model(String id, Consumer<SceneModel> then) {
        storage.execute(() -> {
            SceneEntry entry = get(id);
            byte[] display = entry == null ? new byte[0] : displayOf(entry);
            SceneModel model = null;
            try {
                model = display.length == 0 ? null : SceneModel.read(new ByteArrayInputStream(display));
            } catch (IOException e) {
                log.accept("The scene " + id + " cannot be read: " + e);
            }
            then.accept(model);
        });
    }

    /** Scenes kept outside of the worlds, to use again in another one. */
    private static Path library() {
        return Path.of(System.getProperty("user.home"), ".blendermine", "library");
    }

    public static List<String> inLibrary() {
        try (var folders = Files.exists(library()) ? Files.list(library()) : java.util.stream.Stream.<Path>empty()) {
            return folders.filter(folder -> Files.exists(folder.resolve("display.bmd"))).map(folder -> folder.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** The name of a folder that any system accepts; never outside of the library. */
    private static String fileName(String name) {
        String safe = name.replaceAll("[^\\p{L}\\p{N} _-]", "_").strip();
        return safe.isEmpty() ? "scene" : safe;
    }

    /** Copies the saved scene in the library, over the one of the same name. False if it was never saved. */
    public boolean toLibrary(String id, Consumer<String> done) {
        SceneEntry entry = get(id);
        if (entry == null || entry.revision() == 0) {
            return false;
        }
        String name = fileName(entry.name());
        storage.execute(() -> {
            try {
                Path folder = library().resolve(name);
                Files.createDirectories(folder);
                for (Path file : List.of(blendFile(id), displayFile(id))) {
                    if (Files.exists(file)) {
                        Files.copy(file, folder.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                done.accept(name);
            } catch (IOException e) {
                log.accept("Not copied to the library: " + e);
            }
        });
        return true;
    }

    /** A copy of a scene of the library, there. Null if there is no such scene. */
    public SceneEntry fromLibrary(String name, String dimension, double x, double y, double z) {
        if (!inLibrary().contains(name)) {
            return null;
        }
        SceneEntry entry = create(name, dimension, x, y, z, 0);
        byte[] display = read(library().resolve(name).resolve("display.bmd")), blend = read(library().resolve(name).resolve("scene.blend"));
        storage.execute(() -> write(blendFile(entry.id()), blend));
        saveDisplay(entry.id(), "", false, display);
        changed();
        return get(entry.id());
    }

    /** A scene that is only what it shows, without a project: nobody can edit it. */
    public SceneEntry fromDisplay(String name, String dimension, double x, double y, double z, float yaw, byte[] display) {
        SceneEntry entry = create(name, dimension, x, y, z, yaw);
        saveDisplay(entry.id(), "", false, display);
        changed();
        return get(entry.id());
    }

    /** Another scene like this one, placed elsewhere: its own files, which nobody edits with the first. Null if there is none. */
    public SceneEntry copy(String id, String dimension, double x, double y, double z, float yaw) {
        SceneEntry source = get(id);
        if (source == null) {
            return null;
        }
        byte[] display = unsaved.get(id);
        display = display != null ? display : read(displayFile(id));
        byte[] blend = read(blendFile(id));
        SceneEntry entry = create(source.name(), dimension, x, y, z, yaw);
        storage.execute(() -> write(blendFile(entry.id()), blend));
        saveDisplay(entry.id(), "", false, display);
        SceneEntry made = get(entry.id());
        if (made != null) {
            update(made.scaled(source.scale()).playing(source.playing()));
        }
        changed();
        return get(entry.id());
    }

    // ---------------------------------------------------------------- messages

    public void receive(Peer peer, Message message) {
        String id = message.string("id");
        switch (message.type()) {
            case "scene_create" -> {
                if (!peer.canEdit()) {
                    refuse(peer, "not_allowed");
                    return;
                }
                SceneEntry entry = create(message.string("name"), message.string("dimension"), message.real("x"), message.real("y"),
                        message.real("z"), message.number("yaw", 0));
                edit(peer, entry.id());
            }
            case "scene_edit" -> edit(peer, id);
            case "scene_release" -> {
                quit(id, peer.id(), false);
            }
            case "scene_place" -> {
                SceneEntry entry = get(id);
                float scale = message.number("scale", 1);
                double far = Math.max(Math.abs(message.real("x")), Math.abs(message.real("z")));
                if (entry != null && peer.canEdit() && scale >= 0.001F && scale <= 1000 && far < 3e7 && Math.abs(message.real("y")) < 1e5) {
                    update(entry.at(message.string("dimension"), message.real("x"), message.real("y"), message.real("z"), message.number("yaw", 0)).scaled(scale));
                }
            }
            case "scene_ui" -> {
                if (editors.getOrDefault(id, List.of()).contains(peer.id())) {
                    look(id, peer.id(), message.flag("visible"));
                }
            }
            case "scene_button" -> {
                if (scripts != null && get(id) != null) {
                    scripts.event(id, message.string("object"), peer.id(), "button", message.string("label"));
                }
            }
            case "scene_click" -> {
                if (scripts != null && get(id) != null) {
                    scripts.click(id, message.string("object"), peer.id());
                    if (scripts.motion(id) != null) {
                        world.clicked(get(id), scripts.motion(id), message.string("object"), peer.id());
                    }
                }
            }
            case "scene_discard" -> {
                if (edits(peer, id) && editors.get(id).size() == 1) {
                    look(id, peer.id(), false);
                    discard(id, true);
                } else {
                    quit(id, peer.id(), false);
                }
            }
            case "scene_fetch" -> {
                SceneEntry entry = get(id);
                if (entry != null && entry.revision() > 0) {
                    JsonObject json = Message.json("scene_display");
                    json.addProperty("id", id);
                    json.addProperty("revision", entry.revision());
                    storage.execute(() -> peer.send(Message.of(json, displayOf(entry))));
                }
            }
            case "scene_display" -> {
                if (edits(peer, id) && message.flag("unsaved")) {
                    byte[] display = message.bytes();
                    unsaved.put(id, display);
                    storage.execute(() -> solidify(id, display, false));
                } else if (edits(peer, id)) {
                    SceneEntry entry = saveDisplay(id, peer.local() ? message.string("linked") : "", peer.local() && message.flag("ahead"), message.bytes());
                    if (entry != null) {
                        if (peer.local()) { // the file of another player comes after
                            keepVersion(id);
                            tellVersions(peer, id);
                        }
                        JsonObject json = Message.json("scene_saved");
                        json.addProperty("id", id);
                        json.addProperty("revision", entry.revision());
                        peer.send(Message.of(json));
                        peers.values().forEach(p -> p.send(listFor(p)));
                    }
                }
            }
            case "scene_blend_for" -> welcome(peer, message);
            case "scene_together" -> {
                List<String> all = editors.getOrDefault(id, List.of());
                if (peer.canEdit() && all.contains(peer.id())) {
                    JsonObject json = message.json.deepCopy();
                    json.addProperty("from", peer.id());
                    Message told = Message.of(json, message.bytes());
                    for (String one : all) {
                        if (!one.equals(peer.id()) && peers.containsKey(one)) {
                            peers.get(one).send(told);
                        }
                    }
                }
            }
            case "scene_blend" -> {
                if (edits(peer, id) && (!peer.local() || message.flag("remote"))) {
                    byte[] blend = message.bytes();
                    storage.execute(() -> write(blendFile(id), blend));
                    keepVersion(id);
                    tellVersions(peer, id);
                }
            }
            case "scene_restore" -> restore(peer, id, message.string("version"));
            case "scene_share" -> share(peer, id);
            case "scene_receive" -> receiveShared(peer, message);
            case "scene_live" -> {
                if (edits(peer, id)) {
                    for (Peer other : new ArrayList<>(peers.values())) {
                        if (!other.id().equals(peer.id())) {
                            other.send(message);
                        }
                    }
                }
            }
            default -> log.accept("Unknown message from a client: " + message.type());
        }
    }

    private void edited(String id, boolean visible) {
        if (scripts != null) {
            scripts.edited(id, visible);
        }
        if (physics != null) {
            physics.edited(id, visible);
        }
    }

    private boolean edits(Peer peer, String id) {
        return get(id) != null && peer.canEdit() && peer.id().equals(owner(id));
    }
}
