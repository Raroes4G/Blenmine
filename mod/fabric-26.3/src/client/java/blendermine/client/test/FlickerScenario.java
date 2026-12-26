package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.BlenderMineClient;
import blendermine.client.render.GameView;
import blendermine.client.screen.BlenderScreen;
import blendermine.core.session.DesktopState;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/** Looks at every frame on the screen, not only at calm moments: with MC Renderer, pictures are taken between them. */
final class FlickerScenario {
    private static final Minecraft mc = Minecraft.getInstance();

    /** @param size of the main window of Blender */
    private record Frame(long time, double light, String size, int pictures) {}

    private static final List<Frame> FRAMES = new CopyOnWriteArrayList<>();

    private FlickerScenario() {}

    private static String size() {
        var session = studio().session();
        if (session == null || BlenderScreen.active() == null) {
            return "-";
        }
        for (DesktopState.Window window : session.state().windows()) {
            if (window.main()) {
                return window.width() + "x" + window.height();
            }
        }
        return "-";
    }

    private static void watch(boolean on) {
        client(() -> BlenderMineClient.drawn = on ? () -> {
            long time = System.currentTimeMillis();
            String size = size();
            int pictures = blendermine.client.render.Picture.taken;
            Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    long sum = 0;
                    int count = 0;
                    for (int y = 10; y < image.getHeight(); y += 41) {
                        for (int x = 10; x < image.getWidth(); x += 43) {
                            int c = image.getPixel(x, y);
                            sum += (c >> 16 & 255) + (c >> 8 & 255) + (c & 255);
                            count += 3;
                        }
                    }
                    FRAMES.add(new Frame(time, (double) sum / count, size, pictures));
                }
            });
        } : null);
    }

    private static void judge(String what, boolean pictures) {
        sleep(300);
        Map<String, Integer> sizes = new TreeMap<>();
        double low = 999, high = 0;
        for (Frame frame : FRAMES) {
            sizes.merge(frame.size, 1, Integer::sum);
            low = Math.min(low, frame.light);
            high = Math.max(high, frame.light);
        }
        int taken = FRAMES.isEmpty() ? 0 : FRAMES.getLast().pictures - FRAMES.getFirst().pictures;
        log(what + ": " + FRAMES.size() + " frames, pictures " + taken + ", light " + Math.round(low) + " to " + Math.round(high) + ", Blender " + sizes);
        check(what + ": no flash", low > high * 0.75);
        check(what + ": Blender keeps its size", sizes.size() == 1);
        check(what + ": " + (pictures ? "pictures" : "no picture"), pictures == taken > 0);
        FRAMES.clear();
    }

    private static void move(int times) {
        for (int i = 0; i < times; i++) {
            blender("bpy.data.objects['Cube'].location.x = " + (i % 2) + "\narea.spaces.active.region_3d.view_rotation.rotate(__import__('mathutils').Euler((0, 0, 0.05)))");
        }
    }

    /** A picture from above, as Blender would ask. */
    private static void force() {
        client(() -> {
            var json = blendermine.core.link.Message.json("want_picture");
            var matrix = new com.google.gson.JsonArray();
            for (double v : new double[] {1, 0, 0, 0, 0, 0.7071, 0.7071, 0, 0, -0.7071, 0.7071, -8, 0, 0, 0, 1}) {
                matrix.add(v);
            }
            json.add("matrix", matrix);
            json.addProperty("tangent", 0.4);
            json.addProperty("width", 1000);
            json.addProperty("height", 600);
            json.addProperty("request", -1);
            json.addProperty("fast", true);
            json.addProperty("live", true);
            blendermine.client.render.Picture.take(blendermine.core.link.Message.of(json));
        });
        sleep(250);
    }

    static void flicker() throws Exception {
        newWorld();
        decorate();
        turn(180, 8);
        openBlender();
        blender("window.scene.render.engine = 'BLENDERMINE_MC'\narea.spaces.active.shading.type = 'RENDERED'");
        sleep(4000);
        shot("flicker_01_blender");
        watch(true);
        move(8);
        judge("moving in Blender", true);
        watch(false);
        closeBlender();
        sleep(1000);
        FRAMES.clear();
        watch(true);
        sleep(4000);
        judge("back in the game", false);
        for (int i = 0; i < 12; i++) {
            force();
        }
        judge("pictures asked during the game", false);
        key(InputConstants.KEY_F9);
        check("the objects are Blender's", until(90, () -> GameView.INSTANCE.overlaid() != null));
        sleep(6000);
        FRAMES.clear();
        for (int i = 0; i < 60; i++) {
            turn(180 + i % 10, 8);
            sleep(50);
        }
        judge("F9", false);
        watch(false);
        key(InputConstants.KEY_F9);
        sleep(500);
        // next to the world, both are on the screen
        client(() -> BlenderScreen.layout(BlenderScreen.Layout.SPLIT));
        key(InputConstants.KEY_F8);
        check("Blender is back", until(30, () -> BlenderScreen.active() != null && studio().ready()));
        sleep(4000);
        FRAMES.clear();
        watch(true);
        move(8);
        judge("side by side", true);
        watch(false);
        client(() -> BlenderScreen.layout(BlenderScreen.Layout.FULL));
        closeBlender();
        leaveWorld();
    }
}
