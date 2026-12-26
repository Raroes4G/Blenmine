package blendermine.core.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * The Blender that a complete jar carries (gradle task {@code completeJar}): unpacked once, in the folder of the user, so that all
 * the profiles of Minecraft share it, and never before someone said yes (the window of the game, or {@code /blenmine install}).
 * An ordinary jar has none, and looks for one elsewhere.
 */
public final class Bundle {
    static final String ROOT = "/blendermine/runtime/";
    /** Written last: without it, the folder is not whole. */
    static final String DONE = "blendermine-runtime.json";

    /** @param size of all the files, in bytes */
    private record Index(String id, long size) {}

    private static Index index;
    private static boolean read;
    private static volatile Thread worker;
    private static volatile long written;
    private static volatile String failure = "";

    private Bundle() {}

    private static synchronized Index index() {
        if (!read) {
            read = true;
            try (InputStream in = Bundle.class.getResourceAsStream(ROOT + "index.json")) {
                if (in != null && System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
                    JsonObject json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                    String id = json.get("id").getAsString();
                    index = id.matches("[A-Za-z0-9._-]{1,64}") && !id.startsWith(".") ? new Index(id, json.get("size").getAsLong()) : null;
                }
            } catch (IOException | RuntimeException e) {
                failure = String.valueOf(e.getMessage());
            }
        }
        return index;
    }

    /** This jar has a Blender for this computer. */
    public static boolean available() {
        return index() != null;
    }

    /** What it takes on the disk once unpacked, in MB. */
    public static long megabytes() {
        return index() == null ? 0 : index.size + (1 << 20) - 1 >> 20;
    }

    /** Where it goes. */
    public static Path folder() {
        return Installation.runtimes().resolve(index().id);
    }

    /** It could be installed: it is in the jar, neither unpacked nor on its way. */
    public static boolean waits() {
        return available() && !busy() && !ready();
    }

    public static boolean ready() {
        return available() && Files.isRegularFile(folder().resolve(DONE));
    }

    public static boolean busy() {
        return worker != null;
    }

    /** From 0 to 1. */
    public static float progress() {
        return index() == null ? 0 : Math.clamp((float) ((double) written / Math.max(1, index.size)), 0, 1);
    }

    /** Why the last try did not work, or "". */
    public static String failure() {
        return failure;
    }

    /**
     * Begins to unpack it, if it is not there yet. Only after a yes.
     *
     * @param done from another thread, once it is over, well or not (see {@link #ready} and {@link #failure})
     */
    public static synchronized void unpack(Runnable done) {
        if (!available() || worker != null || ready()) {
            return;
        }
        failure = "";
        written = 0;
        Thread thread = new Thread(() -> {
            try {
                Unpacker.write(folder(), index.id, index.size, n -> written += n);
            } catch (IOException | RuntimeException e) {
                failure = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                worker = null;
            }
            done.run();
        }, "Blenmine unpacking Blender");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }
}
