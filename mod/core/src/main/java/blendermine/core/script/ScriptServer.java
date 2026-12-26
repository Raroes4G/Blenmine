package blendermine.core.script;

import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Runs the scripts of a world: one Python process ({@code blendermine_scripts.py}) for all its scenes. Every tick it is
 * told what happened; while it works, it may ask things about the world, answered at once; then it says what moved.
 *
 * <p>Methods belong to the server thread, except {@link #loaded}.
 */
public final class ScriptServer {
    /** The Minecraft world. */
    public interface World {
        /** The program and its arguments; empty if it is being unpacked, null if this computer has no Python for it. */
        List<String> python() throws IOException;

        /** Its place is loaded. */
        boolean awake(SceneEntry entry);

        /** {@code players}, {@code riders}, {@code power}, {@code day}, {@code rain}: see {@code Scene.tick} in the Python file. */
        JsonObject situation(SceneEntry entry, Motion motion);

        /** A question of a script. Throws with a text for the author of the script. */
        JsonElement answer(SceneEntry entry, Motion motion, JsonObject question);

        /** To the players who can do something about it. */
        void tell(String key, Object... arguments);

        /** What the scripts moved; {@code full} to forget everything before. */
        void moved(String scene, JsonArray items, boolean full);

        /** The lamps of a scene, see {@link SceneModel#lamps}; none when it is gone. Any thread. */
        void lamps(String scene, JsonArray lamps);

        /** A player clicked on an object; the scripts are told too. */
        default void clicked(SceneEntry entry, Motion motion, String object, String player) {}

        /** The scene is gone or starts again: nobody sits on it any more. */
        void stopped(String scene);
    }

    /** How long a tick of the game may wait for the scripts. */
    private static final long BUDGET = TimeUnit.MILLISECONDS.toNanos(25), DEAD = TimeUnit.SECONDS.toNanos(15);
    private static final int SAVE_EVERY = 20 * 60;

    private static final class Running {
        final SceneModel model;
        final Motion motion = new Motion();
        JsonObject state;
        boolean blocked, paused, started;
        JsonArray clicks = new JsonArray();
        JsonArray events = new JsonArray();

        Running(SceneModel model) {
            this.model = model;
            motion.scripts(model.scripts());
        }

        /** Otherwise only the physics moves its objects. */
        boolean scripted() {
            return model.scripts() != null && !model.scripts().empty();
        }
    }

    private final java.util.function.Function<String, SceneEntry> entries;
    private final java.util.function.Function<String, Path> files;
    private final World world;
    private final java.util.function.Consumer<String> log;
    private final Map<String, Running> scenes = new LinkedHashMap<>();
    /** What came since the last tick: a scene, or null when it is gone. */
    private final Map<String, Running> arrived = new LinkedHashMap<>();
    private final Map<String, Boolean> edited = new HashMap<>();
    private Process process;
    private Writer out;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private boolean waiting, dead;
    private long since;
    private int ticks;
    private JsonObject result;

    public ScriptServer(World world, java.util.function.Function<String, SceneEntry> entries, java.util.function.Function<String, Path> files,
                        java.util.function.Consumer<String> log) {
        this.world = world;
        this.entries = entries;
        this.files = files;
        this.log = log;
    }

    /**
     * A scene is read, or gone (null). Any thread.
     *
     * @param revision of what is saved, or 0: the state of the scripts is only kept for the very same scene
     * @return where its scripts will put its objects, or null without scripts
     */
    public Motion loaded(String id, SceneModel model, int revision) {
        Running running = model == null || !model.moves() ? null : new Running(model);
        if (running != null && running.scripted() && revision > 0) {
            try {
                Path file = files.apply(id);
                if (Files.exists(file)) {
                    JsonObject saved = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                    if (saved.get("revision").getAsInt() == revision) {
                        running.state = saved.getAsJsonObject("state");
                    }
                }
            } catch (IOException | RuntimeException e) {
                log.accept("The state of the scripts of " + id + " is lost: " + e);
            }
        }
        synchronized (arrived) {
            arrived.put(id, running);
        }
        return running == null ? null : running.motion;
    }

    /** Someone looks at the scene in Blender: the scripts wait, and start again after. */
    public void edited(String id, boolean now) {
        edited.put(id, now);
        Running running = scenes.get(id);
        if (running != null && running.paused != now) {
            running.paused = now;
            if (now) {
                stop(id, running);
            }
        }
    }

    /** Something a player did that a script may answer: {@code on_<kind>(player, value)}. */
    public void event(String id, String object, String player, String kind, String value) {
        Running running = scenes.get(id);
        if (running != null && running.started && running.events.size() < 64) {
            JsonArray event = new JsonArray();
            event.add(object);
            event.add(player);
            event.add(kind);
            event.add(value);
            running.events.add(event);
        }
    }

    public void click(String id, String object, String player) {
        Running running = scenes.get(id);
        if (running != null && running.started) {
            JsonArray click = new JsonArray();
            click.add(object);
            click.add(player);
            running.clicks.add(click);
        }
    }

    public Motion motion(String id) {
        Running running = scenes.get(id);
        return running == null ? null : running.motion;
    }

    /** Scenes whose scripts wait for a word of the owner of this computer. */
    public List<String> blocked() {
        return scenes.entrySet().stream().filter(scene -> scene.getValue().blocked).map(Map.Entry::getKey).toList();
    }

    /** The owner read them, or trusts who wrote them. */
    public boolean allow(String id) {
        Running running = scenes.get(id);
        if (running == null || !running.scripted()) {
            return false;
        }
        try {
            ScriptTrust.trust(running.model.scripts().texts().values().stream().map(ScriptTrust::digest).toList());
        } catch (IOException e) {
            log.accept("The allowed scripts are not remembered: " + e);
        }
        running.blocked = false;
        dead = false;
        return true;
    }

    private void stop(String id, Running running) {
        world.stopped(id);
        running.motion.reset();
        world.moved(id, new JsonArray(), true);
        running.clicks = new JsonArray();
        running.state = null;
        if (running.started) {
            running.started = false;
            send(about("unload", id));
        }
    }

    private static JsonObject about(String op, String scene) {
        JsonObject json = new JsonObject();
        json.addProperty("op", op);
        json.addProperty("scene", scene);
        return json;
    }

    // ---------------------------------------------------------------- every tick

    public void tick(long now) {
        Map<String, Running> news;
        synchronized (arrived) {
            news = new LinkedHashMap<>(arrived);
            arrived.clear();
        }
        news.forEach((id, running) -> {
            Running old = scenes.remove(id);
            if (old != null) {
                stop(id, old);
            }
            if (running != null) {
                running.paused = edited.getOrDefault(id, false);
                running.blocked = running.scripted() && !ScriptTrust.trusts(running.model.scripts().texts().values());
                scenes.put(id, running);
                dead = false;
                if (running.blocked && entries.apply(id) != null) {
                    world.tell("scripts_blocked", entries.apply(id).name());
                }
            }
        });
        scenes.values().forEach(running -> running.motion.advance());
        if (scenes.values().stream().noneMatch(Running::scripted) || dead || !finish(BUDGET)) {
            return;
        }
        JsonObject all = new JsonObject();
        for (Map.Entry<String, Running> scene : scenes.entrySet()) {
            Running running = scene.getValue();
            SceneEntry entry = entries.apply(scene.getKey());
            if (entry == null || !entry.placed() || !running.scripted() || running.blocked || running.paused || !world.awake(entry)) {
                continue;
            }
            if (!running.started) {
                if (!start(entry, running)) {
                    return;
                }
                if (waiting) {
                    return; // Python starts: it takes a moment
                }
            }
            JsonObject situation = world.situation(entry, running.motion);
            situation.add("placement", placement(entry));
            situation.add("clicks", running.clicks);
            running.clicks = new JsonArray();
            situation.add("events", running.events);
            running.events = new JsonArray();
            all.add(scene.getKey(), situation);
        }
        if (all.size() == 0) {
            return;
        }
        JsonObject tick = new JsonObject();
        tick.addProperty("op", "tick");
        tick.addProperty("now", now);
        tick.add("scenes", all);
        send(tick);
        finish(BUDGET);
        if (++ticks % SAVE_EVERY == 0) {
            save();
        }
    }

    private static JsonArray placement(SceneEntry entry) {
        JsonArray placement = new JsonArray();
        for (double v : new double[] {entry.x(), entry.y(), entry.z(), entry.yaw(), entry.scale()}) {
            placement.add(v);
        }
        return placement;
    }

    private boolean start(SceneEntry entry, Running running) {
        if (process == null || !process.isAlive()) {
            try {
                List<String> command = world.python();
                if (command == null) {
                    dead = true;
                    world.tell("scripts_no_python");
                    return false;
                }
                if (command.isEmpty()) {
                    return false; // it is on its way
                }
                launch(command);
            } catch (IOException e) {
                dead = true;
                log.accept("The scripts cannot run: " + e);
                world.tell("scripts_stopped");
                return false;
            }
        }
        JsonObject load = about("load", entry.id());
        JsonObject scripts = running.model.scripts().source.json;
        for (String name : List.of("texts", "objects", "clips")) {
            load.add(name, scripts.get(name));
        }
        load.add("placement", placement(entry));
        SceneModel.Animation animation = running.model.animation();
        if (animation != null) {
            load.addProperty("frames", animation.frames);
            load.addProperty("fps", animation.fps);
            load.addProperty("start", animation.start);
            load.addProperty("step", animation.step);
        }
        if (running.state != null) {
            load.add("state", running.state);
        }
        running.started = true;
        send(load);
        finish(BUDGET);
        return true;
    }

    private void launch(List<String> command) throws IOException {
        lines.clear();
        waiting = false;
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().put("PYTHONIOENCODING", "utf-8");
        builder.environment().remove("PYTHONHOME");
        builder.environment().remove("PYTHONPATH");
        process = builder.start();
        out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        read(process.getInputStream(), lines::add);
        read(process.getErrorStream(), line -> log.accept("Scripts: " + line));
    }

    private static void read(InputStream stream, java.util.function.Consumer<String> to) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    to.accept(line);
                }
            } catch (IOException ignored) {
                // the process is gone
            }
        }, "Blenmine scripts");
        thread.setDaemon(true);
        thread.start();
    }

    private void send(JsonObject message) {
        if (process == null || !process.isAlive() || !finish(DEAD)) {
            return;
        }
        waiting = true;
        since = System.nanoTime();
        write(message.toString());
    }

    private void write(String line) {
        try {
            out.write(line);
            out.write('\n');
            out.flush();
        } catch (IOException e) {
            failed();
        }
    }

    /** Waits for the end of what Python does, answering its questions. False if it needs more time than that. */
    private boolean finish(long budget) {
        long end = System.nanoTime() + budget;
        while (waiting) {
            String line;
            try {
                line = lines.poll(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            if (line == null) {
                if (process == null || !process.isAlive() || System.nanoTime() - since > DEAD) {
                    failed();
                }
                return !waiting && !dead;
            }
            JsonObject message = JsonParser.parseString(line).getAsJsonObject();
            if (message.has("q")) {
                write(answer(message).toString());
            } else {
                waiting = false;
                done(message);
            }
        }
        return !dead;
    }

    private JsonObject answer(JsonObject question) {
        JsonObject answer = new JsonObject();
        String id = question.get("scene").getAsString();
        SceneEntry entry = entries.apply(id);
        Running running = scenes.get(id);
        try {
            if (question.get("q").getAsString().equals("error")) {
                world.tell("script_error", question.get("object").getAsString(), question.get("text").getAsString());
            } else if (entry != null && running != null) {
                answer.add("value", world.answer(entry, running.motion, question));
            }
        } catch (RuntimeException e) {
            answer.addProperty("error", e.getMessage() == null ? e.toString() : e.getMessage());
        }
        if (!answer.has("value")) {
            answer.add("value", JsonNull.INSTANCE);
        }
        return answer;
    }

    private void done(JsonObject message) {
        result = message;
        if (message.has("motions")) {
            message.getAsJsonObject("motions").entrySet().forEach(moved -> {
                Running running = scenes.get(moved.getKey());
                if (running != null && running.started) {
                    JsonArray items = moved.getValue().getAsJsonArray();
                    running.motion.now(items);
                    world.moved(moved.getKey(), items, false);
                }
            });
        }
    }

    private void failed() {
        waiting = false;
        dead = true;
        log.accept("The scripts of the world have stopped");
        if (process != null) {
            process.destroyForcibly();
            process = null;
        }
        for (String id : new ArrayList<>(scenes.keySet())) {
            world.stopped(id);
            scenes.get(id).started = false;
        }
        world.tell("scripts_stopped");
    }

    // ---------------------------------------------------------------- the end

    private void save() {
        JsonObject ask = new JsonObject();
        ask.addProperty("op", "save");
        result = null;
        send(ask);
        if (!finish(TimeUnit.SECONDS.toNanos(8)) || result == null || !result.has("states")) {
            return;
        }
        result.getAsJsonObject("states").entrySet().forEach(state -> {
            SceneEntry entry = entries.apply(state.getKey());
            if (entry == null) {
                return;
            }
            JsonObject json = new JsonObject();
            json.addProperty("revision", entry.revision());
            json.add("state", state.getValue());
            try {
                Path file = files.apply(state.getKey());
                Files.createDirectories(file.getParent());
                Files.writeString(file, json.toString());
            } catch (IOException e) {
                log.accept("The state of the scripts is not saved: " + e);
            }
        });
    }

    public void close() {
        if (process != null && process.isAlive()) {
            save();
        }
        if (process != null) {
            try {
                out.close(); // it ends when nobody talks to it any more
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (IOException e) {
                process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            process = null;
        }
    }
}
