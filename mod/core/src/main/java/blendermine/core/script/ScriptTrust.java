package blendermine.core.script;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

/**
 * The scripts that may run on this computer. A script can do anything that a program can, and a world may come from
 * anyone: only what its player typed here, or allowed, runs. Kept out of the worlds, by content.
 */
public final class ScriptTrust {
    private static Set<String> known;

    private ScriptTrust() {}

    private static Path file() {
        return Path.of(System.getProperty("user.home"), ".blendermine", "trusted-scripts.txt");
    }

    private static Set<String> known() {
        if (known == null) {
            known = new HashSet<>();
            try {
                if (Files.exists(file())) {
                    known.addAll(Files.readAllLines(file()));
                }
            } catch (IOException ignored) {
                // nothing is trusted, then
            }
        }
        return known;
    }

    public static String digest(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static synchronized boolean trusts(Collection<String> codes) {
        return codes.stream().allMatch(code -> known().contains(digest(code)) || installed.contains(digest(code)));
    }

    /** Of the mods that are installed: who installs a mod lets it run. Not written anywhere. */
    private static final Set<String> installed = new HashSet<>();

    public static synchronized void installed(Collection<String> codes) {
        codes.forEach(code -> installed.add(digest(code)));
    }

    /** @param digests see {@link #digest} */
    public static synchronized void trust(Collection<String> digests) throws IOException {
        StringBuilder added = new StringBuilder();
        for (String digest : digests) {
            if (digest.matches("[0-9a-f]{64}") && known().add(digest)) {
                added.append(digest).append('\n');
            }
        }
        if (added.length() > 0) {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), added, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
