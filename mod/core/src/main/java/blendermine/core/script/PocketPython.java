package blendermine.core.script;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** The Python that runs the scripts of a creation where there is no Blender (see {@code PythonBox}): where it fits, and the one of the system. */
public final class PocketPython {
    private PocketPython() {}

    /** It runs on this computer. */
    public static boolean fits() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows") && (arch.contains("amd64") || arch.contains("x86_64"));
    }

    private static List<String> system;

    /** The Python of this computer, if it has one that is recent enough: how to call it; or null. */
    public static synchronized List<String> system() {
        if (system == null) {
            system = List.of();
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
            for (List<String> command : windows ? List.of(List.of("py", "-3"), List.of("python")) : List.of(List.of("python3"), List.of("/usr/bin/python3"), List.of("/opt/homebrew/bin/python3"))) {
                try {
                    List<String> asked = new java.util.ArrayList<>(command);
                    asked.addAll(List.of("-c", "import sys; print(sys.version_info >= (3, 9))"));
                    Process process = new ProcessBuilder(asked).redirectErrorStream(true).start();
                    process.getOutputStream().close();
                    if (!process.waitFor(5, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        continue;
                    }
                    try (InputStream in = process.getInputStream()) {
                        if (process.exitValue() == 0 && new String(in.readAllBytes(), StandardCharsets.UTF_8).strip().equals("True")) {
                            system = command;
                            break;
                        }
                    }
                } catch (IOException e) {
                    // not that one
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return system.isEmpty() ? null : system;
    }
}
