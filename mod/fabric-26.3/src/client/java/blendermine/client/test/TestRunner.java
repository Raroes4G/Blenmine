package blendermine.client.test;

import blendermine.client.BlenderMineClient;
import blendermine.client.render.SceneRenderer;
import blendermine.client.screen.BlenderScreen;
import blendermine.client.screen.SaveScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.scene.SceneModel;
import blendermine.core.session.DesktopState;
import com.mojang.blaze3d.platform.InputConstants;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Scripted runs of the whole chain in a real Minecraft (development only: not in the released jar), with events
 * that enter where those of the keyboard and the mouse do. {@code gradlew :fabric-26.3:runClient -PbmTest=edit}, then
 * {@code -PbmTest=restart} in another process. Log lines start with BMTEST.
 */
public final class TestRunner {
    private static final String WORLD = "BlenderMine Test";
    private static final Minecraft mc = Minecraft.getInstance();
    private static int failures;

    private TestRunner() {}

    public static void start() {
        Thread thread = new Thread(() -> {
            String scenario = System.getProperty("blendermine.test");
            try {
                until(240, () -> mc.gui.overlay() == null && mc.gui.screen() instanceof TitleScreen);
                client(() -> {
                    mc.options.pauseOnLostFocus = false;
                    mc.getWindow().setWindowed(1500, 820);
                });
                sleep(1000);
                switch (scenario) {
                    case "edit" -> edit();
                    case "restart" -> restart();
                    default -> Scenarios.run(scenario);
                }
            } catch (Throwable e) {
                failures++;
                log("EXCEPTION " + e);
                e.printStackTrace();
                shot(scenario + "_exception");
            }
            log(failures == 0 ? scenario + " PASSED" : scenario + " FAILED (" + failures + ")");
            client(mc::stop);
        }, "Blenmine test");
        thread.setDaemon(true);
        thread.start();
    }

    // ---------------------------------------------------------------- scenarios

    /** A new world, a new scene, the cube modified in Blender, the world left. */
    private static void edit() throws Exception {
        newWorld();
        client(() -> mc.player.setXRot(20));
        sleep(3000);
        shot("edit_01_world");
        long start = System.currentTimeMillis();
        key(InputConstants.KEY_F8);
        check("Blender opens", until(90, () -> studio() != null && studio().ready()));
        check("cube arrives", until(30, () -> scene() != null && scene().model() != null && scene().model().mesh("Cube") != null));
        log("ready after " + (System.currentTimeMillis() - start) + " ms");
        sleep(2500);
        shot("edit_02_blender");
        closeSplash();
        shot("edit_03_splash_closed");
        key(InputConstants.KEY_TAB);
        sleep(700);
        float before = reach("Cube");
        key(InputConstants.KEY_G);
        sleep(200);
        key(InputConstants.KEY_X);
        sleep(300);
        check("mouse grabbed", get(() -> studio().session().state().freeMotion()));
        int commits = studio().commits;
        for (int i = 0; i < 40; i++) {
            client(() -> mc.mouseHandler.onMove(mc.getWindow().handle(), 400, 300, 4, 0));
            sleep(25);
        }
        sleep(300);
        check("live during the drag", studio().commits > commits + 5);
        float dragged = reach("Cube");
        shot("edit_04_dragging");
        button(1);
        sleep(600);
        check("mouse released", !get(() -> studio().session().state().freeMotion()));
        key(InputConstants.KEY_TAB);
        sleep(600);
        log("reach " + before + " -> " + dragged + " -> " + reach("Cube"));
        check("cube modified", reach("Cube") > before + 0.3F);
        key(InputConstants.KEY_F7);
        sleep(2500);
        check("split layout", get(() -> !BlenderScreen.hidesWorld() && studio().session().state().windows().get(0).width() < mc.getWindow().getWidth()));
        shot("edit_05_split");
        check("drawn in the world", SceneRenderer.INSTANCE.draws > 0);
        key(InputConstants.KEY_F7);
        sleep(2000);
        shot("edit_06_framed");
        key(InputConstants.KEY_F7);
        sleep(500);
        back();
        check("back in the game", until(10, () -> mc.gui.screen() == null));
        check("saved in the world", until(30, () -> studio().settled() && scene().entry().revision() > 0));
        sleep(1000);
        shot("edit_07_world");
        check("still in the world", SceneRenderer.INSTANCE.draws > 0);
        float kept = reach("Cube");
        Files.writeString(Path.of("blendermine-test.txt"), scene().entry().id() + " " + kept);
        // reopened at once: Blender never left
        key(InputConstants.KEY_F8);
        check("reopens", until(10, () -> BlenderScreen.active() != null && studio().ready()));
        sleep(1000);
        shot("edit_08_reopened");
        key(InputConstants.KEY_F8);
        sleep(500);
        check("nothing to ask", mc.gui.screen() == null);
        sleep(1500);
        leaveWorld();
        Path blend = world().resolve("blendermine/scenes").resolve(Files.readString(Path.of("blendermine-test.txt")).split(" ")[0]);
        check("scene.blend in the world", Files.size(blend.resolve("scene.blend")) > 10000);
        check("display in the world", Files.size(blend.resolve("display.bmd")) > 100);
    }

