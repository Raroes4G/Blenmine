package blendermine.core.client;

import com.google.gson.JsonObject;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.IntConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Writes the Blender of a complete jar on the disk. Not in the jar for CurseForge (see {@link Edition}). */
final class Unpacker {
    private Unpacker() {}

    static void write(Path target, String id, long size, IntConsumer written) throws IOException {
        Files.createDirectories(target);
        long free = Files.getFileStore(target).getUsableSpace();
        if (free < size + (200L << 20)) {
            throw new IOException((size + (200L << 20) >> 20) + " MB, " + (free >> 20) + " MB free");
        }
        byte[] buffer = new byte[1 << 18];
        try (InputStream in = Bundle.class.getResourceAsStream(Bundle.ROOT + "blender.zip")) {
            if (in == null) {
                throw new IOException("blender.zip");
            }
            ZipInputStream zip = new ZipInputStream(new BufferedInputStream(in, 1 << 18), StandardCharsets.UTF_8);
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                Path file = target.resolve(entry.getName()).normalize();
                if (!file.startsWith(target)) {
                    throw new IOException("a file out of its place: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(file);
                    continue;
                }
                Files.createDirectories(file.getParent());
                try (OutputStream out = Files.newOutputStream(file)) {
                    for (int n = zip.read(buffer); n > 0; n = zip.read(buffer)) {
                        out.write(buffer, 0, n);
                        written.accept(n);
                    }
                }
            }
        }
        JsonObject done = new JsonObject();
        done.addProperty("id", id);
        Files.writeString(target.resolve(Bundle.DONE), done.toString());
    }
}
