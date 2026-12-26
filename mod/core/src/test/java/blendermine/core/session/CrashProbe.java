package blendermine.core.session;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * A Blender that crashes, or that is stuck when its Minecraft disappears, must not stay in memory. Seen on a real computer:
 * the graphics driver crashed in Blender, then again in the window that told it, and 4 GB stayed taken until a restart.
 */
public final class CrashProbe {
    private static final String PYTHON = """
            import bpy, ctypes, faulthandler, os, time
            from ctypes import wintypes
            kernel, user = ctypes.WinDLL('kernel32'), ctypes.WinDLL('user32')
            faulthandler.disable()
            keep = []

            def crash_again(code, w, l):
                faulthandler._read_null()  # as a driver that watches the windows, and is broken
                return 0

            def act():
                kind = os.environ['BM_CRASH']
                open(os.environ['BM_CRASH_FILE'] + '.begun', 'w').close()
                if kind == 'thread':
                    kernel.CreateThread(None, 0, ctypes.c_void_p(0x10), None, 0, None)
                elif kind == 'main':
                    faulthandler._read_null()
                elif kind == 'window':
                    hook = ctypes.WINFUNCTYPE(ctypes.c_ssize_t, ctypes.c_int, ctypes.c_size_t, ctypes.c_ssize_t)(crash_again)
                    keep.append(hook)
                    user.SetWindowsHookExW.argtypes = [ctypes.c_int, ctypes.c_void_p, wintypes.HINSTANCE, wintypes.DWORD]
                    if not user.SetWindowsHookExW(5, hook, None, kernel.GetCurrentThreadId()):
                        print('NO HOOK')
                    faulthandler._read_null()
                elif kind == 'stuck':
                    kernel.Sleep(0xFFFFFFFF)
                elif kind == 'busy':
                    end = time.time() + 100
                    while time.time() < end:
                        sum(range(10000))
                    open(os.environ['BM_CRASH_FILE'], 'w').close()

            bpy.app.timers.register(act, first_interval=2.0)
            """;

    private static Path root, out;
    private static int failures;

    private record Case(String kind, Process minecraft, BlenderSession session, Path file) {}

    public static void main(String[] args) throws Exception {
        root = Path.of(System.getProperty("blendermine.root"));
        out = root.resolve("mod/core/build/probe");
        Files.createDirectories(out);
        for (String kind : List.of("main", "thread", "window")) { // the window of a crash only opens in the last one
            Case one = start(kind);
            check(kind + ": it began", begun(one));
            long since = System.nanoTime();
            check(kind + ": a Blender that crashes leaves", one.session.join(45_000));
            System.out.printf("   %.1f s, exit code %d%n", (System.nanoTime() - since) / 1e9, one.session.exitCode());
            check(kind + ": it is no normal end", one.session.exitCode() != 0);
            end(one);
        }
        Case stuck = start("stuck"), busy = start("busy");
        check("stuck: it began", begun(stuck));
        check("busy: it began", begun(busy));
        long since = System.nanoTime();
        stuck.minecraft.destroyForcibly();
        busy.minecraft.destroyForcibly();
        check("busy: not ended while it works", !busy.session.join(85_000));
        check("stuck: Blender leaves after its Minecraft", stuck.session.join(60_000));
        System.out.printf("   %.1f s, exit code %d%n", (System.nanoTime() - since) / 1e9, stuck.session.exitCode());
        check("busy: Blender leaves once it is done", busy.session.join(120_000));
        System.out.printf("   %.1f s, exit code %d%n", (System.nanoTime() - since) / 1e9, busy.session.exitCode());
        check("busy: its work is done", Files.exists(busy.file));
        end(stuck);
        end(busy);
        System.out.println(failures == 0 ? "CRASH PROBE PASSED" : "CRASH PROBE FAILED: " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static Case start(String kind) throws Exception {
        Path script = out.resolve("crash.py"), file = out.resolve("crash_" + kind + ".txt");
        Files.writeString(script, PYTHON);
        Files.deleteIfExists(file);
        Files.deleteIfExists(Path.of(file + ".begun"));
        Process minecraft = new ProcessBuilder("ping", "-n", "600", "127.0.0.1").redirectOutput(ProcessBuilder.Redirect.DISCARD).start(); // it only has to be there
        BlenderSession session = BlenderSession.start(new BlenderSession.Options(root.resolve("runtime/blendermine-blender.exe"), out.resolve("crash-" + kind + "-" + System.currentTimeMillis()),
                out.resolve("crash_" + kind + ".log"), 800, 600, 96, List.of("--factory-startup", "--python", script.toString()),
                Map.of("BM_CRASH", kind, "BM_CRASH_FILE", file.toString())), minecraft.pid(), kind.equals("window"));
        return new Case(kind, minecraft, session, file);
    }

    private static boolean begun(Case one) throws InterruptedException {
        for (int i = 0; i < 600 && !Files.exists(Path.of(one.file + ".begun")); i++) {
            Thread.sleep(100);
        }
        return Files.exists(Path.of(one.file + ".begun"));
    }

    private static void end(Case one) {
        one.minecraft.destroyForcibly();
        one.session.kill();
        one.session.join(5000);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "ok      " : "FAILED  ") + what);
        failures += ok ? 0 : 1;
    }
}