    /** Another Minecraft process, the same world. */
    private static void restart() throws Exception {
        String[] expected = Files.readString(Path.of("blendermine-test.txt")).split(" ");
        float reach = Float.parseFloat(expected[1]);
        openWorld();
        check("the scene is there", until(30, () -> studio() != null && studio().scene(expected[0]) != null && studio().scene(expected[0]).model() != null));
        sleep(4000);
        ClientScene scene = studio().scene(expected[0]);
        check("without Blender", studio().phase() == Studio.Phase.OFF);
        check("the cube is still modified", Math.abs(reach(scene, "Cube") - reach) < 1e-4);
        check("drawn", SceneRenderer.INSTANCE.draws > 0);
        shot("restart_01_world");
        key(InputConstants.KEY_F8);
        check("Blender opens", until(90, () -> studio().ready() && scene().live()));
        sleep(2500);
        check("the same cube in Blender", Math.abs(reach("Cube") - reach) < 1e-4);
        closeSplash();
        shot("restart_02_blender");
        leaveWorld();
    }

    // ---------------------------------------------------------------- the world

    static Path world() {
        return Path.of("saves").resolve(WORLD);
    }

    static void newWorld() throws Exception {
        newWorld(WorldPresets.FLAT);
    }

    static void newWorld(net.minecraft.resources.ResourceKey<net.minecraft.world.level.levelgen.presets.WorldPreset> preset) throws Exception {
        if (Files.exists(world())) {
            try (var files = Files.walk(world())) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
            }
        }
        client(() -> CreateWorldScreen.openFresh(mc, () -> mc.gui.setScreen(new TitleScreen())));
        until(60, () -> mc.gui.screen() instanceof CreateWorldScreen);
        sleep(1000);
        client(() -> {
            CreateWorldScreen screen = (CreateWorldScreen) mc.gui.screen();
            WorldCreationUiState state = screen.getUiState();
            state.setName(WORLD);
            state.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
            state.setSeed("blendermine");
            state.getNormalPresetList().stream().filter(type -> type.preset().is(preset)).findFirst().ifPresent(state::setWorldType);
            try {
                Method create = CreateWorldScreen.class.getDeclaredMethod("onCreate");
                create.setAccessible(true);
                create.invoke(screen);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        check("world created", until(120, () -> mc.player != null && mc.gui.screen() == null));
        command("time set noon");
        command("gamerule advance_time false");
        command("gamerule spawn_mobs false");
        command("kill @e[type=!player]");
        sleep(1500);
    }

    static void openWorld() throws Exception {
        client(() -> mc.createWorldOpenFlows().openWorld(WORLD, () -> mc.gui.setScreen(new TitleScreen())));
        check("world opened", until(120, () -> mc.player != null && mc.gui.screen() == null));
    }

    static void leaveWorld() throws Exception {
        long start = System.currentTimeMillis();
        client(() -> {
            mc.level.disconnect(net.minecraft.network.chat.Component.literal("test"));
            mc.disconnectWithSavingScreen();
            mc.gui.setScreen(new TitleScreen());
        });
        log("world left in " + (System.currentTimeMillis() - start) + " ms");
        check("title screen", until(30, () -> mc.level == null && mc.gui.screen() instanceof TitleScreen));
        sleep(2500);
    }

    static void command(String command) {
        MinecraftServer server = mc.getSingleplayerServer();
        server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
    }

    /** As the player types it. */
    static void chatCommand(String command) {
        client(() -> mc.player.connection.sendCommand(command));
    }

    static Studio studio() {
        return BlenderMineClient.studio();
    }

    static ClientScene scene() {
        return studio() == null ? null : studio().current();
    }

    static float reach(String object) {
        return reach(scene(), object);
    }

    /** The farthest x of the corners of a mesh. */
    static float reach(ClientScene scene, String object) {
        return get(() -> {
            SceneModel.Mesh mesh = scene.model().mesh(object);
            float max = -1e9F;
            for (int i = 0; i < mesh.corners(); i++) {
                max = Math.max(max, mesh.data().getFloat(i * SceneModel.CORNER));
            }
            return max;
        });
    }

    // ---------------------------------------------------------------- input

    static void key(int code) {
        press(code, true);
        sleep(60);
        press(code, false);
        sleep(60);
    }

    /** Back to the game, saving if something is not. */
    static void back() {
        key(InputConstants.KEY_F8);
        until(5, () -> !(mc.gui.screen() instanceof BlenderScreen));
        answer(Studio.Answer.SAVE);
    }

    /** True if there was a question. */
    static boolean answer(Studio.Answer answer) {
        return get(() -> {
            if (mc.gui.screen() instanceof SaveScreen screen) {
                screen.choose(answer);
                return true;
            }
            return false;
        });
    }

    static void press(int code, boolean down) {
        client(() -> mc.keyboardHandler.keyPress(mc.getWindow().handle(), down ? 1 : 0, new KeyEvent(code, 0, 0x1000 /* Num Lock */)));
    }

    static void button(int button) {
        client(() -> mc.mouseHandler.onButton(mc.getWindow().handle(), new MouseButtonInfo(button, 0), 1));
        sleep(60);
        client(() -> mc.mouseHandler.onButton(mc.getWindow().handle(), new MouseButtonInfo(button, 0), 0));
        sleep(60);
    }

    /** Where in the panel of Blender, in fractions. */
    static void move(double fx, double fy) {
        client(() -> {
            BlenderScreen.Panel panel = BlenderScreen.panel();
            double density = (double) mc.getWindow().getScreenWidth() / mc.getWindow().getWidth();
            double x = (panel.x() + panel.width() * fx) * density, y = (panel.y() + panel.height() * fy) * density;
            mc.mouseHandler.onMove(mc.getWindow().handle(), x - 2, y, 1, 0);
            mc.mouseHandler.onMove(mc.getWindow().handle(), x, y, 1, 0);
        });
        sleep(120);
    }

    static void closeSplash() {
        move(0.02, 0.6);
        key(InputConstants.KEY_ESCAPE);
        sleep(500);
        move(0.4, 0.5);
        sleep(300);
    }

    static boolean until(int seconds, BooleanSupplier condition) {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            if (get(condition::getAsBoolean)) {
                return true;
            }
            sleep(50);
        }
        return false;
    }

    // ---------------------------------------------------------------- helpers

    static void client(Runnable task) {
        mc.submit(task).join();
    }

    static <T> T get(Supplier<T> task) {
        return mc.isSameThread() ? task.get() : mc.submit(task).join();
    }

    static void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static void shot(String name) {
        client(() -> Screenshot.grab(mc.gameDirectory, "bm_" + name + ".png", mc.gameRenderer.mainRenderTarget(), 1, message -> {}));
        sleep(700);
        log(String.format(Locale.ROOT, "shot %s fps=%d draws=%d windows=%s", name, mc.getFps(), SceneRenderer.INSTANCE.draws, windows()));
    }

    private static String windows() {
        return get(() -> {
            if (studio() == null || studio().session() == null) {
                return "-";
            }
            StringBuilder out = new StringBuilder();
            for (DesktopState.Window window : studio().session().state().windows()) {
                out.append(window.width()).append('x').append(window.height()).append(' ');
            }
            return out.toString().strip();
        });
    }

    static void check(String what, boolean ok) {
        if (!ok) {
            failures++;
        }
        log((ok ? "ok     " : "FAILED ") + what);
    }

    static void log(String text) {
        System.out.println("BMTEST " + text);
    }
}
