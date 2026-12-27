package blendermine.core.client;

import blendermine.core.link.LinkServer;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.script.Motion;
import blendermine.core.session.BlenderSession;
import blendermine.core.solid.SolidScene;
import blendermine.core.solid.SolidWorld;
import blendermine.core.water.Water;
import blendermine.core.water.WaterWorld;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The player's side: the scenes around, and the one Blender that edits them. Blender starts with the first scene
 * opened and stays in the background until the player leaves the world, so it comes back at once.
 *
 * <p>Knows nothing of Minecraft: {@link Host} is the adapter. Everything runs on the client thread.
 */
public final class Studio implements SolidWorld, WaterWorld {
    public interface Host {
        Path gameDirectory();

        /** To the server of the world. */
        void send(Message message);

        /** Tells the player: {@code key} is a translation key without its prefix. */
        void tell(boolean warning, String key, Object... args);

        void showUi();

        void hideUi();

        /** The world runs in this very game. Otherwise its server is not trusted with the files of this computer. */
        boolean ownsWorld();

        /** Width, height (pixels) and dots per inch of what Blender gets. */
        int[] desktop();

        /** Later, on the client thread. */
        void execute(Runnable task);

        /** About the Minecraft world in Blender, and the game rendered by Blender. */
        void viewport(Message message);

        /** Changes are not saved in the world: what to do with them? */
        void ask(Question question, String scene, Consumer<Answer> answer);

        /** The mod carries a Blender that is not on this computer yet: may it be written in this folder? */
        void askInstall(Path folder, long megabytes, Consumer<Boolean> answer);

        /** Tells the player where to download Blender and to unpack it in this folder. Answers yes once it is there. */
        void askFetch(Path folder, Consumer<Boolean> answer);

        /** It is there now, in this folder. */
        void installed(Path folder);

        /** A new scene where the player is. */
        void newScene();

        /** The server asks to bring blocks in the scene: a box, {@code x0..z1}. */
        void importBlocks(Message box);

        /** The player typed these scripts here: they may run in the worlds of this computer. */
        void trustScripts(List<String> digests);

        void log(String text, Throwable error);

        /** A message this core does not know: the game may. */
        default boolean extra(Message message) {
            return false;
        }
    }

    public enum Phase {OFF, STARTING, RUNNING}

    /** When the question is asked: back to the game, on the way to another scene, or out of the world. */
    public enum Question {CLOSE, SWITCH, QUIT}

    public enum Answer {SAVE, DISCARD, CANCEL}

    /** Next to the world's copy, as in project.py: exists only when the last session was cut short. */
    private static final String RECOVERY = "scene.unsaved.blend";
    private static final long AUTOSAVE = TimeUnit.SECONDS.toNanos(120), QUIET = TimeUnit.SECONDS.toNanos(3);
    /** Minecraft calls itself frozen after 15 seconds. */
    private static final long LEAVE_TIMEOUT = TimeUnit.SECONDS.toMillis(9);

    private final Host host;
    private final Map<String, ClientScene> scenes = new LinkedHashMap<>();
    private final Map<Integer, String> requests = new HashMap<>();
    /** Those of them that save nothing. */
    private final Set<Integer> shows = new HashSet<>();
    private int sending;
    private final List<Message> batch = new ArrayList<>();
    private BlenderSession session;
    private LinkServer link;
    private Phase phase = Phase.OFF;
    private String failure = "";
    /** The scene asked for, the one in Blender, and the one Blender is loading. */
    private String wanted = "", current = "", opening = "";
    private int savedRevision = -1;
    private boolean uiVisible, local, quiet;
    /** Blender has changes that are not in the world; the player said to leave it so; some are not even in the recovery file. */
    private boolean unsaved, declined, autosaveDue;
    private long lastChange, lastSave;
    /** The scene this player edited last in this world, from the server. */
    private String last = "";
    private int requestCount;
    private String lastFileWarning = "";
    /** The scene in Blender is no longer the one of the world, which went back to a version. */
    private boolean stale;
    /** Once what is in Blender is in the world. */
    private Runnable afterSave;
    /** Versions of the scenes this player edits, the last one first. */
    private final Map<String, JsonArray> versions = new HashMap<>();
    /** Someone else opened the scene in Blender first: that one saves it, and shows it to the world. */
    private boolean guest;
    /** Those who edit the scene in Blender, as the server says; null alone. */
    private Message company;
    private final Map<String, Message> companies = new HashMap<>();
    /** There are other players: they see what is done here, even in our own world. */
    private boolean watched;
    /** From the others, while Blender opens the scene. */
    private final List<Message> early = new ArrayList<>();
    /** Commits applied since the start, for the tests. */
    public int commits;

    public Studio(Host host) {
        this.host = host;
        BlenderSession.cleanLeftovers(sessions());
    }

    private Path sessions() {
        return host.gameDirectory().resolve("blendermine").resolve("sessions");
    }

    private Path remoteFile(String id) {
        return host.gameDirectory().resolve("blendermine").resolve("remote").resolve(id).resolve("scene.blend");
    }

    private static Message about(String type, String id) {
        JsonObject json = Message.json(type);
        json.addProperty("id", id);
        return Message.of(json);
    }

    // ---------------------------------------------------------------- state

    public Collection<ClientScene> scenes() {
        return scenes.values();
    }

    public ClientScene scene(String id) {
        return scenes.get(id);
    }

    /** The scene in Blender, or null. */
    public ClientScene current() {
        return scenes.get(current);
    }

    public BlenderSession session() {
        return session;
    }

    public Phase phase() {
        return phase;
    }

