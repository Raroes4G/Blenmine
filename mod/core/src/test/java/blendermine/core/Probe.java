package blendermine.core;

import blendermine.core.link.LinkServer;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.session.BlenderSession;
import blendermine.core.session.DesktopState;
import blendermine.core.session.Protocol;
import blendermine.core.session.Surface;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * The whole Blender side without Minecraft: starts the real Blender on this display, drives it with real
 * mouse and keyboard events, checks what comes back. Screenshots in core/build/probe.
 */
public final class Probe {
    static final int W = 1280, H = 720;
    // SDL scancodes: physical keys. COMMA is where a French keyboard has it (the key M of a QWERTY one)
    static final int G = 10, X = 27, TAB = 43, LCTRL = 224, COMMA = "fr".equals(System.getProperty("user.language")) ? 16 : 54;

    static BlenderSession session;
    static LinkServer link;
    static final SceneModel scene = new SceneModel();
    static final List<Message> events = new ArrayList<>();
    static int commits, failures;
    static Path out;
    static int[] shown = new int[0];
    static int shownW, shownH, frames;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(System.getProperty("blendermine.root"));
        out = root.resolve("mod/core/build/probe");
        Files.createDirectories(out);
        Path world = out.resolve("world/scene.blend");
        Files.deleteIfExists(world);
        Path run = out.resolve("session-" + System.currentTimeMillis());
        BlenderSession.cleanLeftovers(out);
        link = new LinkServer();
        long t0 = System.nanoTime();
        session = BlenderSession.start(new BlenderSession.Options(root.resolve("runtime/blendermine-blender.exe"), run, out.resolve("blender.log"), args.length > 0 ? 1500 : W, args.length > 0 ? 820 : H, 96,
                args.length > 1 ? List.of("--python", root.resolve("blender/addon/start.py").toString())
                        : List.of("--factory-startup", "--python", root.resolve("blender/addon/start.py").toString()),
                Map.of("BLENDERMINE_PORT", "" + link.port(), "BLENDERMINE_TOKEN", link.token(), "BLENDERMINE_WORLD_FILE", world.toString())));

        check("window", until(60, () -> session.ready()));
        check("hello", until(60, () -> link.connected()));
        check("first frame", until(60, () -> frames > 0));
        System.out.printf("first frame after %.1f s%n", (System.nanoTime() - t0) / 1e9);
        check("default cube arrives", until(20, () -> scene.mesh("Cube") != null && scene.mesh("Cube").corners() == 36));
        pump(1500);
        shot("01_start");

        if (args.length > 1) {
            session.focus(true);
            pump(1500);
            move(30, 500);
            key(41);
            pump(800);
            move(600, 410);
            pump(500);
            int[][] sizes = {{930, 820}, {1350, 738}, {1500, 820}, {930, 820}};
            for (int i = 0; i < sizes.length; i++) {
                session.resize(sizes[i][0], sizes[i][1], 96);
                pump(1500);
                shot("resize_" + i);
            }
            session.kill();
            System.exit(0);
        }
        // close the splash, then edit mode on the default cube (selected in the factory scene)
        move(900, 520);
        click(Protocol.BUTTON_LEFT);
        pump(700);
        move(560, 360);
        pump(300);
        shot("02_splash_closed");
        key(TAB);
        pump(800);
        shot("03_edit_mode");
        float before = reach("Cube");
        int revision = scene.mesh("Cube").revision();
        // grab along X with the mouse, as a user does: the cursor is grabbed by Blender
        key(G);
        pump(200);
        key(X);
        pump(200);
        check("cursor grabbed", session.state().freeMotion());
        for (int i = 0; i < 30; i++) {
            session.delta(6, 0, session.state().epoch());
            pump(20);
        }
        pump(300);
        check("mesh streams during the drag", scene.mesh("Cube").revision() > revision);
        float during = reach("Cube");
        shot("04_dragging");
        session.button(Protocol.BUTTON_LEFT, true);
        session.button(Protocol.BUTTON_LEFT, false);
        pump(500);
        check("cursor released", !session.state().freeMotion());
        System.out.println("reach before " + before + " during " + during + " after " + reach("Cube"));
        check("cube moved", reach("Cube") > before + 0.3F);
        key(TAB);
        pump(500);
        shot("05_object_mode");

        if (args.length > 0 && args[0].equals("resize")) {
            int[][] sizes = {{930, 820}, {1350, 738}, {1500, 820}, {930, 820}, {1500, 820}};
            for (int i = 0; i < sizes.length; i++) {
                session.resize(sizes[i][0], sizes[i][1], 96);
                pump(1500);
                shot("resize_" + i);
            }
            move(400, 500);
            pump(500);
            shot("resize_moved");
            session.kill();
            System.exit(0);
        }

