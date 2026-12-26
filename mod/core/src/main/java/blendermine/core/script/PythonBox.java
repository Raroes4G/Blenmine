package blendermine.core.script;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * The Python of a mod exported with scripts: the interpreter that came with Blender, with its own library and nothing else (no numpy, no
 * window, no test), a few megabytes. It is Python itself, so the scripts do there what they did here. For Windows; elsewhere, the Python
 * of the system does it.
 * Not in the jar for CurseForge (see {@code Edition}).
 */
public final class PythonBox {
    /** Of its library, what no script of a world needs. */
    private static final Set<String> WITHOUT = Set.of("site-packages", "__pycache__", "ensurepip", "venv", "unittest", "pydoc_data", "curses", "_pyrepl", "sqlite3", "dbm", "wsgiref",
            "xmlrpc", "multiprocessing", "__phello__", "idlelib", "tkinter", "test", "turtledemo", "lib2to3");
    private static final List<String> MODULES = List.of("_ctypes.pyd", "libffi-8.dll", "unicodedata.pyd", "select.pyd", "_socket.pyd", "_queue.pyd", "_decimal.pyd", "_bz2.pyd", "_lzma.pyd",
            "pyexpat.pyd", "_uuid.pyd", "_zoneinfo.pyd", "_asyncio.pyd", "_overlapped.pyd");

    private PythonBox() {}

    /** @param python the {@code python.exe} of a runtime of Blender */
    public static byte[] pack(Path python) throws IOException {
        Path bin = python.getParent(), home = bin.getParent(), runtime = home.getParent().getParent();
        String version;
        try (var files = Files.list(bin)) {
            version = files.map(file -> file.getFileName().toString()).filter(name -> name.matches("python3\\d+\\.dll")).findFirst().orElseThrow(() -> new IOException("no Python there"));
        }
        version = version.substring(0, version.length() - 4);
        ByteArrayOutputStream library = new ByteArrayOutputStream(6 << 20), all = new ByteArrayOutputStream(16 << 20);
        Path lib = home.resolve("lib");
        try (ZipOutputStream zip = new ZipOutputStream(library); var files = Files.walk(lib)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                Path inside = lib.relativize(file);
                boolean wanted = file.toString().endsWith(".py");
                for (Path part : inside) {
                    wanted &= !WITHOUT.contains(part.toString());
                }
                if (wanted) {
                    put(zip, inside.toString().replace('\\', '/'), Files.readAllBytes(file));
                }
            }
        }
        try (ZipOutputStream zip = new ZipOutputStream(all)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            put(zip, "python.exe", Files.readAllBytes(python));
            for (String name : List.of(version + ".dll", "python3.dll")) {
                put(zip, name, Files.readAllBytes(bin.resolve(name)));
            }
            for (String name : List.of("vcruntime140.dll", "vcruntime140_1.dll")) {
                Path file = runtime.resolve("blender.crt").resolve(name);
                if (Files.isRegularFile(file)) {
                    put(zip, name, Files.readAllBytes(file));
                }
            }
            for (String name : MODULES) {
                Path file = home.resolve("DLLs").resolve(name);
                if (Files.isRegularFile(file)) {
                    put(zip, name, Files.readAllBytes(file));
                }
            }
            put(zip, version + ".zip", library.toByteArray());
            // where it looks for modules: here, and nowhere else on the computer
            put(zip, version + "._pth", (version + ".zip\n.\n").getBytes(StandardCharsets.UTF_8));
            Path license = runtime.resolve("license").resolve("spdx").resolve("Python-2.0.txt");
            put(zip, "LICENSE-Python.txt", Files.isRegularFile(license) ? Files.readAllBytes(license)
                    : "Python is distributed under the Python Software Foundation License: https://docs.python.org/3/license.html\n".getBytes(StandardCharsets.UTF_8));
        }
        return all.toByteArray();
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    /** Unpacks it once, and gives its interpreter. */
    public static synchronized Path unpack(byte[] zip) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(zip);
        Path target = blendermine.core.client.Installation.runtimes().resolve("python-" + Long.toHexString(crc.getValue()) + "-" + zip.length);
        if (Files.isRegularFile(target.resolve("python.exe"))) {
            return target.resolve("python.exe");
        }
        Files.createDirectories(target.getParent());
        Path part = Files.createTempDirectory(target.getParent(), "python-part");
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(new ByteArrayInputStream(zip)), StandardCharsets.UTF_8)) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                Path file = part.resolve(entry.getName()).normalize();
                if (!file.startsWith(part)) {
                    throw new IOException("a file out of its place: " + entry.getName());
                }
                Files.createDirectories(file.getParent());
                Files.copy(in, file);
            }
        }
        try {
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException | FileAlreadyExistsException e) {
            if (!Files.isDirectory(target)) {
                Files.move(part, target);
            }
        }
        return target.resolve("python.exe");
    }
}
