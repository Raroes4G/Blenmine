package blendermine.core.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** A video made of pictures, by a Blender without a window (see {@code blendermine_film.py}). */
public final class Film {
    private Film() {}

    public static void make(Installation installation, Path pictures, int fps, Path video, Path log) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(installation.executable().toString(), "--background", "--factory-startup", "--python-exit-code", "3", "--python",
                installation.startScript().resolveSibling("blendermine_film.py").toString(), "--", pictures.toAbsolutePath().toString(), String.valueOf(fps), video.toAbsolutePath().toString());
        builder.directory(installation.executable().getParent().toFile());
        builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "PYTHONHOME", "PYTHONPATH"));
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        Process process = builder.start();
        try {
            if (!process.waitFor(60, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new IOException("Blender takes too long");
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        if (process.exitValue() != 0 || !Files.exists(video)) {
            throw new IOException("Blender: code " + process.exitValue() + ", see " + log);
        }
    }
}
