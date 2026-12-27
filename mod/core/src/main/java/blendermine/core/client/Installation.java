package blendermine.core.client;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Where the Blender of Blenmine is. An ordinary jar does not contain it: {@code build_blender.ps1} writes its location in the
 * user's folder. A complete one does (see {@link Bundle}).
 */
public record Installation(Path executable, Path startScript) {
    private static final String EXECUTABLE = "blendermine-blender.exe";
    private static final String[] BRIDGE = {"start.py", "blendermine_scripts.py", "blendermine_share.py", "blendermine_library.py", "blendermine_film.py", "blendermine_bridge/__init__.py", "blendermine_bridge/bake.py", "blendermine_bridge/engine.py", "blendermine_bridge/displace.py", "blendermine_bridge/portals.py", "blendermine_bridge/worldgen.py", "blendermine_bridge/ground.py", "blendermine_bridge/tight.py", "blendermine_bridge/wreck.py", "blendermine_bridge/extract.py", "blendermine_bridge/films.py", "blendermine_bridge/logic.py",
            "blendermine_bridge/extras.py", "blendermine_bridge/ambiance.py", "blendermine_bridge/gameplay.py", "blendermine_bridge/rigs.py", "blendermine_bridge/ropes.py", "blendermine_bridge/vehicles.py", "blendermine_bridge/combat.py", "blendermine_bridge/cloth.py", "blendermine_bridge/tune.py", "blendermine_bridge/volumes.py", "blendermine_bridge/nature.py", "blendermine_bridge/library.py",
            "blendermine_bridge/game.py", "blendermine_bridge/link.py", "blendermine_bridge/light.py", "blendermine_bridge/looks.py", "blendermine_bridge/mctextures.py", "blendermine_bridge/native.py", "blendermine_bridge/photo.py", "blendermine_bridge/physics.py", "blendermine_bridge/project.py",
            "blendermine_bridge/scripts.py", "blendermine_bridge/sync.py", "blendermine_bridge/takes.py", "blendermine_bridge/terrain.py", "blendermine_bridge/textures.py", "blendermine_bridge/together.py", "blendermine_bridge/ui.py", "blendermine_bridge/views.py", "blendermine_bridge/water.py", "blendermine_bridge/world.py", "blendermine_bridge/zones.py"};

    /** The file that tells where the runtime is, one line. */
    public static Path pointer() {
        return Path.of(System.getProperty("user.home"), ".blendermine", "runtime.txt");
    }

    /** Where the Blenders of the user are, a folder for each. */
    public static Path runtimes() {
        String home = System.getProperty("blendermine.runtimes"); // for the tests
        return (home != null ? Path.of(home) : Path.of(System.getProperty("user.home"), ".blendermine", "runtimes")).toAbsolutePath().normalize();
    }

    /** Those that the player unpacked there, as they are in the archive or in a folder with its name: the one of this jar, then the last. */
    private static List<Path> unpacked() {
        if (!Files.isDirectory(runtimes())) {
            return List.of();
        }
        try (var files = Files.find(runtimes(), 3, (file, what) -> file.getFileName().toString().equals(Bundle.DONE))) { // its last file: all is there
            return files.map(Path::getParent).filter(place -> Files.isRegularFile(place.resolve(EXECUTABLE)))
                    .sorted(Comparator.comparing((Path place) -> !place.getFileName().toString().equals(Edition.id())).thenComparing(place -> -place.toFile().lastModified())).toList();
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /** The places looked at, best first. */
    public static List<Path> candidates(Path gameDirectory) {
        List<Path> places = new ArrayList<>();
        if (System.getProperty("blendermine.runtime") != null) { // for the tests: there, and nowhere else
            return List.of(Path.of(System.getProperty("blendermine.runtime")));
        }
        if (System.getProperty("blendermine.home") != null) {
            places.add(Path.of(System.getProperty("blendermine.home"), "runtime"));
        }
        if (System.getenv("BLENDERMINE_RUNTIME") != null) {
            places.add(Path.of(System.getenv("BLENDERMINE_RUNTIME")));
        }
        places.add(gameDirectory.resolve("blendermine").resolve("runtime"));
        if (Bundle.ready()) {
            places.add(Bundle.folder());
        }
        try {
            if (Files.exists(pointer()) && System.getProperty("blendermine.runtimes") == null) {
                places.add(Path.of(Files.readString(pointer()).strip().replace("﻿", "")));
            }
        } catch (IOException | RuntimeException ignored) {
            // an unreadable pointer points nowhere
        }
        if (Edition.bare()) {
            places.addAll(unpacked());
        }
        return places;
    }

    /** There is a Blender here, or one in the mod. */
    public static boolean present(Path gameDirectory) {
        return Bundle.available() || candidates(gameDirectory).stream().anyMatch(place -> Files.isRegularFile(place.resolve(EXECUTABLE)));
    }

    /** The folder of the Blender that is used, or null if this computer has none yet. */
    public static Path place(Path gameDirectory) {
        return candidates(gameDirectory).stream().filter(place -> Files.isRegularFile(place.resolve(EXECUTABLE))).findFirst()
                .map(place -> place.toAbsolutePath().normalize()).orElse(null);
    }

    /**
     * What the player unpacks is there, down to the last file. Some programs do not write the files in the order of the archive, so the last
     * one alone does not tell; this looks at all of them, and is only for the moment when they arrive.
     */
    public static boolean arrived(Path gameDirectory) {
        Path place = place(gameDirectory);
        if (place == null || !place.getFileName().toString().equals(Edition.id())) {
            return place != null;
        }
        try (var files = Files.walk(place)) {
            return files.map(Path::toFile).filter(File::isFile).mapToLong(File::length).sum() >= Edition.bytes();
        } catch (IOException | RuntimeException e) {
            return false; // it moves: not yet
        }
    }

    /** Finds the runtime and unpacks the bridge for it, or returns null if this computer has none. */
    public static Installation find(Path gameDirectory) throws IOException {
        for (Path place : candidates(gameDirectory)) {
            Path executable = place.resolve(EXECUTABLE);
            if (Files.isRegularFile(executable)) {
                return new Installation(executable.toAbsolutePath().normalize(), unpack(gameDirectory.resolve("blendermine").resolve("bridge")));
            }
        }
        return null;
    }

    /** The Python that comes with Blender, for the scripts of the worlds; or null. */
    public static Path python(Path gameDirectory) {
        for (Path place : candidates(gameDirectory)) {
            if (Files.isDirectory(place)) {
                try (var versions = Files.list(place)) {
                    Path found = versions.map(version -> version.resolve("python/bin/python.exe")).filter(Files::isRegularFile).findFirst().orElse(null);
                    if (found != null) {
                        return found.toAbsolutePath().normalize();
                    }
                } catch (IOException ignored) {
                    // the next place, then
                }
            }
        }
        return null;
    }

    /** The program that runs them. */
    public static Path scriptRunner(Path gameDirectory) throws IOException {
        return unpack(gameDirectory.resolve("blendermine").resolve("bridge")).resolveSibling("blendermine_scripts.py");
    }

    private static Path unpack(Path folder) throws IOException {
        for (String name : BRIDGE) {
            Path target = folder.resolve(name);
            Files.createDirectories(target.getParent());
            try (InputStream in = Installation.class.getResourceAsStream("/blendermine/bridge/" + name)) {
                if (in == null) {
                    throw new IOException("The bridge is missing from the mod: " + name);
                }
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return folder.resolve("start.py").toAbsolutePath().normalize();
    }
}
