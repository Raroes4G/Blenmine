package blendermine.core.client;

import blendermine.core.scene.SceneModel;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * A scene in one file, to give to someone: {@code .blendermine}, a zip with {@code info.json}, {@code scene.blend}
 * (textures, sounds and scripts inside), {@code display.bmd} and, in {@code files/}, what a .blend cannot hold (films,
 * volumes, caches). Knows nothing of Minecraft.
 */
public final class Parcel {
    public static final String EXTENSION = ".blendermine";
    private static final int FORMAT = 1, MAX_FILES = 5000;
    private static final long MAX_SIZE = 4L << 30;

    private Parcel() {}

    /** @param missing files the scene uses that were not found */
    public record Packed(Path file, List<String> missing) {}

    /** @param folder with scene.blend, display.bmd and files/ */
    public record Unpacked(String name, Path folder) {}

    /** The file comes from a newer Blenmine. */
    public static final class Newer extends IOException {
        Newer() {
            super("made by a newer version");
        }
    }

    /**
     * Another Blender, without a window, gathers what the project uses; the one in use is left alone. Takes a few seconds.
     *
     * @param work a folder for what is made on the way, deleted at the end
     */
    public static Packed pack(Installation installation, Path work, Path shared, String name, Path blend, byte[] display, Path log) throws IOException {
        delete(work);
        Files.createDirectories(work);
        try {
            ProcessBuilder builder = new ProcessBuilder(installation.executable().toString(), "--background", "--factory-startup", "--disable-autoexec",
                    blend.toAbsolutePath().toString(), "--python-exit-code", "3", "--python",
                    installation.startScript().resolveSibling("blendermine_share.py").toString(), "--", work.toAbsolutePath().toString());
            builder.directory(installation.executable().getParent().toFile());
            builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "PYTHONHOME", "PYTHONPATH"));
            builder.redirectErrorStream(true).redirectOutput(log.toFile());
            Process process = builder.start();
            try {
                if (!process.waitFor(10, TimeUnit.MINUTES)) {
                    process.destroyForcibly();
                    throw new IOException("Blender takes too long");
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            Path report = work.resolve("report.json");
            if (process.exitValue() != 0 || !Files.exists(report)) {
                throw new IOException("Blender: code " + process.exitValue() + ", see " + log);
            }
            List<String> missing = new ArrayList<>();
            JsonObject found = JsonParser.parseString(Files.readString(report)).getAsJsonObject();
            found.getAsJsonArray("missing").forEach(one -> missing.add(one.getAsString()));
            Files.write(work.resolve("display.bmd"), display);
            JsonObject info = new JsonObject();
            info.addProperty("format", FORMAT);
            info.addProperty("name", name);
            info.add("blender", found.get("blender"));
            Files.writeString(work.resolve("info.json"), info.toString());
            Files.delete(report);

            Files.createDirectories(shared);
            Path target = shared.resolve(fileName(name) + EXTENSION);
            for (int i = 2; Files.exists(target); i++) {
                target = shared.resolve(fileName(name) + " (" + i + ")" + EXTENSION);
            }
            Path part = target.resolveSibling(target.getFileName() + ".part");
            try (OutputStream out = Files.newOutputStream(part); ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8); var files = Files.walk(work)) {
                for (Path file : files.filter(Files::isRegularFile).filter(f -> !f.toString().endsWith(".blend1")).sorted().toList()) {
                    String path = work.relativize(file).toString().replace('\\', '/');
                    zip.setLevel(path.endsWith(".json") ? 6 : 1); // the rest is compressed already
                    zip.putNextEntry(new ZipEntry(path));
                    Files.copy(file, zip);
                    zip.closeEntry();
                }
            }
            Files.move(part, target);
            return new Packed(target, missing);
        } finally {
            delete(work);
        }
    }

    /** Takes such a file apart in a new folder. It may come from anyone: only what is expected, where it is expected. */
    public static Unpacked unpack(Path file, Path folder) throws IOException {
        delete(folder);
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry head = zip.getEntry("info.json");
            if (head == null || zip.getEntry("scene.blend") == null || zip.getEntry("display.bmd") == null || zip.size() > MAX_FILES) {
                throw new IOException("not a shared scene");
            }
            JsonObject info;
            try (InputStream in = zip.getInputStream(head)) {
                info = JsonParser.parseString(new String(in.readNBytes(1 << 16), StandardCharsets.UTF_8)).getAsJsonObject();
                if (info.get("format").getAsInt() > FORMAT) {
                    throw new Newer();
                }
            }
            long left = MAX_SIZE;
            for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                boolean known = name.equals("scene.blend") || name.equals("display.bmd") || name.matches("files/[^/\\\\:*?\"<>|\\p{Cntrl}]{1,200}");
                if (!known || name.matches(".*[. ]")) {
                    continue;
                }
                Path target = folder.resolve(name).normalize();
                if (!target.startsWith(folder.normalize())) {
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (InputStream in = zip.getInputStream(entry); OutputStream out = Files.newOutputStream(target)) {
                    byte[] buffer = new byte[1 << 16];
                    for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                        if ((left -= n) < 0) {
                            throw new IOException("too large");
                        }
                        out.write(buffer, 0, n);
                    }
                }
            }
            SceneModel.read(new ByteArrayInputStream(Files.readAllBytes(folder.resolve("display.bmd")))); // it can be shown
            return new Unpacked(info.has("name") ? info.get("name").getAsString() : "", folder);
        } catch (IOException e) {
            delete(folder);
            throw e;
        } catch (RuntimeException e) {
            delete(folder);
            throw new IOException("damaged", e);
        }
    }

    private static String fileName(String name) {
        String safe = name.replaceAll("[^\\p{L}\\p{N} ()_-]", "_").strip();
        return safe.isEmpty() ? "scene" : safe;
    }

    public static void delete(Path folder) throws IOException {
        if (Files.isDirectory(folder)) {
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }
}