    /** Why Blender could not start, as a translation key without its prefix, or "". */
    public String failure() {
        return failure;
    }

    /** Blender shows the scene the player asked for. */
    public boolean ready() {
        return phase == Phase.RUNNING && session.ready() && opening.isEmpty() && current.equals(wanted) && !current.isEmpty();
    }

    /** Blender listens, with or without a scene. */
    public boolean running() {
        return phase == Phase.RUNNING && opening.isEmpty();
    }

    /** The scene in Blender is not the one the world keeps. */
    public boolean unsaved() {
        return phase == Phase.RUNNING && !current.isEmpty() && unsaved && !guest;
    }

    /** The scene in Blender is also in the one of someone else, who opened it first. */
    public boolean guest() {
        return guest;
    }

    /** How many edit the scene, this player included. */
    public int editors() {
        return company == null ? 1 : company.json.getAsJsonArray("players").size();
    }

    /** The scene this player worked on last, or null. */
    public ClientScene last() {
        return scenes.get(last);
    }

    /** Nothing waits for Blender's answer. */
    public boolean settled() {
        return requests.isEmpty() && opening.isEmpty();
    }

    /** The baked animation runs, rather than the state of Blender's timeline. */
    public boolean animates(ClientScene scene) {
        return scene.entry().playing() && scene.model() != null && scene.model().animation() != null && !(scene.live() && uiVisible);
    }

    /** The scripts of the world move its objects, rather than what is done in Blender. */
    public boolean moves(ClientScene scene) {
        return scene.model() != null && scene.model().moves() && !(scene.live() && uiVisible);
    }

    /** A tick of the game, before anything moves. */
    public void advance() {
        scenes.values().forEach(scene -> scene.motion().advance());
    }

    /** The player clicks on an object that has a script. */
    public void click(SolidWorld.Pick pick) {
        JsonObject json = Message.json("scene_click");
        json.addProperty("id", pick.scene().placement().id());
        json.addProperty("object", pick.object());
        host.send(Message.of(json));
    }

    /** Puts a scene somewhere else in the world. */
    public void place(SceneEntry entry) {
        JsonObject json = entry.toJson();
        json.addProperty("type", "scene_place");
        host.send(Message.of(json));
    }

    private void tellUi(boolean visible) {
        if (!current.isEmpty()) {
            JsonObject json = Message.json("scene_ui");
            json.addProperty("id", current);
            json.addProperty("visible", visible);
            host.send(Message.of(json));
            if (link != null && Machine.light()) {
                JsonObject looked = Message.json("looked"); // its viewports rest while nobody sees them
                looked.addProperty("value", visible);
                link.send(Message.of(looked));
            }
        }
    }

    @Override
    public void solids(String dimension, SolidWorld.Visitor visitor) {
        for (ClientScene scene : scenes.values()) {
            if (scene.entry().shownIn(dimension)) {
                SolidScene solid = scene.solid(moves(scene));
                if (solid != null && !solid.empty()) {
                    visitor.scene(solid, animates(scene));
                }
            }
        }
    }

    @Override
    public void waters(String dimension, WaterWorld.Visitor visitor) {
        for (ClientScene scene : scenes.values()) {
            Water water = scene.model() == null || !scene.entry().shownIn(dimension) ? null : scene.model().water();
            if (water != null) {
                visitor.water(scene.entry(), water, scene.model(), animates(scene) ? scene.model().animation() : null, scene.live() && uiVisible,
                        moves(scene) ? scene.motion() : null);
            }
        }
    }