        // preferences: a second window of Blender, composited by us
        session.key(LCTRL, true, false, 0);
        key(COMMA);
        session.key(LCTRL, false, false, 0);
        check("second window", until(15, () -> session.state().windows().size() == 2));
        pump(1500);
        shot("06_preferences");
        if (session.state().windows().size() == 2) {
            DesktopState.Window w = session.state().windows().get(1);
            move(w.x() + w.width() - 8, w.y() - session.state().titlebarHeight() / 2);
            click(Protocol.BUTTON_LEFT);
            check("second window closes", until(10, () -> session.state().windows().size() == 1));
        }

        // resize
        session.resize(1000, 600, 96);
        check("resize", until(10, () -> shownW == 1000 && shownH == 600));
        pump(500);
        shot("07_resized");

        // save in the "world"
        JsonObject save = Message.json("save");
        save.addProperty("request", 7);
        link.send(Message.of(save));
        check("saved", until(60, () -> events.stream().anyMatch(m -> m.type().equals("saved") && m.integer("request") == 7)));
        check("world file", Files.exists(world) && Files.size(world) > 10000);

        // the display file gives the same scene back
        byte[] display = SceneModel.toBytes(scene.snapshot());
        SceneModel copy = SceneModel.read(new ByteArrayInputStream(display));
        check("display file", copy.toString().equals(scene.toString()) && copy.mesh("Cube").corners() == scene.mesh("Cube").corners());
        System.out.println("display file " + display.length + " bytes: " + copy);

        JsonObject quit = Message.json("quit");
        link.send(Message.of(quit));
        check("clean exit", session.join(30000) && session.exitCode() == 0);
        System.out.println("exit code " + session.exitCode() + ", commits " + commits + ", frames " + frames);
        session.kill();
        link.close();
        session.dispose();
        ProjectProbe.run(root);
        System.out.println(failures == 0 ? "PROBE OK" : "PROBE FAILED: " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    /** The farthest world x of an object's corners. */
    static float reach(String object) {
        SceneModel.Mesh mesh = scene.mesh(object);
        float max = -1e9F;
        for (int i = 0; i < mesh.corners(); i++) {
            max = Math.max(max, mesh.data().getFloat(i * SceneModel.CORNER));
        }
        return max;
    }

    static void move(int x, int y) throws Exception {
        session.motion(x - 3, y, session.state().epoch());
        pump(60);
        session.motion(x, y, session.state().epoch());
        pump(60);
    }

    static void click(int button) throws Exception {
        session.button(button, true);
        pump(60);
        session.button(button, false);
        pump(60);
    }

    static void key(int usage) throws Exception {
        session.key(usage, true, false, 0);
        pump(40);
        session.key(usage, false, false, 0);
        pump(40);
    }

    interface Condition {
        boolean holds();
    }

    static boolean until(int seconds, Condition condition) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            pump(20);
            if (condition.holds()) {
                return true;
            }
            if (!session.alive()) {
                System.out.println("Blender ended, code " + session.exitCode());
                return false;
            }
        }
        return false;
    }

    static void pump(int milliseconds) throws Exception {
        long end = System.currentTimeMillis() + milliseconds;
        do {
            for (Message m = link.poll(); m != null; m = link.poll()) {
                scene.apply(m);
                if (m.type().equals("commit")) {
                    commits++;
                } else if (!List.of("mesh", "objects", "material", "texture", "reset", "remove").contains(m.type())) {
                    events.add(m);
                    System.out.println("  <- " + m.json);
                }
            }
            for (DesktopState.Window window : session.state().windows()) {
                Surface surface = session.surface(window);
                if (surface != null && surface.acquire()) {
                    frames++;
                    if (window.main()) {
                        shownW = surface.width();
                        shownH = surface.height();
                    }
                }
            }
            Thread.sleep(5);
        } while (System.currentTimeMillis() < end);
    }

    static void shot(String name) throws Exception {
        DesktopState state = session.state();
        BufferedImage image = new BufferedImage(session.width(), session.height(), BufferedImage.TYPE_INT_RGB);
        for (DesktopState.Window window : state.windows()) {
            Surface surface = session.surface(window);
            if (surface == null) {
                continue;
            }
            ByteBuffer p = surface.pixels();
            for (int y = 0; y < surface.height(); y++) {
                for (int x = 0; x < surface.width(); x++) {
                    int o = ((surface.height() - 1 - y) * surface.width() + x) * 4;
                    int tx = window.x() + x, ty = window.y() + y;
                    if (tx < image.getWidth() && ty < image.getHeight() && tx >= 0 && ty >= 0) {
                        image.setRGB(tx, ty, (p.get(o) & 255) << 16 | (p.get(o + 1) & 255) << 8 | (p.get(o + 2) & 255));
                    }
                }
            }
        }
        ImageIO.write(image, "png", new File(out.toFile(), name + ".png"));
    }

    static void check(String what, boolean ok) {
        System.out.println((ok ? "ok    " : "FAILED ") + what);
        if (!ok) {
            failures++;
        }
    }
}
