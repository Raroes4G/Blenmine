package blendermine.core.client;

import blendermine.core.script.PocketPython;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * The jar for CurseForge (gradle task {@code curseforgeJar}) holds no program and makes none, as its rules ask: neither Blender, nor the
 * Python of the creations, nor the export as a mod. What does these things ({@link Unpacker}, {@code PythonBox}, {@code ModExport}) is
 * not even in it. The player downloads the Blender of Blenmine and unpacks it, and the mod looks for it.
 */
public final class Edition {
    /** @param page where to download it, or "" as long as it has no address */
    private record Bare(String id, String file, long megabytes, String page) {}

    private static final Bare BARE = read();

    private Edition() {}

    private static Bare read() {
        try (InputStream in = Edition.class.getResourceAsStream("/blendermine/edition.json")) {
            if (in == null) {
                return null;
            }
            JsonObject json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            String page = json.get("page").getAsString();
            return new Bare(json.get("blender").getAsString(), json.get("file").getAsString(), json.get("megabytes").getAsLong(), page.startsWith("https://") ? page : "");
        } catch (IOException | RuntimeException e) {
            return new Bare("", "", 0, ""); // the file is there: it is this edition
        }
    }

    /** This jar neither holds nor makes programs. */
    public static boolean bare() {
        return BARE != null;
    }

    /** The player can be told to install Blender: it is this edition, on a computer where that Blender runs. */
    public static boolean asks() {
        return bare() && PocketPython.fits();
    }

    /** The Blender this jar was made with. */
    static String id() {
        return BARE == null ? "" : BARE.id;
    }

    /** What to download. */
    public static String file() {
        return BARE == null ? "" : BARE.file;
    }

    public static long megabytes() {
        return BARE == null ? 0 : BARE.megabytes;
    }

    public static String page() {
        return BARE == null ? "" : BARE.page;
    }
}
