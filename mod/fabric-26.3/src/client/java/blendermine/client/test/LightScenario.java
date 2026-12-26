package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.blender;
import static blendermine.client.test.WorldScenarios.closeBlender;
import static blendermine.client.test.WorldScenarios.openBlender;

import blendermine.client.render.GameView;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/** The light of Minecraft on the objects of Blender: a torch at night, a wall before the torch, a cave by day. */
final class LightScenario {
    private static final Minecraft mc = Minecraft.getInstance();
    private static int x, y, z;

    private LightScenario() {}

    /** How bright a part of the picture is, from 0 to 255; in fractions of the window. */
    static double light(double fx, double fy) {
        CompletableFuture<Double> found = new CompletableFuture<>();
        client(() -> Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                double sum = 0;
                int cx = (int) (image.getWidth() * fx), cy = (int) (image.getHeight() * fy), n = 0;
                for (int dx = -20; dx <= 20; dx += 2) {
                    for (int dy = -20; dy <= 20; dy += 2) {
                        int argb = image.getPixel(cx + dx, cy + dy);
                        sum += 0.2126 * (argb >> 16 & 255) + 0.7152 * (argb >> 8 & 255) + 0.0722 * (argb & 255);
                        n++;
                    }
                }
                found.complete(sum / n);
            }
        }));
        return found.join();
    }

    private static void clear() {
        command("fill " + (x - 12) + " " + (y - 1) + " " + (z - 12) + " " + (x + 12) + " " + (y - 1) + " " + (z + 12) + " minecraft:grass_block");
        command("fill " + (x - 12) + " " + y + " " + (z - 12) + " " + (x + 12) + " " + (y + 12) + " " + (z + 12) + " minecraft:air");
    }

    private static double measure(String name) {
        sleep(3500);
        shot("light_" + name);
        double light = light(0.5, 0.5);
        log(String.format(java.util.Locale.ROOT, "light %s = %.0f", name, light));
        return light;
    }

    /** The four places, seen by the player from 5 blocks in front of the cube (towards +Z). */
    private static double[] places(String how) {
        clear();
        command("time set midnight");
        double night = measure(how + "_night");
        command("setblock " + (x + 1) + " " + y + " " + (z + 2) + " minecraft:torch");
        double torch = measure(how + "_torch");
        clear();
        // the same torch, but shut in stone on the side of the cube
        command("fill " + x + " " + y + " " + (z + 2) + " " + (x + 2) + " " + (y + 2) + " " + (z + 4) + " minecraft:stone");
        command("setblock " + (x + 1) + " " + y + " " + (z + 3) + " minecraft:torch");
        command("fill " + (x - 2) + " " + y + " " + (z + 2) + " " + x + " " + (y + 2) + " " + (z + 4) + " minecraft:air");
        command("setblock " + x + " " + y + " " + (z + 3) + " minecraft:stone");
        double shut = measure(how + "_shut");
        clear();
        command("time set noon");
        double day = measure(how + "_day");
        command("fill " + (x - 9) + " " + y + " " + (z - 9) + " " + (x + 9) + " " + (y + 9) + " " + (z + 9) + " minecraft:stone");
        command("fill " + (x - 6) + " " + y + " " + (z - 6) + " " + (x + 6) + " " + (y + 6) + " " + (z + 6) + " minecraft:air");
        double cave = measure(how + "_cave");
        command("setblock " + (x + 1) + " " + y + " " + (z + 2) + " minecraft:torch");
        double caveTorch = measure(how + "_cave_torch");
        // a low cave, with a roof of one block right over the cube and the player
        clear();
        command("fill " + (x - 7) + " " + y + " " + (z - 7) + " " + (x + 7) + " " + (y + 2) + " " + (z + 9) + " minecraft:stone");
        command("fill " + (x - 6) + " " + y + " " + (z - 6) + " " + (x + 6) + " " + (y + 1) + " " + (z + 8) + " minecraft:air");
        double low = measure(how + "_low");
        log(String.format(java.util.Locale.ROOT, "low cave %.0f", low));
        check(how + ": a thin roof stops the day", low < day * 0.35);
        log(String.format(java.util.Locale.ROOT, "%s: night %.0f, torch %.0f, torch shut in %.0f, day %.0f, cave %.0f, cave with torch %.0f", how, night, torch, shut, day,
                cave, caveTorch));
        check(how + ": a torch lights the cube at night", torch > night + 35);
        check(how + ": a wall stops the torch", shut < night + 20);
        check(how + ": a cave is dark by day", cave < day * 0.35);
        check(how + ": a torch lights the cube in the cave", caveTorch > cave + 35);
        return new double[] {night, torch, shut, day, cave, caveTorch};
    }

    /** A lamp of Blender at night: blocks stop it, and so do creatures. */
    private static void blocked() {
        clear();
        command("time set midnight");
        blender("d = bpy.data.lights.new('Lamp', 'POINT')\nd.energy = 400\nd.shadow_soft_size = 0.05\no = bpy.data.objects.new('Lamp', d)\n"
                + "o.location = (3, -4, 1)\nwindow.scene.collection.objects.link(o)");
        double lamp = measure("lamp");
        command("fill " + (x + 1) + " " + y + " " + (z + 2) + " " + (x + 1) + " " + (y + 2) + " " + (z + 2) + " minecraft:stone");
        double wall = measure("lamp_wall");
        clear();
        command("summon minecraft:iron_golem " + (x + 1.5) + " " + y + " " + (z + 2.5) + " {NoAI:1b}");
        double golem = measure("lamp_golem");
        command("kill @e[type=!player]");
        log(String.format(java.util.Locale.ROOT, "lamp %.0f, behind a wall %.0f, behind a golem %.0f", lamp, wall, golem));
        check("the lamp lights the cube", lamp > 100);
        check("blocks stop the lamp", wall < lamp * 0.45);
        check("a creature stops the lamp", golem < lamp * 0.45);
    }

    private static void content(String engine) {
        blender("window.scene.blendermine_content = '" + engine + "'");
    }

    /** Renders with Cycles, one after the other: at once, after a change, of another frame. */
    static void cycles() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import math
                scene = window.scene
                cube = bpy.data.objects['Cube']
                cube.location = (0, 0, 1)
                cube.keyframe_insert('location', frame=1)
                cube.location = (-2, 0, 3)
                cube.keyframe_insert('location', frame=10)
                scene.frame_set(1)
                scene.render.engine = 'BLENDERMINE_MC'
                scene.blendermine_content = 'CYCLES'
                scene.view_settings.view_transform = 'Standard'
                scene.camera.location = (6, -7, 3.5)
                scene.camera.rotation_euler = (math.radians(70), 0, math.radians(40))
                scene.render.resolution_x, scene.render.resolution_y = 640, 360
                scene.cycles.samples = 16
                scene.render.image_settings.file_format = 'PNG'
                """);
        for (int i = 1; i <= 4; i++) {
            java.nio.file.Path file = java.nio.file.Path.of(System.getenv("TEMP"), "bm_cycles_" + i + ".png");
            java.nio.file.Files.deleteIfExists(file);
            blender("import os\nwindow.scene.render.filepath = os.path.join(os.environ['TEMP'], 'bm_cycles_" + i + ".png')\n"
                    + (i == 3 ? "window.scene.frame_set(10)\n" : "") + "bpy.ops.render.render('INVOKE_DEFAULT', write_still=True)");
            long start = System.currentTimeMillis();
            check("render " + i, until(120, () -> java.nio.file.Files.exists(file)));
            log("after " + (System.currentTimeMillis() - start) + " ms, images " + GameView.INSTANCE.images);
            sleep(1500);
            blender("for w in list(bpy.data.window_managers[0].windows)[1:]:\n    if w.screen.areas[0].type == 'IMAGE_EDITOR':\n"
                    + "        with bpy.context.temp_override(window=w):\n            bpy.ops.wm.window_close()");
        }
        closeBlender();
        leaveWorld();
    }

    /** Each engine that can draw the objects: in the game, in a 3D view, and in a render. */
    static void contents() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import math, os
                scene = window.scene
                cube = bpy.data.objects['Cube']
                cube.location = (0, 0, 1)
                m = bpy.data.materials.new('Gold')
                n = m.node_tree.nodes['Principled BSDF']
                n.inputs['Metallic'].default_value = 1
                n.inputs['Roughness'].default_value = 0.2
                n.inputs['Base Color'].default_value = (1, .55, .15, 1)
                cube.data.materials.clear()
                cube.data.materials.append(m)
                bpy.ops.mesh.primitive_uv_sphere_add(radius=0.8, location=(2.6, 0, 0.8))
                bpy.ops.object.shade_smooth()
                bpy.context.object.data.materials.append(m)
                scene.render.engine = 'BLENDERMINE_MC'
                scene.view_settings.view_transform = 'Standard'
                scene.camera.location = (6, -7, 3.5)
                scene.camera.rotation_euler = (math.radians(70), 0, math.radians(40))
                scene.render.resolution_x, scene.render.resolution_y = 640, 360
                scene.cycles.samples = 16
                scene.render.image_settings.file_format = 'PNG'
                path = os.path.join(os.environ['TEMP'], 'bm_contents.txt')
                with open(path, 'w') as f:
                    print([i.identifier for i in scene.bl_rna.properties['blendermine_content'].enum_items_static], file=f)
                    from blendermine_bridge import engine
                    print([i[:2] for i in engine._content_items(scene, None)], scene.blendermine_content, file=f)
                    # what used to fail: "Cannot generate materials for unknown BLENDERMINE_MC render engine"
                    image = bpy.data.images.new('Photo', 32, 32)
                    photo = os.path.join(bpy.app.tempdir, 'photo.png')
                    image.filepath_raw, image.file_format = photo, 'PNG'
                    image.save()
                    before = len(bpy.data.objects)
                    try:
                        result = bpy.ops.image.import_as_mesh_planes(files=[{'name': 'photo.png'}], directory=bpy.app.tempdir)
                        from bl_operators import image_as_planes
                        # the question that its window asks first
                        result = result if scene.render.engine in image_as_planes.COMPATIBLE_ENGINES else 'REFUSED'
                    except Exception as error:
                        result = error
                    print('PLANES', result, len(bpy.data.objects) - before, file=f)
                for o in [o for o in bpy.data.objects if o.name.startswith('photo')]:
                    bpy.data.objects.remove(o)
                """);
        java.nio.file.Path notes = java.nio.file.Path.of(System.getenv("TEMP"), "bm_contents.txt");
        String text = java.nio.file.Files.readString(notes);
        log("engines " + text.replace('\n', ' '));
        check("images as planes", text.contains("PLANES {'FINISHED'} 1"));
        java.util.List<Double> lit = new java.util.ArrayList<>();
        blender("for a in window.screen.areas:\n    if a.type == 'PROPERTIES':\n        a.spaces.active.context = 'RENDER'");
        shot("content_00_properties");
        java.util.Map<String, Double> seen = new java.util.TreeMap<>();
        for (String engine : new String[] {"BLENDER_EEVEE", "CYCLES", "BLENDER_WORKBENCH", "MINECRAFT"}) {
            content(engine);
            blender("area.ui_type = 'VIEW_3D'\narea.spaces.active.shading.type = 'RENDERED'\narea.spaces.active.region_3d.view_perspective = 'CAMERA'");
            sleep(engine.equals("BLENDER_EEVEE") ? 15000 : 9000);
            shot("content_" + engine + "_viewport");
            double grass = light(0.35, 0.68);
            log(String.format(java.util.Locale.ROOT, "%s: grass of the view %.0f", engine, grass));
            check(engine + ": the world is lit in the view", grass > 60);
            lit.add(grass);
            java.nio.file.Path file = java.nio.file.Path.of(System.getenv("TEMP"), "bm_content_" + engine + ".png");
            java.nio.file.Files.deleteIfExists(file);
            blender("import os\nwindow.scene.render.filepath = os.path.join(os.environ['TEMP'], 'bm_content_" + engine + ".png')\n"
                    + "bpy.ops.render.render('INVOKE_DEFAULT', write_still=True)");
            check(engine + ": the render is there", until(90, () -> java.nio.file.Files.exists(file)));
            sleep(1500);
            blender("for w in list(bpy.data.window_managers[0].windows)[1:]:\n    if w.screen.areas[0].type == 'IMAGE_EDITOR':\n"
                    + "        with bpy.context.temp_override(window=w):\n            bpy.ops.wm.window_close()");
        }
        blender("area.spaces.active.shading.type = 'SOLID'");
        content("BLENDER_EEVEE");
        check("the same world around every engine", java.util.Collections.max(lit) < java.util.Collections.min(lit) * 1.25);
        // an animation, whose every frame waits for the window of the game
        java.nio.file.Path[] frames = new java.nio.file.Path[4];
        for (int i = 0; i < 4; i++) {
            frames[i] = java.nio.file.Path.of(System.getenv("TEMP"), "bm_anim_000" + (i + 1) + ".png");
            java.nio.file.Files.deleteIfExists(frames[i]);
        }
        blender("""
                import os
                scene, ball = window.scene, bpy.data.objects['Sphere']
                ball.keyframe_insert('location', frame=1)
                ball.location.x = 4.5
                ball.keyframe_insert('location', frame=4)
                scene.frame_start, scene.frame_end = 1, 4
                scene.render.filepath = os.path.join(os.environ['TEMP'], 'bm_anim_')
                bpy.ops.render.render('INVOKE_DEFAULT', animation=True)
                """);
        check("the frames of the animation are there", until(120, () -> java.nio.file.Files.exists(frames[3])));
        sleep(1500);
        // where the ball is, nobody sees the grass that Blender has behind it: Minecraft has the ball at the same place
        for (int i = 0; i < 2; i++) {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(frames[i].toFile());
            int grass = 0;
            for (int px = 445; px < 620; px++) {
                int a = image.getRGB(px, 170), b = image.getRGB(px, 30);
                grass += (a >> 8 & 255) > (a >> 16 & 255) * 1.45 && (a >> 8 & 255) > 105 ? 1 : 0;
            }
            log("frame " + (i + 1) + ": " + grass + " bright green pixels on the ball");
            check("frame " + (i + 1) + ": the ball is whole", grass < 12);
        }
        for (int i = 1; i < 4; i++) {
            check("frame " + (i + 1) + " is another", !java.util.Arrays.equals(java.nio.file.Files.readAllBytes(frames[i - 1]), java.nio.file.Files.readAllBytes(frames[i])));
        }
        blender("for w in list(bpy.data.window_managers[0].windows)[1:]:\n    if w.screen.areas[0].type == 'IMAGE_EDITOR':\n"
                + "        with bpy.context.temp_override(window=w):\n            bpy.ops.wm.window_close()\n"
                + "window.scene.frame_set(1)\nbpy.data.objects['Sphere'].animation_data_clear()\nbpy.data.objects['Sphere'].location.x = 2.6");
        closeBlender();
        var entry = scene().entry();
        command("tp @p " + (entry.x() + 1.2) + " " + entry.y() + " " + (entry.z() + 6) + " 180 8");
        key(InputConstants.KEY_F9);
        check("EEVEE draws the objects", until(90, () -> GameView.INSTANCE.overlaid() != null));
        for (String engine : new String[] {"BLENDER_EEVEE", "CYCLES", "BLENDER_WORKBENCH", "MINECRAFT"}) {
            content(engine);
            sleep(6000);
            check(engine + (engine.equals("MINECRAFT") ? ": nothing from Blender" : ": its image is on the objects"),
                    get(() -> GameView.INSTANCE.overlaid() != null) != engine.equals("MINECRAFT"));
            shot("content_" + engine + "_game");
            // two places of the cube and one of the ball: no two engines make the same
            double look = light(0.41, 0.42) + 1000 * light(0.41, 0.6) + 1e6 * light(0.59, 0.55);
            check(engine + " has its own look", seen.values().stream().noneMatch(other -> Math.abs(other - look) < 2000));
            seen.put(engine, look);
        }
        content("BLENDER_EEVEE");
        check("back to EEVEE", until(60, () -> GameView.INSTANCE.overlaid() != null));
        key(InputConstants.KEY_F9);
        leaveWorld();
    }

    static void mcLight() throws Exception {
        newWorld();
        openBlender();
        blender("bpy.data.objects['Cube'].location = (0, 0, 1)\nl = bpy.data.objects.get('Light')\n"
                + "if l: bpy.data.objects.remove(l)\nwindow.scene.render.engine = 'BLENDERMINE_MC'");
        closeBlender();
        var entry = scene().entry();
        x = (int) Math.floor(entry.x());
        y = (int) Math.floor(entry.y());
        z = (int) Math.floor(entry.z());
        command("gamerule max_command_chain_length 100000");
        command("tp @p " + entry.x() + " " + (entry.y()) + " " + (entry.z() + 5.5) + " 180 5");
        sleep(1000);
        places("plain");
        String content = System.getProperty("blendermine.content", "");
        clear();
        key(InputConstants.KEY_F9);
        check("the objects are Blender's", until(90, () -> GameView.INSTANCE.overlaid() != null));
        sleep(5000);
        places("f9" + content);
        blocked();
        key(InputConstants.KEY_F9);
        clear();
        leaveWorld();
    }
}
