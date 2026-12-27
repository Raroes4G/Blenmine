package blendermine.core.client;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * What this computer can bear. Many have 8 GB of memory, or 12, and a graphics card without any of its own, which takes it from the same place: Minecraft,
 * Blender and the images of a scene fill it, the graphics driver stops answering, Windows restarts it, and both programs die.
 * There, images are drawn smaller and EEVEE gets less room for its shadows. What is saved keeps its quality.
 */
public final class Machine {
    public enum Choice {AUTO, ON, OFF}

    /** 8 GB, or 12. Windows gives such a graphics card half of the memory at most; past that, the driver of AMD keeps everything twice, and
     * hangs. A large scene in Blender and in the world takes 5 GB without light mode, 3 with it. */
    private static final long LITTLE = 13L << 30;
    /** The largest side of an image in the world, and the room of all those of a scene. */
    public static final int LIGHT_SIDE = 1024;
    public static final long LIGHT_BYTES = 192L << 20;

    private static volatile Choice choice;

    private Machine() {}

    /** In bytes, or 0 if it is not known. */
    public static long memory() {
        return ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean system ? system.getTotalMemorySize() : 0;
    }

    private static Path file() {
        return Path.of(System.getProperty("user.home"), ".blendermine", "light.txt");
    }

    public static Choice choice() {
        if (choice == null) {
            try {
                String said = System.getProperty("blendermine.light"); // for the tests
                choice = Choice.valueOf((said != null ? said : Files.readString(file())).strip().toUpperCase(Locale.ROOT));
            } catch (IOException | IllegalArgumentException e) {
                choice = Choice.AUTO;
            }
        }
        return choice;
    }

    /** Minecraft keeps for itself all the memory it ever used, up to what its launcher allows (4 GB, often), even empty. While Blender is
     * there, what is empty goes back to Windows. */
    static void share(boolean now) {
        if (!light()) {
            return;
        }
        limits(now ? "10" : "40", now ? "25" : "70");
        if (now) {
            Thread thread = new Thread(() -> {
                try {
                    for (int seconds : new int[] {0, 20, 60}) { // then once the scene is there, and once everything is
                        Thread.sleep(seconds * 1000L);
                        if (!sharing) {
                            return;
                        }
                        System.gc();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "Blenmine memory");
            thread.setDaemon(true);
            thread.start();
        }
    }

    private static volatile boolean sharing;

    private static void limits(String low, String high) {
        sharing = low.equals("10");
        try {
            var vm = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
            vm.setVMOption(sharing ? "MinHeapFreeRatio" : "MaxHeapFreeRatio", sharing ? low : high); // the lower one never above the other
            vm.setVMOption(sharing ? "MaxHeapFreeRatio" : "MinHeapFreeRatio", sharing ? high : low);
        } catch (RuntimeException e) {
            // another virtual machine, or another collector: it keeps its habits
        }
    }

    /** Kept for all the worlds of this computer. Blender follows the next time it opens. */
    public static void choose(Choice now) throws IOException {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), now.name().toLowerCase(Locale.ROOT));
        choice = now;
    }

    public static boolean light() {
        long memory = memory();
        return switch (choice()) {
            case ON -> true;
            case OFF -> false;
            case AUTO -> memory > 0 && memory < LITTLE;
        };
    }
}
