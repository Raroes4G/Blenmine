package blendermine.core.session;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A running Blender whose display is Minecraft: starts the process, gives it input, reads what it shows.
 * Everything here belongs to one thread (the render thread of Minecraft).
 */
public final class BlenderSession {
    /**
     * @param directory an empty folder for the shared files, deleted with the session
     * @param arguments passed to Blender after the platform ones (a .blend to open, --python...)
     */
    public record Options(Path executable, Path directory, Path log, int width, int height, int dpi, List<String> arguments,
                          Map<String, String> environment) {}

    private final Path directory;
    private final SharedFile control;
    private final Process process;
    private final Map<Integer, Surface> surfaces = new HashMap<>();
    private DesktopState state = DesktopState.EMPTY;
    private int lastSequence = -1;
    private int head;
    private int width, height, dpi;
    private boolean focused;
    private int viewSequence;

    private BlenderSession(Path directory, SharedFile control, Process process, Options options) {
        this.directory = directory;
        this.control = control;
        this.process = process;
        this.width = options.width;
        this.height = options.height;
        this.dpi = options.dpi;
    }

    public static BlenderSession start(Options options) throws IOException {
        return start(options, ProcessHandle.current().pid(), false);
    }

    /**
     * @param minecraft Blender leaves when this process is gone
     * @param dialog    whether a crash of Blender opens a window: never in the game. When the graphics driver is what crashed,
     *                  that window crashes it again, and Blender stays there for ever with its memory
     */
    static BlenderSession start(Options options, long minecraft, boolean dialog) throws IOException {
        Files.createDirectories(options.directory);
        SharedFile control = SharedFile.create(options.directory.resolve("control.bin"), Protocol.CONTROL_SIZE);
        control.put(Protocol.H_MAGIC, Protocol.MAGIC);
        control.put(Protocol.H_VERSION, Protocol.VERSION);
        control.put(Protocol.H_MINECRAFT_PID, (int) minecraft);
        control.put(Protocol.H_WIDTH, options.width);
        control.put(Protocol.H_HEIGHT, options.height);
        control.put(Protocol.H_DPI, options.dpi);

        List<String> command = new ArrayList<>();
        command.add(options.executable.toString());
        command.add("--gpu-backend");
        command.add("opengl");
        if (!dialog) {
            command.add("--console-crash-handler");
        }
        command.addAll(options.arguments);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(options.executable.getParent().toFile());
        builder.environment().put("BLENDERMINE_SESSION", options.directory.toAbsolutePath().toString());
        builder.environment().put("BLENDERMINE_SHARED", options.directory.toAbsolutePath().toString()); // the same for Python: the first is gone by then
        builder.environment().putAll(options.environment);
        // set for the Java of Minecraft, or for another Python: not for Blender
        builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "PYTHONHOME", "PYTHONPATH"));
        builder.redirectErrorStream(true);
        builder.redirectOutput(options.log.toFile());
        return new BlenderSession(options.directory, control, builder.start(), options);
    }

    public boolean alive() {
        return process.isAlive();
    }

    public int exitCode() {
        return process.isAlive() ? 0 : process.exitValue();
    }

    /** Blender has a window. */
    public boolean ready() {
        return control.acquire(Protocol.H_READY) != 0;
    }

    /** Waits for Blender to leave by itself, then ends it. */
    public boolean join(long milliseconds) {
        try {
            if (process.waitFor(milliseconds, TimeUnit.MILLISECONDS)) {
                return true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    public void kill() {
        process.destroyForcibly();
    }

    // ---------------------------------------------------------------- display

    public DesktopState state() {
        int sequence = control.acquire(Protocol.H_SEQUENCE);
        if (sequence != lastSequence) {
            state = DesktopState.read(control, state);
            lastSequence = sequence;
            surfaces.keySet().removeIf(id -> state.windows().stream().noneMatch(w -> w.id() == id) && (state.game() == null || state.game().id() != id));
        }
        return state;
    }

    /** The surface of a window, or null before its first frame. */
    public Surface surface(DesktopState.Window window) {
        Surface surface = surfaces.get(window.id());
        if (window.generation() == 0) {
            return null;
        }
        if (surface == null || surface.generation != window.generation()) {
            try {
                surface = Surface.open(directory, window.id(), window.generation(), window.capacity());
                surfaces.put(window.id(), surface);
            } catch (IOException e) {
                return null; // replaced meanwhile: the next state tells the new one
            }
        }
        return surface;
    }

    /** The cursor drawn by Blender: RGBA8, top row first. */
    public ByteBuffer cursorPixels() {
        return control.buffer.slice(Protocol.CURSOR_OFFSET, state.cursorImage().width() * state.cursorImage().height() * 4);
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    // ---------------------------------------------------------------- input

    private void push(int type, int a, int b, int c, int d) {
        push(type, a, b, c, d, 0, 0, 0);
    }

    private void push(int type, int a, int b, int c, int d, int e, int f, int g) {
        if (head - control.acquire(Protocol.H_TAIL) >= Protocol.INPUT_CAPACITY) {
            return; // Blender has been busy for thousands of events
        }
        int o = Protocol.INPUT_OFFSET + Integer.remainderUnsigned(head, Protocol.INPUT_CAPACITY) * Protocol.INPUT_SIZE;
        control.put(o, type);
        control.put(o + 4, a);
        control.put(o + 8, b);
        control.put(o + 12, c);
        control.put(o + 16, d);
        control.put(o + 20, e);
        control.put(o + 24, f);
        control.put(o + 28, g);
        head++;
        control.release(Protocol.H_HEAD, head);
    }

    /**
     * A pen: its pressure from 0 to 1, its tilt from -1 to 1 on each side; mode 0 none (a mouse again), 1 pen, 2 eraser.
     * It goes with the next motions and buttons.
     */
    public void pen(float pressure, float tiltX, float tiltY, int mode) {
        push(Protocol.INPUT_PEN, Math.round(Math.clamp(pressure, 0, 1) * 65535), Math.round(Math.clamp(tiltX, -1, 1) * 1000),
                Math.round(Math.clamp(tiltY, -1, 1) * 1000), mode);
    }

    /** A 3D mouse, in Blender's axes, each from -350 to 350. */
    public void ndof(int tx, int ty, int tz, int rx, int ry, int rz) {
        push(Protocol.INPUT_NDOF, tx, ty, tz, rx, ry, rz, 0);
    }

    /** @param button 0 menu, 1 fit, then the numbered ones */
    public void ndofButton(int button, boolean down) {
        push(Protocol.INPUT_NDOF_BUTTON, button, down ? 1 : 0, 0, 0);
    }

    /** Text an input method composed (Chinese, Japanese, Korean...): one character. */
    public void text(int codePoint) {
        push(Protocol.INPUT_TEXT, codePoint, 0, 0, 0);
    }

    public void motion(int x, int y, int epoch) {
        push(Protocol.INPUT_MOTION, x, y, epoch, 0);
    }

    public void delta(int dx, int dy, int epoch) {
        push(Protocol.INPUT_DELTA, dx, dy, epoch, 0);
    }

    public void button(int button, boolean down) {
        push(Protocol.INPUT_BUTTON, button, down ? 1 : 0, 0, 0);
    }

    public void wheel(int horizontal, int vertical) {
        push(Protocol.INPUT_WHEEL, horizontal, vertical, 0, 0);
    }

    /** @param usage USB HID usage of the key, which is its SDL scancode */
    public void key(int usage, boolean down, boolean repeat, int locks) {
        push(Protocol.INPUT_KEY, usage, down ? 1 : 0, repeat ? 1 : 0, locks);
    }

    public void resize(int width, int height, int dpi) {
        if (width != this.width || height != this.height || dpi != this.dpi) {
            this.width = width;
            this.height = height;
            this.dpi = dpi;
            push(Protocol.INPUT_DESKTOP, width, height, dpi, 0);
        }
    }

    public void focus(boolean focused) {
        if (focused != this.focused) {
            this.focused = focused;
            push(Protocol.INPUT_FOCUS, focused ? 1 : 0, 0, 0, 0);
        }
    }

    public void redraw() {
        push(Protocol.INPUT_REDRAW, 0, 0, 0, 0);
    }

    /** The size of the window that shows the world to the player. */
    public void gameSize(int width, int height) {
        push(Protocol.INPUT_GAME, width, height, 0, 0);
    }

    /**
     * What the player sees now, for the window that shows them the world.
     *
     * @param number raised when the rest changes; the frames tell which one they show
     * @param matrix from the scene to the eyes, row by row
     * @param frame  how far the animation of the scene is, in baked frames, or -1 to leave Blender's timeline alone
     */
    public void view(int number, float[] matrix, float lens, float near, float far, float frame) {
        int o = Protocol.VIEW_OFFSET;
        control.release(o, ++viewSequence);
        control.put(o + 4, number);
        for (int i = 0; i < 16; i++) {
            control.buffer.putFloat(o + 16 + i * 4, matrix[i]);
        }
        control.buffer.putFloat(o + 80, lens);
        control.buffer.putFloat(o + 84, near);
        control.buffer.putFloat(o + 88, far);
        control.buffer.putFloat(o + 92, frame);
        control.release(o, ++viewSequence);
    }

    /** Deletes the shared files. Windows keeps those still mapped: {@link #cleanLeftovers} gets them next time. */
    public void dispose() {
        surfaces.clear();
        deleteFolder(directory);
    }

    public static void cleanLeftovers(Path parent) {
        if (Files.isDirectory(parent)) {
            try (DirectoryStream<Path> sessions = Files.newDirectoryStream(parent, "session-*")) {
                sessions.forEach(BlenderSession::deleteFolder);
            } catch (IOException ignored) {
                // only temporary files
            }
        }
    }

    private static void deleteFolder(Path folder) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(folder);
        } catch (IOException ignored) {
            // in use: another Minecraft, or still mapped
        }
    }
}