    @Override
    public double[] seat(int entity) {
        for (ClientScene scene : scenes.values()) {
            double[] seat = moves(scene) ? scene.motion().seat(scene.entry(), entity) : null;
            if (seat != null) {
                return seat;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- opening

    /** The question is on the screen. */
    private boolean asking;

    /** Does something that needs Blender, once the player accepted to install the one of the mod if this computer has none. */
    private void withBlender(Runnable then, Runnable refused) {
        boolean lacking;
        try {
            lacking = phase == Phase.OFF && (Bundle.waits() || Edition.asks()) && Installation.find(host.gameDirectory()) == null;
        } catch (IOException e) {
            lacking = false; // start() says what is wrong
        }
        if (!lacking) {
            then.run();
            return;
        }
        if (asking) {
            refused.run();
            return;
        }
        asking = true;
        if (Edition.asks()) { // the player installs it: a yes says that it is there
            host.askFetch(Installation.runtimes(), yes -> {
                asking = false;
                if (yes) {
                    then.run();
                } else {
                    quiet = false;
                    refused.run();
                }
            });
            return;
        }
        host.askInstall(Bundle.folder(), Bundle.megabytes(), yes -> {
            asking = false;
            if (yes) {
                install();
                then.run();
            } else {
                quiet = false;
                refused.run();
            }
        });
    }

    private void install() {
        Bundle.unpack(() -> host.execute(() -> {
            if (Bundle.ready()) {
                host.installed(Bundle.folder());
            }
        }));
    }

    /** Blender is being installed, and starts after. */
    public boolean installing() {
        return unpacking != null;
    }

    /** Opens the editor on a scene. */
    public void open(String id) {
        withBlender(() -> host.send(about("scene_edit", id)), () -> {});
    }

    /** Does something with the saved scene; what Blender has of it is saved before, if it is not. */
    private void withSaved(String id, Runnable then) {
        if (id.equals(current) && unsaved()) {
            afterSave = then;
            save("first", true);
        } else {
            then.run();
        }
    }

    /** Back to a version of the scene. What is there now becomes one: nothing is lost. */
    public void restore(String id, String version) {
        withSaved(id, () -> {
            JsonObject json = Message.json("scene_restore");
            json.addProperty("id", id);
            json.addProperty("version", version);
            host.send(Message.of(json));
        });
    }

    /** Asks for the files of a scene, to make one of them. */
    public void share(String id) {
        withSaved(id, () -> host.send(about("scene_share", id)));
    }

    private void tellVersions() {
        JsonObject json = Message.json("mc_versions");
        json.add("items", versions.getOrDefault(current, new JsonArray()));
        post(Message.of(json));
    }

    /** The server went back to a version of a scene. */
    private void restored(String id, String version) {
        ClientScene scene = scenes.get(id);
        if (scene != null) {
            host.tell(false, "restored", scene.entry().name(), versionDate(version));
        }
        if (id.equals(current) && phase == Phase.RUNNING) {
            stale = true;
            unsaved = autosaveDue = declined = false;
            quiet = !uiVisible;
            open(id);
        }
    }

    /** 2026-12-19_14-05-33 as people write it. */
    public static String versionDate(String version) {
        String[] p = version.split("[-_u]");
        return p.length < 6 ? version : p[2] + "/" + p[1] + "/" + p[0] + " " + p[3] + ":" + p[4] + ":" + p[5];
    }

    /** Opens a scene in Blender without showing Blender. */
    public void openQuietly(String id) {
        quiet = true;
        open(id);
    }

    /** Starts Blender without a scene: only to look at the world with it. */
    public void startEmpty(String engine) {
        if (phase == Phase.OFF) {
            withBlender(() -> start("", "", "", "", true, engine), () -> {});
        }
    }

    /** Makes a new scene and opens it. */
    public void create(String name, String dimension, double x, double y, double z, float yaw) {
        JsonObject json = Message.json("scene_create");
        json.addProperty("name", name);
        json.addProperty("dimension", dimension);
        json.addProperty("x", x);
        json.addProperty("y", y);
        json.addProperty("z", z);
        json.addProperty("yaw", yaw);
        withBlender(() -> host.send(Message.of(json)), () -> {}); // no empty scene is left behind after a no
    }

    private void granted(Message message) {
        String id = message.string("id");
        if (!SceneEntry.validId(id)) {
            throw new IllegalArgumentException("Bad scene id");
        }
        withBlender(() -> opened(message, id), () -> host.send(about("scene_release", id))); // a command asks for nothing before
    }

    private void opened(Message message, String id) {
        if (unsaved() && !id.equals(current) && !message.flag("decided")) {
            String from = current;
            host.ask(Question.SWITCH, scenes.get(from).entry().name(), answer -> {
                if (answer == Answer.CANCEL || !current.equals(from)) {
                    quiet = false;
                    host.send(about("scene_release", id));
                    return;
                }
                if (answer == Answer.DISCARD) {
                    discard();
                }
                message.json.addProperty("decided", true);
                granted(message);
            });
            return;
        }
        boolean shared = message.flag("shared"), refreshed = shared || guest;
        local = host.ownsWorld() && message.json.has("file");
        wanted = id;
        boolean show = !quiet;
        quiet = false;
        last = id;
        if (show) {
            uiVisible = true;
            host.showUi();
        }
        boolean again = (stale || refreshed) && id.equals(current);
        stale = false;
        guest = shared;
        company = companies.get(id);
        if (phase != Phase.OFF && !again && (opening.isEmpty() ? current : opening).equals(id) && (savedRevision < 0 || message.integer("revision") == savedRevision)) {
            if (show) {
                declined = false;
                session.focus(true);
                session.redraw();
                tellUi(true);
            }
            return; // it never left
        }
        Path worldFile = local ? Path.of(message.string("file")) : remoteFile(id);
        if (!local) {
            try {
                Files.createDirectories(worldFile.getParent());
                byte[] blend = message.bytes();
                if (blend.length > 0) {
                    Files.write(worldFile, blend);
                } else {
                    Files.deleteIfExists(worldFile);
                }
            } catch (IOException e) {
                host.log("Could not write " + worldFile, e);
            }
        }
        // The project itself, unless the world's copy went further: then both are kept, and the copy is opened.
        String linked = local ? message.string("linked") : "";
        String file = Files.exists(worldFile) ? worldFile.toString() : "";
        Path recovery = worldFile.resolveSibling(RECOVERY);
        boolean recovered = Files.exists(recovery); // Blender or Minecraft was cut short
        if (recovered && !local && !shared) {
            host.tell(true, "recovery_kept", recovery); // others may have gone on since
            recovered = false;
        }
        if (recovered) {
            file = recovery.toString();
            host.tell(true, "recovered");
        } else if (!linked.isEmpty()) {
            if (!Files.exists(Path.of(linked))) {
                host.tell(true, "linked_missing", linked);
            } else if (message.flag("ahead") && !file.isEmpty()) {
                host.tell(false, "world_copy_opened", linked);
            } else {
                file = linked;
            }
        }
        boolean scripts = !recovered && !file.equals(worldFile.toString()); // a world, or a server, may come from anyone
        if (phase == Phase.OFF) {
            start(id, worldFile.toString(), file, linked, scripts, "");
        } else {
            if (unsaved()) {
                save("switch", true);
            }
            opening = id;
            JsonObject json = Message.json("open");
            json.addProperty("path", file);
            json.addProperty("world_file", worldFile.toString());
            json.addProperty("linked", linked);
            json.addProperty("scripts", scripts);
            link.send(Message.of(json));
            if (again && !show && !shared) {
                host.send(about("scene_release", id)); // it is only there to be seen
            }
        }
    }

    /** What waits for the Blender of a complete jar to be unpacked. */
    private Runnable unpacking;

    private void start(String id, String worldFile, String file, String linked, boolean scripts, String engine) {
        failure = "";
        unpacking = null;
        try {
            Installation installation = Installation.find(host.gameDirectory());
            if (installation == null && Bundle.available()) { // it is being unpacked: update() goes on
                unpacking = () -> start(id, worldFile, file, linked, scripts, engine);
                return;
            }
            if (installation == null) {
                failure = "no_runtime";
                return;
            }
            link = new LinkServer();
            List<String> arguments = new ArrayList<>();
            String extra = System.getProperty("blendermine.arguments", "").strip(); // for diagnostics: --debug-gpu...
            if (!extra.isEmpty()) {
                arguments.addAll(List.of(extra.split("\\s+")));
            }
            if (!file.isEmpty()) {
                if (!scripts) {
                    arguments.add("--disable-autoexec");
                }
                arguments.add(file);
            }
            arguments.add("--python");
            arguments.add(installation.startScript().toString());
            int[] desktop = host.desktop();
            Path logs = host.gameDirectory().resolve("logs");
            Files.createDirectories(logs);
            session = BlenderSession.start(new BlenderSession.Options(installation.executable(), sessions().resolve("session-" + System.currentTimeMillis()),
                    logs.resolve("blendermine-blender.log"), desktop[0], desktop[1], desktop[2], arguments,
                    Map.of("BLENDERMINE_PORT", String.valueOf(link.port()), "BLENDERMINE_TOKEN", link.token(), "BLENDERMINE_WORLD_FILE", worldFile,
                            "BLENDERMINE_LINKED", linked, "BLENDERMINE_ENGINE", engine, "BLENDERMINE_LIGHT", Machine.light() ? "1" : "0")));
            Machine.share(true);
            opening = id;
            phase = Phase.STARTING;
            lastSave = System.nanoTime();
        } catch (IOException | RuntimeException e) {
            failure = "start_failed";
            host.log("Blender does not start", e);
            if (link != null) {
                link.close();
                link = null;
            }
        }
    }

    /** Opens a .blend of this computer in the scene being edited, as Blender's File > Open does. */
    public void openProject(Path file) {
        if (ready()) {
            JsonObject json = Message.json("open_project");
            json.addProperty("path", file.toAbsolutePath().toString());
            link.send(Message.of(json));
        }
    }

    /** The editor is not shown any more, for whatever reason: Blender waits in the background. */
    public void uiClosed() {
        uiVisible = false;
        if (phase == Phase.RUNNING && !current.isEmpty()) {
            session.focus(false);
            tellUi(false);
        }
    }

    /**
     * The player goes back to the game, with {@link Answer#SAVE} or {@link Answer#DISCARD} when something is not saved.
     * Not saved, the scene stays as it is in Blender and in front of the player, but the world does not keep it.
     */
    private void close(boolean save) {
        if (phase != Phase.RUNNING || current.isEmpty()) {
            return;
        }
        if (guest) { // the others have all of it
            link.send(Message.of(Message.json("hidden")));
            host.send(about("scene_release", current));
            return;
        }
        if (save) {
            save("close", true);
        } else if (unsaved) {
            declined = true;
            shows.add(ask("show", "close", true));
        } else {
            link.send(Message.of(Message.json("hidden")));
            if (!saving()) {
                host.send(about("scene_release", current));
            }
        }
    }

    /** What was opened quietly is done with: kept in the world, or as it was before. */
    public void finish(boolean keep) {
        if (phase != Phase.RUNNING || current.isEmpty()) {
            return;
        }
        if (keep || !unsaved || guest) {
            close(keep && unsaved);
            return;
        }
        discard();
        host.send(about("scene_release", current));
    }

    /** The player wants to go back to the game. */
    public void requestClose() {
        if (!unsaved()) {
            host.hideUi();
            close(false);
            return;
        }
        host.ask(Question.CLOSE, current().entry().name(), answer -> {
            if (answer != Answer.CANCEL) {
                close(answer == Answer.SAVE);
            } else {
                reopen();
            }
        });
    }

    /** Back to the editor, on the scene that is there. */
    public void reopen() {
        if (phase == Phase.RUNNING && !current.isEmpty()) {
            uiVisible = true;
            host.showUi();
            session.focus(true);
            session.redraw();
            tellUi(true);
        }
    }

    /** Something is on its way to the world. */
    private boolean saving() {
        return sending > 0 || !shows.containsAll(requests.keySet());
    }

    /** The scene in Blender, or the one it is about to have; null without any. */
    public ClientScene held() {
        return phase == Phase.OFF ? null : scenes.get(opening.isEmpty() ? current : opening);
    }

    /** Forgets what is not saved: the world shows the saved scene again, or nothing. */
    private void discard() {
        ClientScene scene = scenes.get(current);
        if (scene != null) {
            scene.live(false);
            scene.model(null, -1);
        }
        host.send(about("scene_discard", current));
        link.send(Message.of(Message.json("discard")));
        unsaved = autosaveDue = false;
    }

    // ---------------------------------------------------------------- saving

    /** @param bake evaluate the animation too, which can take a while */
    public int save(String reason, boolean bake) {
        lastSave = System.nanoTime();
        unsaved = autosaveDue = declined = false;
        return ask("save", reason, bake);
    }

    private int ask(String type, String reason, boolean bake) {
        int request = ++requestCount;
        requests.put(request, current);
        JsonObject json = Message.json(type);
        json.addProperty("request", request);
        json.addProperty("reason", reason);
        json.addProperty("bake", bake);
        link.send(Message.of(json));
        return request;
    }

    private void saved(Message message, boolean leaving) {
        String id = message.integer("request") == 0 ? current : requests.remove(message.integer("request"));
        boolean written = !message.json.has("written") || message.flag("written");
        if (!message.string("error").isEmpty()) {
            if (id != null && id.equals(current)) {
                unsaved = true;
            }
            afterSave = null;
            host.tell(true, "save_failed", message.string("error"));
            return;
        }
        ClientScene scene = scenes.get(id);
        if (scene == null || scene.model() == null || !scene.live()) {
            return;
        }
        List<Message> snapshot = scene.model().snapshot();
        JsonObject json = Message.json("scene_display");
        json.addProperty("id", id);
        json.addProperty("linked", message.string("linked"));
        json.addProperty("ahead", message.flag("ahead"));
        if (!written) {
            json.addProperty("unsaved", true); // for the collisions, and for those who come later
        } else if (message.flag("changed") && (message.string("reason").equals("file") || message.string("reason").equals("menu") || message.string("reason").equals("close"))) {
            host.tell(false, "saved", scene.entry().name());
        }
        if (leaving) {
            host.send(Message.of(json, SceneModel.toBytes(snapshot)));
            sendBlend(id);
            return;
        }
        boolean closing = message.string("reason").equals("close") && !uiVisible;
        sending++;
        CompletableFuture.supplyAsync(() -> SceneModel.toBytes(snapshot)).thenAccept(bytes -> host.execute(() -> {
            sending--;
            host.send(Message.of(json, bytes));
            if (!written) {
                return;
            }
            sendBlend(id);
            if (closing && !uiVisible) {
                host.send(about("scene_release", id));
            }
            if (message.string("reason").equals("first") && afterSave != null) {
                Runnable then = afterSave;
                afterSave = null;
                then.run();
            }
        }));
    }

    private void sendBlend(String id) {
        if (local) {
            return; // Blender wrote it in the world itself
        }
        JsonObject json = Message.json("scene_blend");
        json.addProperty("id", id);
        json.addProperty("remote", true);
        try {
            host.send(Message.of(json, Files.readAllBytes(remoteFile(id))));
        } catch (IOException e) {
            host.tell(true, "save_failed", e.toString());
        }
    }

    /**
     * The player leaves the world: saves what Blender holds, unless they said not to, and lets it go. Waits for the
     * save, which is short, because the world is about to close.
     */
    public void leave() {
        if (phase == Phase.STARTING || phase == Phase.RUNNING && current.isEmpty()) {
            session.kill(); // nothing was done yet
        } else if (phase == Phase.RUNNING && (guest || (!unsaved || declined) && !saving())) {
            if (unsaved && !guest) {
                discard();
            }
            JsonObject quit = Message.json("quit");
            quit.addProperty("save", false);
            link.send(Message.of(quit));
        } else if (phase == Phase.RUNNING) {
            int request = save("leave", true);
            long deadline = System.currentTimeMillis() + LEAVE_TIMEOUT;
            boolean done = false;
            while (!done && session.alive() && System.currentTimeMillis() < deadline) {
                Message message = link.poll();
                if (message != null) {
                    done = message.type().equals("saved") && message.integer("request") == request;
                    handle(message, true);
                    if (message.type().equals("error") && message.integer("request") == request) {
                        break;
                    }
                    continue;
                }
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (!done) {
                host.log("Leaving before Blender is done saving: it goes on alone", null);
            }
            JsonObject quit = Message.json("quit");
            quit.addProperty("save", !done);
            link.send(Message.of(quit));
        }
        release();
        unpacking = null;
        scenes.clear();
        last = "";
    }

    /** The answers to {@link Question#QUIT}. */
    public void decline() {
        declined = true;
    }

    public void accept() {
        declined = false;
    }

    /** Lets Blender end by itself, cleans up behind it, and forgets it. */
    private void release() {
        if (session != null) {
            BlenderSession old = session;
            LinkServer oldLink = link;
            Thread thread = new Thread(() -> {
                if (!old.join(120_000)) {
                    old.kill();
                    old.join(5_000);
                }
                oldLink.close();
                old.dispose();
            }, "Blenmine end of session");
            thread.setDaemon(true);
            thread.start();
            Machine.share(false);
        }
        link = null;
        session = null;
        phase = Phase.OFF;
        quiet = false;
        wanted = current = opening = "";
        savedRevision = -1;
        unsaved = declined = autosaveDue = stale = false;
        afterSave = null;
        guest = false;
        company = null;
        early.clear();
        companies.clear();
        versions.clear();
        batch.clear();
        shows.clear();
        requests.clear();
        scenes.values().forEach(scene -> scene.live(false));
    }

    // ---------------------------------------------------------------- every frame

    public void update() {
        if (unpacking != null && !Bundle.busy()) {
            Runnable next = unpacking;
            unpacking = null;
            if (Bundle.ready()) {
                next.run();
            } else {
                failure = "unpack_failed";
                host.log("The Blender of the mod cannot be unpacked: " + Bundle.failure(), null);
            }
        }
        if (phase == Phase.OFF) {
            return;
        }
        for (Message message = link.poll(); message != null; message = link.poll()) {
            handle(message, false);
        }
        if (!session.alive()) {
            ended();
            return;
        }
        long now = System.nanoTime();
        if (phase == Phase.RUNNING && unsaved && autosaveDue && opening.isEmpty() && now - lastSave > AUTOSAVE && now - lastChange > QUIET) {
            autosaveDue = false;
            lastSave = now;
            link.send(Message.of(Message.json("autosave"))); // next to the world's copy, in case something goes wrong
        }
    }

    /** Blender left without being asked: File > Quit, or a crash. The world keeps what was saved last. */
    private void ended() {
        int code = session.exitCode();
        host.log("Blender ended by itself, exit code " + code, null);
        boolean started = phase == Phase.RUNNING;
        ClientScene scene = scenes.get(current);
        release();
        if (scene != null) {
            if (code == 0 || scene.entry().revision() > 0) {
                scene.model(scene.entry().revision() > 0 ? scene.model() : null, -1); // back to the saved state
            }
            host.send(about(code == 0 ? "scene_discard" : "scene_release", scene.entry().id()));
        }
        if (!started) {
            failure = "start_failed";
            return;
        }
        uiVisible = false;
        host.hideUi();
        if (code != 0) {
            host.tell(true, "crashed", code);
        }
    }

    private void handle(Message message, boolean leaving) {
        switch (message.type()) {
            case "hello" -> {
                phase = Phase.RUNNING;
                tellScenes();
            }
            case "unsaved" -> {
                if (opening.isEmpty()) {
                    unsaved = message.flag("value");
                    session.redraw(); // the button that tells it is in a bar that Blender draws again only when used
                }
            }
            case "open_scene" -> open(message.string("id"));
            case "new_scene" -> host.newScene();
            case "restore_version" -> restore(current, message.string("version"));
            case "share_scene" -> share(current);
            case "together" -> {
                if (!current.isEmpty() && !leaving) {
                    host.send(retyped(message, "scene_together", current));
                }
            }
            case "shared_blend" -> joined(message);
            case "export_mod" -> {
                String id = current;
                withSaved(id, () -> host.send(about("scene_mod", id)));
            }
            case "file" -> opened(message);
            case "reset", "mesh", "material", "texture", "objects", "remove", "anim", "scripts", "lamps", "speakers", "sound", "water", "flow", "extra" -> batch.add(message);
            case "scripts_trusted" -> {
                if (local) {
                    List<String> digests = new ArrayList<>();
                    message.json.getAsJsonArray("hashes").forEach(hash -> digests.add(hash.getAsString()));
                    host.trustScripts(digests);
                }
            }
            case "commit" -> {
                batch.add(message);
                commit();
            }
            case "saved" -> {
                applyAnimation();
                saved(message, leaving);
            }
            case "close_ui" -> {
                if (!leaving) {
                    requestClose();
                }
            }
            case "notice" -> host.tell(message.string("level").equals("warning"), "notice." + message.string("key"), message.string("name"));
            case "written_back" -> host.tell(false, "written_back", message.string("path"));
            case "error" -> {
                requests.remove(message.integer("request"));
                host.log("Blender bridge: " + message.json, null);
            }
            case "want_world", "want_view", "mc_ack", "mc_engine", "mc_done", "mc_game_failed", "toggle_game", "want_picture" -> {
                if (message.type().equals("want_picture")) {
                    applyAnimation();
                }
                if (!leaving) {
                    host.viewport(message);
                }
            }
            default -> {
                if (!host.extra(message)) {
                    host.log("Unknown message from Blender: " + message.type(), null);
                }
            }
        }
    }

    /** Blender has loaded a file: the messages that follow are about it. */
    private void opened(Message message) {
        batch.clear();
        if (!opening.isEmpty()) {
            ClientScene previous = scenes.get(current);
            if (previous != null && !current.equals(opening)) {
                previous.live(false);
                host.send(about("scene_release", current));
            }
            current = opening;
            opening = "";
            savedRevision = -1;
            unsaved = declined = autosaveDue = false;
            lastSave = System.nanoTime();
            tellScenes();
            tellVersions();
            tellUi(uiVisible);
            tellCompany();
            early.forEach(link::send);
            early.clear();
        }
        String relation = message.string("relation"), path = message.string("path");
        if (!relation.equals("same") && !relation.isEmpty() && !path.equals(lastFileWarning)) {
            lastFileWarning = path;
            host.tell(relation.equals("newer"), "file_" + relation, Path.of(path).getFileName().toString(), version(message, "version"),
                    version(message, "blender"));
        }
    }

    private static String version(Message message, String name) {
        JsonArray v = message.json.getAsJsonArray(name);
        return v.get(0).getAsInt() + "." + v.get(1).getAsInt();
    }

    /** The animation comes just before the end of a save, without a commit. */
    private void applyAnimation() {
        ClientScene scene = scenes.get(current);
        if (scene != null && scene.model() != null && scene.live()) {
            for (Message message : batch) {
                if (message.type().equals("anim")) {
                    scene.model().apply(message);
                }
            }
        }
        batch.removeIf(message -> message.type().equals("anim"));
    }

    private void commit() {
        ClientScene scene = scenes.get(current);
        boolean first = batch.get(0).type().equals("reset");
        if (scene == null || !first && !scene.live()) {
            batch.clear(); // the end of a scene that is gone
            return;
        }
        if (first) {
            SceneModel previous = scene.model();
            scene.model(new SceneModel(previous == null ? null : previous.animation()), scene.revision());
            scene.live(true);
        }
        try {
            batch.forEach(scene.model()::apply);
        } catch (RuntimeException e) {
            host.log("Bad scene message from Blender", e);
            link.send(Message.of(Message.json("resync")));
        }
        if (!guest && (!local || watched)) {
            JsonObject json = Message.json("scene_live");
            json.addProperty("id", current);
            host.send(Message.of(json, SceneModel.toBytes(batch)));
        }
        if (batch.size() > 1 && !first) {
            autosaveDue = true;
            lastChange = System.nanoTime();
        }
        batch.clear();
        commits++;
    }

    // ---------------------------------------------------------------- from the server

    /** Asks for the scenes near the player that are not there yet, forgets those that are far. */
    public void tick(String dimension, double x, double y, double z, double range) {
        for (ClientScene scene : scenes.values()) {
            SceneEntry entry = scene.entry();
            double distance = entry.dimension().equals(dimension) ? entry.distanceTo(x, y, z) : Double.MAX_VALUE;
            for (Spot spot : spots) {
                distance = Math.min(distance, entry.dimension().equals(spot.dimension) ? entry.distanceTo(spot.x, spot.y, spot.z) : Double.MAX_VALUE);
            }
            float near = (float) range + scene.water(); // its water is seen from farther than its objects
            if (distance < near && scene.outdated() && entry.generated()) { // the same as another one that is here
                ClientScene like = scenes.values().stream().filter(one -> one != scene && !one.live() && one.model() != null && one.revision() == entry.revision()
                        && (one.entry().of().equals(entry.of()) || one.entry().id().equals(entry.of()))).findFirst().orElse(null);
                if (like != null) {
                    scene.model(like.model(), entry.revision());
                    continue;
                }
                if (scenes.values().stream().anyMatch(one -> one != scene && one.fetched() && one.entry().of().equals(entry.of()))) {
                    continue; // it comes
                }
            }
            if (distance < near && scene.outdated()) {
                scene.fetching(true);
                host.send(about("scene_fetch", entry.id()));
            } else if (distance > near + 64 && !scene.live() && scene.model() != null) {
                scene.model(null, 0);
            }
        }
    }

    /** Another place that the player sees: through a portal. */
    public record Spot(String dimension, double x, double y, double z) {}

    private List<Spot> spots = List.of();

    public void elsewhere(List<Spot> now) {
        spots = now;
    }

    private final Map<String, Consumer<SceneModel>> peeks = new HashMap<>();

    /** What a scene shows, wherever it is, without keeping it: for the menu of the scenes. Null if it cannot be read. */
    public void peek(String id, Consumer<SceneModel> then) {
        ClientScene scene = scenes.get(id);
        if (scene == null || scene.model() != null) {
            then.accept(scene == null ? null : scene.model());
            return;
        }
        peeks.put(id, then);
        host.send(about("scene_fetch", id));
    }

    public void receive(Message message) {
        switch (message.type()) {
            case "scenes" -> list(message);
            case "scene_open" -> granted(message);
            case "import" -> host.importBlocks(message);
            case "restore_ask" -> restore(message.string("id"), message.string("version"));
            case "share_ask" -> share(message.string("id"));
            case "scene_together" -> {
                if (message.string("id").equals(opening.isEmpty() ? current : opening) || message.string("id").equals(wanted)) {
                    Message inside = retyped(message, "together", null);
                    if (phase == Phase.RUNNING && opening.isEmpty() && message.string("id").equals(current)) {
                        link.send(inside);
                    } else {
                        early.add(inside);
                    }
                }
            }
            case "scene_company" -> {
                companies.put(message.string("id"), message);
                if (message.string("id").equals(wanted)) {
                    boolean owner = !message.flag("guest");
                    int before = editors();
                    company = message;
                    if (guest && owner) {
                        guest = false; // who opened it first is gone: it is ours now
                        unsaved = autosaveDue = true;
                    }
                    if (editors() > before && before >= 1 && owner) {
                        host.tell(false, "together_joined", message.string("newest"));
                    }
                    if (opening.isEmpty()) {
                        tellCompany();
                    }
                }
            }
            case "scene_ask_blend" -> {
                if (phase == Phase.RUNNING && opening.isEmpty() && message.string("id").equals(current)) {
                    JsonObject json = Message.json("share_blend");
                    json.addProperty("for", message.string("for"));
                    link.send(Message.of(json));
                } else {
                    give(message.string("id"), message.string("for"), new byte[0]);
                }
            }
            case "scene_versions" -> {
                versions.put(message.string("id"), message.json.getAsJsonArray("items"));
                if (message.string("id").equals(current)) {
                    tellVersions();
                }
            }
            case "scene_restored" -> restored(message.string("id"), message.string("version"));
            case "scene_refused" -> {
                quiet = false;
                host.tell(true, message.string("key"));
            }
            case "scene_saved" -> {
                ClientScene scene = scenes.get(message.string("id"));
                if (scene != null) {
                    scene.revision(message.integer("revision"));
                    if (message.string("id").equals(current)) {
                        savedRevision = message.integer("revision");
                    }
                }
            }
            case "scene_display" -> {
                ClientScene scene = scenes.get(message.string("id"));
                if (scene == null || scene.live()) {
                    return;
                }
                int revision = message.integer("revision");
                byte[] bytes = message.bytes();
                CompletableFuture.supplyAsync(() -> read(bytes)).thenAccept(model -> host.execute(() -> {
                    Consumer<SceneModel> peek = peeks.remove(scene.entry().id());
                    if (peek != null) {
                        peek.accept(model);
                        if (scene.model() == null && !scene.fetched()) {
                            return; // it was only looked at
                        }
                    }
                    if (!scene.live()) {
                        scene.model(model, revision);
                    }
                }));
            }
            case "scene_live" -> {
                ClientScene scene = scenes.get(message.string("id"));
                if (scene != null && scene.live() && !guest && !uiVisible) {
                    passed(scene);
                }
                if (scene != null && !scene.live()) {
                    follow(scene, message);
                }
            }
            case "scene_motion" -> {
                ClientScene scene = scenes.get(message.string("id"));
                if (scene != null) {
                    if (message.flag("full")) {
                        scene.motion().reset();
                    }
                    scene.motion().push(message.json.getAsJsonArray("items"));
                }
            }
            case "scene_physics" -> {
                ClientScene scene = scenes.get(message.string("id"));
                if (scene != null) {
                    scene.motion().push(message);
                }
            }
            case "scene_seats" -> {
                ClientScene scene = scenes.get(message.string("id"));
                if (scene != null) {
                    Map<Integer, Motion.Seat> seats = new HashMap<>();
                    for (JsonElement element : message.json.getAsJsonArray("seats")) {
                        JsonArray seat = element.getAsJsonArray();
                        seats.put(seat.get(0).getAsInt(), new Motion.Seat(seat.get(1).getAsString(), seat.get(2).getAsInt()));
                    }
                    scene.motion().seats(seats);
                }
            }
            case "scene_revert" -> {
                ClientScene scene = scenes.get(message.string("id"));
                if (scene != null && !scene.live()) {
                    scene.revision(-1);
                }
            }
            default -> {
                if (!host.extra(message)) {
                    host.log("Unknown message from the server: " + message.type(), null);
                }
            }
        }
    }

    /** The same, under another name. */
    private static Message retyped(Message message, String type, String id) {
        JsonObject json = message.json.deepCopy();
        json.addProperty("type", type);
        if (id != null) {
            json.addProperty("id", id);
        }
        return Message.of(json, message.bytes());
    }

    private void tellCompany() {
        JsonObject json = Message.json("mc_company");
        json.addProperty("guest", guest);
        json.addProperty("me", company == null ? "" : company.string("me"));
        json.add("players", company == null ? new JsonArray() : company.json.getAsJsonArray("players"));
        post(Message.of(json));
    }

    /** Blender has written the scene as it is, for someone who joins. */
    private void joined(Message message) {
        byte[] blend = new byte[0];
        try {
            if (!message.string("path").isEmpty()) {
                Path file = Path.of(message.string("path"));
                blend = Files.readAllBytes(file);
                Files.delete(file);
            }
        } catch (IOException | RuntimeException e) {
            host.log("The scene cannot be given to someone who joins", e);
        }
        give(current, message.string("for"), blend);
    }

    private void give(String id, String to, byte[] blend) {
        JsonObject json = Message.json("scene_blend_for");
        json.addProperty("id", id);
        json.addProperty("for", to);
        host.send(Message.of(json, blend));
    }

    /** Someone else goes on with a scene that our Blender still has, in the background: the world shows theirs, and ours is out of date. */
    private void passed(ClientScene scene) {
        scene.live(false);
        stale = scene.entry().id().equals(current);
        unsaved = autosaveDue = false;
    }

    private void list(Message message) {
        watched = message.integer("online") > 1;
        List<String> ids = new ArrayList<>();
        for (JsonElement element : message.json.getAsJsonArray("scenes")) {
            SceneEntry entry = SceneEntry.fromJson(element.getAsJsonObject());
            ids.add(entry.id());
            ClientScene scene = scenes.get(entry.id());
            if (scene == null) {
                scenes.put(entry.id(), new ClientScene(entry));
            } else {
                scene.entry(entry);
                if (scene.live() && !guest && !uiVisible && savedRevision >= 0 && entry.revision() > savedRevision && !saving()) {
                    passed(scene);
                }
            }
            JsonElement water = element.getAsJsonObject().get("water");
            scenes.get(entry.id()).water(water == null ? 0 : water.getAsFloat() < 0 ? Float.POSITIVE_INFINITY : water.getAsFloat());
        }
        if (uiVisible && !current.isEmpty() && !ids.contains(current)) {
            host.hideUi(); // deleted while it was open
        }
        scenes.keySet().retainAll(ids);
        if (message.json.has("last")) {
            last = message.string("last");
        }
        tellScenes();
    }

    /** For the menu of Blender. */
    private void tellScenes() {
        if (phase != Phase.RUNNING) {
            return;
        }
        JsonArray items = new JsonArray();
        for (ClientScene scene : scenes.values()) {
            JsonObject item = new JsonObject();
            item.addProperty("id", scene.entry().id());
            item.addProperty("name", scene.entry().name());
            item.addProperty("current", scene.entry().id().equals(current));
            items.add(item);
        }
        JsonObject json = Message.json("mc_scenes");
        json.add("items", items);
        link.send(Message.of(json));
    }

    private SceneModel read(byte[] bytes) {
        try {
            return SceneModel.read(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            host.log("A saved scene cannot be read", e);
            return new SceneModel();
        }
    }

    /** Another player edits this scene. */
    private void follow(ClientScene scene, Message message) {
        try {
            List<Message> messages = SceneModel.messages(new ByteArrayInputStream(message.bytes()));
            if (!messages.isEmpty() && messages.get(0).type().equals("reset")) {
                scene.model(new SceneModel(), scene.revision());
            }
            if (scene.model() != null) {
                messages.forEach(scene.model()::apply);
            }
        } catch (IOException | RuntimeException e) {
            host.log("Bad live scene from the server", e);
        }
    }

    /** To Blender, whatever it does: for the Minecraft world in its viewports. */
    public void post(Message message) {
        if (phase == Phase.RUNNING) {
            link.send(message);
        }
    }

    /** For the blocks that go in the scene. */
    public boolean toBlender(Message message) {
        if (!ready()) {
            return false;
        }
        link.send(message);
        return true;
    }
}
