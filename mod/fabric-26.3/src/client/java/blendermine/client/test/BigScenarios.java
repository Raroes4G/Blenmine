package blendermine.client.test;

import static blendermine.client.test.FeatureScenarios.ask;
import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.screen.FetchScreen;
import blendermine.client.screen.InstallScreen;
import blendermine.core.physics.PhysicsServer;
import blendermine.server.WorldScenes;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.Minecraft;

/** The large features of 0.8.0. With -PbmArgs="--python .../blender/tests/remote.py". */
final class BigScenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    private BigScenarios() {}

    private static PhysicsServer physics() {
        return WorldScenes.get().physics();
    }

    /** Where a body is for the server: x, y, z, 1 if it sleeps; or null. */
    private static double[] body(String name) {
        String id = scene().entry().id();
        try {
            return server(level -> physics().place(id, name));
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(double[] v) {
        return v == null ? "none" : String.format(Locale.ROOT, "%.2f %.2f %.2f %s", v[0], v[1], v[2], v[3] > 0 ? "asleep" : "awake");
    }

    private static Set<String> broken() {
        String id = scene().entry().id();
        try {
            return server(level -> Set.copyOf(physics().broken(id)));
        } catch (Exception e) {
            return Set.of();
        }
    }

    /** Where the player's game draws the origin of an instance, in the axes of the scene. */
    private static float[] drawn(String key) {
        return get(() -> {
            var scene = scene();
            for (var instance : scene.model().instances()) {
                if (instance.key().equals(key)) {
                    float[] m = new float[16];
                    scene.motion().matrix(instance, scene.model().animation(), 1, -1, m);
                    return new float[] {m[3], m[7], m[11], m[15]};
                }
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- falling and breaking

    /** Cubes in many pieces, one TNT each: on the ground, half in it as Blender's first cube, in the air, and one that is not broken by itself but falls. */
    static void blast() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                bpy.ops.rigidbody.world_add()
                for name, x, z in (('Sol', -18, 1), ('Enterre', 0, 0), ('Air', 18, 4.25), ('Tombe', 36, 1)):
                    bpy.ops.mesh.primitive_cube_add(size=2, location=(x, 0, z)); cube = bpy.context.object; cube.name = name
                    cube.blendermine_solid = True; cube.blendermine_breaks = True; cube.blendermine_break_pieces = 60
                    if name == 'Tombe':
                        bpy.ops.rigidbody.object_add(type='ACTIVE'); cube.rigid_body.mass = 50; cube.rigid_body.collision_shape = 'BOX'
                """);
        sleep(2500);
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        sleep(1500);
        String[] names = {"Sol", "Enterre", "Air", "Tombe"};
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            double cx = x - 18 + i * 18;
            teleport(cx + 7, y + 3, z + 11, 147, 12);
            sleep(1200);
            command(String.format(Locale.ROOT, "summon minecraft:tnt %.2f %.2f %.2f {fuse:10}", cx, y, z + 1.6));
            check(name + " breaks", until(6, () -> physics().broken(entry.id()).contains(name)));
            double highest = -1e9, cost = 0;
            for (int t = 0; t < 12; t++) { // 0.6 s
                sleep(50);
                cost = Math.max(cost, get(() -> physics().cost));
                for (int p = 0; p < 60; p += 6) {
                    double[] at = body(name + "#piece" + p);
                    highest = at == null ? highest : Math.max(highest, at[1] - y);
                }
                if (t == 4) {
                    shot("blast_" + name + "_0");
                }
            }
            shot("blast_" + name + "_1");
            for (int t = 0; t < 70; t++) {
                sleep(50);
                cost = Math.max(cost, get(() -> physics().cost));
            }
            shot("blast_" + name + "_2");
            double sum = 0, most = 0;
            int count = 0, far = 0;
            for (int p = 0; p < 60; p++) {
                double[] at = body(name + "#piece" + p);
                if (at != null) {
                    double d = Math.hypot(at[0] - cx, at[2] - z);
                    sum += d;
                    most = Math.max(most, d);
                    far += d > 3 ? 1 : 0;
                    count++;
                }
            }
            log(String.format(Locale.ROOT, "%s: %d pieces, %.1f blocks away on average, the farthest %.1f, %d beyond 3 blocks, as high as %.1f, at most %.1f ms a tick", name, count, sum / Math.max(count, 1), most, far, highest, cost));
            check("the pieces of " + name + " are thrown", count > 0 && sum / count > 3 && far >= 20); // what is under the ground stays there
        }
        log("cost of the physics: " + get(() -> physics().cost) + " ms");
        leaveWorld();
    }

    static void physicsLive() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy, math
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                bpy.ops.rigidbody.world_add()
                def material(name, color):
                    m = bpy.data.materials.new(name); m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (*color, 1); return m
                bpy.ops.mesh.primitive_cube_add(size=1, location=(0.3, 0, 5), rotation=(0.4, 0.2, 0)); crate = bpy.context.object; crate.name = 'Caisse'
                crate.data.materials.append(material('Bois', (0.5, 0.25, 0.08)))
                bpy.ops.rigidbody.object_add(type='ACTIVE'); crate.rigid_body.mass = 40; crate.rigid_body.collision_shape = 'BOX'
                bpy.ops.mesh.primitive_uv_sphere_add(radius=0.5, location=(3, 0, 6)); ball = bpy.context.object; ball.name = 'Balle'
                ball.data.materials.append(material('Rouge', (0.8, 0.02, 0.02)))
                bpy.ops.rigidbody.object_add(type='ACTIVE'); ball.rigid_body.mass = 5; ball.rigid_body.collision_shape = 'SPHERE'; ball.rigid_body.restitution = 0.7
                bpy.ops.mesh.primitive_cube_add(size=0.2, location=(3, 0.5, 6)); knob = bpy.context.object; knob.name = 'Bouton'
                knob.parent = ball; knob.matrix_parent_inverse = ball.matrix_world.inverted()
                bpy.ops.mesh.primitive_uv_sphere_add(radius=0.7, location=(-3, 0, 0.7)); vase = bpy.context.object; vase.name = 'Vase'
                vase.data.materials.append(material('Terre', (0.6, 0.2, 0.08)))
                vase.blendermine_solid = True; vase.blendermine_breaks = True; vase.blendermine_break_strength = 2; vase.blendermine_break_pieces = 14
                vase.blendermine_break_inside = material('Dedans', (0.9, 0.8, 0.5)); vase.blendermine_break_sound = 'POTTERY'
                bpy.ops.mesh.primitive_cube_add(size=1, location=(0, 6, 1.5)); wall = bpy.context.object; wall.name = 'Mur'; wall.scale = (4, 0.25, 3)
                wall.data.materials.append(material('Pierre', (0.4, 0.4, 0.45)))
                wall.blendermine_breaks = True; wall.blendermine_break_strength = 6; wall.blendermine_break_pieces = 30; wall.blendermine_solid = True
                """);
        sleep(1500);
        shot("physics_00_blender");
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        teleport(x, y + 1, z + 9, 180, 10);
        check("the crate has landed flat on the ground", until(15, () -> {
            double[] c = physics().place(entry.id(), "Caisse");
            return c != null && c[3] > 0 && Math.abs(c[1] - (y + 0.5)) < 0.05;
        }));
        log("crate " + text(body("Caisse")) + ", ball " + text(body("Balle")) + ", scene " + x + " " + y + " " + z);
        sleep(1500);
        double[] crate = body("Caisse");
        float[] seen = drawn("Caisse");
        log("drawn at " + seen[0] + " " + seen[1] + " " + seen[2]);
        check("it is drawn where the server has it", Math.abs(x + seen[0] - crate[0]) < 0.05 && Math.abs(y + seen[2] - crate[1]) < 0.05 && Math.abs(z - seen[1] - crate[2]) < 0.05);
        float[] knob = drawn("Bouton"), ball = drawn("Balle");
        double apart = Math.sqrt(Math.pow(knob[0] - ball[0], 2) + Math.pow(knob[1] - ball[1], 2) + Math.pow(knob[2] - ball[2], 2));
        check("what belongs to the ball rolled with it (" + apart + ")", Math.abs(apart - 0.5) < 0.02);
        shot("physics_01_fallen");
        // its block goes
        command(String.format(Locale.ROOT, "fill %d %d %d %d %d %d air", (int) Math.floor(crate[0]) - 1, (int) y - 1, (int) Math.floor(crate[2]) - 1, (int) Math.floor(crate[0]) + 1,
                (int) y - 1, (int) Math.floor(crate[2]) + 1));
        check("without the ground, it falls a block lower", until(8, () -> Math.abs(physics().place(entry.id(), "Caisse")[1] - (y - 0.5)) < 0.05));
        // the pickaxe, as a player uses it
        command("execute as @p run item replace entity @s weapon.mainhand with minecraft:iron_pickaxe");
        teleport(x - 3, y, z + 2.6, 180, 25);
        sleep(800);
        shot("physics_02_vase");
        button(InputConstants.MOUSE_BUTTON_LEFT);
        sleep(500);
        check("one blow is not enough", !broken().contains("Vase"));
        button(InputConstants.MOUSE_BUTTON_LEFT);
        check("the second breaks the vase", until(5, () -> physics().broken(entry.id()).contains("Vase")));
        sleep(400);
        shot("physics_03_breaking");
        sleep(2500);
        shot("physics_04_broken");
        float[] whole = drawn("Vase"), piece = drawn("Vase#piece0");
        check("its pieces are there instead of it", whole[3] == 0 && piece != null && piece[3] != 0);
        double[] lies = body("Vase#piece0");
        log("piece " + text(lies));
        check("they lie on the ground", lies != null && lies[1] > y - 1 && lies[1] < y + 0.6);
        // the explosion
        teleport(x + 1, y + 1, z + 5, 180, 8);
        sleep(500);
        shot("physics_05_wall");
        double[] before = body("Balle");
        command(String.format(Locale.ROOT, "summon minecraft:tnt %.2f %.2f %.2f {fuse:20}", x, y + 0.2, z - 4.5));
        check("the explosion breaks the wall", until(6, () -> physics().broken(entry.id()).contains("Mur")));
        sleep(300);
        shot("physics_06_explosion");
        sleep(4000);
        shot("physics_07_after");
        double[] after = body("Balle");
        log("ball " + text(before) + " -> " + text(after));
        check("and pushes the ball", before != null && after != null && Math.hypot(after[0] - before[0], after[2] - before[2]) > 0.5);
        log("cost of the physics: " + get(() -> physics().cost) + " ms, bodies " + get(() -> physics().count()));
        // a player pushes the crate
        command("blendermine physics reset \"" + entry.name() + "\"");
        check("the reset puts everything back", until(5, () -> physics().broken(entry.id()).isEmpty()) && until(5, () -> drawn("Vase")[3] != 0));
        command(String.format(Locale.ROOT, "fill %d %d %d %d %d %d grass_block", (int) x - 12, (int) y - 1, (int) z - 12, (int) x + 12, (int) y - 1, (int) z + 12));
        until(15, () -> physics().place(entry.id(), "Caisse") != null && physics().place(entry.id(), "Caisse")[3] > 0);
        crate = body("Caisse");
        log("crate " + text(crate));
        teleport(crate[0], y, crate[2] + 2.5, 180, 0);
        sleep(300);
        walk(1500);
        sleep(300);
        double[] pushed = body("Caisse");
        log("pushed to " + text(pushed) + ", player " + at());
        check("the player pushes the crate", crate[2] - pushed[2] > 0.8);
        check("and does not go through it", at().z > pushed[2] + 0.4);
        shot("physics_08_pushed");
        // kept with the world
        double[] left = body("Caisse");
        leaveWorld();
        openWorld();
        check("the scene is there", until(30, () -> studio() != null && studio().scene(entry.id()) != null && studio().scene(entry.id()).model() != null));
        check("the crate is where it was", until(10, () -> {
            double[] c = physics().place(entry.id(), "Caisse");
            return c != null && Math.abs(c[0] - left[0]) < 0.1 && Math.abs(c[2] - left[2]) < 0.1;
        }));
        sleep(1500);
        shot("physics_09_reopened");
        leaveWorld();
    }

    // ---------------------------------------------------------------- coloured lamps

    /** A dark room of white concrete with a red lamp and a blue one, by day and outside at night. */
    static void colorLights() throws Exception {
        newWorld();
        var feet = get(() -> mc.player.blockPosition());
        int x = feet.getX() + 4, y = feet.getY(), z = feet.getZ() + 4;
        command(String.format("fill %d %d %d %d %d %d white_concrete hollow", x - 9, y - 1, z - 6, x + 9, y + 5, z + 6));
        command(String.format("fill %d %d %d %d %d %d white_concrete", x, y, z - 6, x, y + 5, z + 1)); // a wall between the lamps, not to the end
        sleep(1000);
        teleport(x, y, z, 0, 0);
        openBlender();
        var entry = scene().entry();
        blender(String.format(Locale.ROOT, """
                import bpy
                for o in list(bpy.data.objects): bpy.data.objects.remove(o)
                for name, color, at in (('Rouge', (1, 0.0, 0.0), (%f, %f, 2.5)), ('Bleue', (0.0, 0.05, 1.0), (%f, %f, 2.5))):
                    data = bpy.data.lights.new(name, 'POINT'); data.energy = 1000; data.color = color
                    lamp = bpy.data.objects.new(name, data); lamp.location = at; bpy.context.scene.collection.objects.link(lamp)
                """, x - 4.5 - entry.x(), -(z - 2.5 - entry.z()), x + 5.5 - entry.x(), -(z - 2.5 - entry.z())));
        sleep(1000);
        closeBlender();
        teleport(x - 4.5, y, z + 4, 180, 20);
        check("the colours are drawn", until(10, () -> blendermine.client.render.ColorLights.INSTANCE.frames > 0));
        sleep(3500);
        double[] red = WaterScenarios.color(0.5, 0.5);
        shot("lights_01_red");
        teleport(x + 5.5, y, z + 4, 180, 20);
        sleep(1500);
        double[] blue = WaterScenarios.color(0.5, 0.5);
        shot("lights_02_blue");
        teleport(x + 0.5, y, z + 5, 180, 15);
        sleep(1500);
        shot("lights_03_both");
        log(String.format(Locale.ROOT, "red %.0f %.0f %.0f, blue %.0f %.0f %.0f", red[0], red[1], red[2], blue[0], blue[1], blue[2]));
        check("the wall near the red lamp is red", red[0] > 2.5 * red[1] && red[0] > 2.5 * red[2] && red[0] > 90);
        check("the one near the blue lamp is blue", blue[2] > 2 * blue[0] && blue[2] > 1.7 * blue[1] && blue[2] > 90);
        command(String.format("fill %d %d %d %d %d %d air", x - 9, y + 5, z - 6, x + 9, y + 5, z + 6)); // no roof: the day is stronger
        sleep(3500);
        teleport(x - 4.5, y, z + 4, 180, 20);
        sleep(1500);
        double[] day = WaterScenarios.color(0.5, 0.5);
        shot("lights_04_day");
        command("time set midnight");
        sleep(1500);
        double[] night = WaterScenarios.color(0.5, 0.5);
        shot("lights_05_night");
        log(String.format(Locale.ROOT, "day %.0f %.0f %.0f, night %.0f %.0f %.0f", day[0], day[1], day[2], night[0], night[1], night[2]));
        check("by day the sun takes over", day[1] > 0.45 * day[0]);
        check("at night it is red again", night[0] > 1.8 * night[1]);
        leaveWorld();
    }

    // ---------------------------------------------------------------- metal and roughness for shader packs

    /** With the pack "BM LabPBR" of the tests, that shows what it reads: 1 - roughness, reflectance, glow. */
    static void labPbr() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                bpy.data.objects.remove(bpy.data.objects['Light'])  # its shadows would darken what the pack wrote
                scene = bpy.context.scene; scene.blendermine_materials = 'SIMPLE'
                for i, (name, metal, rough, glow) in enumerate((('Or poli', 1, 0.1, 0), ('Or mat', 1, 0.8, 0), ('Plastique', 0, 0.3, 0), ('Neon', 0, 0.5, 0.6))):
                    bpy.ops.mesh.primitive_cube_add(size=1.8, location=(i * 2 - 3, 0, 1))
                    m = bpy.data.materials.new(name); s = m.node_tree.nodes['Principled BSDF']
                    s.inputs['Base Color'].default_value = (1.0, 0.6, 0.15, 1) if metal else (0.2, 0.4, 0.8, 1)
                    s.inputs['Metallic'].default_value = metal; s.inputs['Roughness'].default_value = rough
                    s.inputs['Emission Color'].default_value = (1, 1, 1, 1); s.inputs['Emission Strength'].default_value = glow
                    bpy.context.object.data.materials.append(m)
                """);
        closeBlender();
        var entry = scene().entry();
        teleport(entry.x(), entry.y() + 0.2, entry.z() + 7, 180, 5);
        sleep(4000);
        shot("labpbr_01");
        double[][] c = new double[4][];
        for (int i = 0; i < 4; i++) {
            c[i] = WaterScenarios.color(0.5 + (i * 2 - 3) * 0.066, 0.56);
            log(String.format(Locale.ROOT, "%d: %.0f %.0f %.0f", i, c[i][0], c[i][1], c[i][2]));
        }
        check("the pack reads metal", c[0][1] > 240 && c[1][1] > 240 && c[2][1] < 30 && c[3][1] < 30);
        check("and roughness", Math.abs(c[0][0] - 229) < 12 && Math.abs(c[1][0] - 51) < 12 && Math.abs(c[2][0] - 178) < 12);
        check("and what glows", c[3][2] > 120 && c[0][2] < 12);
        leaveWorld();
    }

    // ---------------------------------------------------------------- mirrors and screens

    static void mirrors() throws Exception {
        newWorld();
        var feet = get(() -> mc.player.blockPosition());
        int x = feet.getX(), y = feet.getY(), z = feet.getZ();
        // behind the player, a red wall and a blue one: the mirror in front shows them the other way round
        command(String.format("fill %d %d %d %d %d %d red_concrete", x - 6, y, z + 9, x - 1, y + 4, z + 9));
        command(String.format("fill %d %d %d %d %d %d blue_concrete", x, y, z + 9, x + 5, y + 4, z + 9));
        command(String.format("fill %d %d %d %d %d %d gold_block", x + 20, y, z - 14, x + 24, y + 4, z - 10)); // what the camera looks at
        teleport(x, y, z, 180, 0);
        sleep(4000);
        int alone = steady("without anything");
        openBlender();
        var entry = scene().entry();
        double ox = x - entry.x(), oy = -(z - entry.z());
        blender(String.format(Locale.ROOT, """
                import bpy, math
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                scene = bpy.context.scene
                bpy.ops.mesh.primitive_cube_add(size=1, location=(%1$f, %2$f + 5, 1.6)); mirror = bpy.context.object; mirror.name = 'Miroir'; mirror.scale = (3, 0.1, 3)
                m = bpy.data.materials.new('Miroir'); m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (1, 1, 1, 1)
                m.blendermine_view = 'MIRROR'; mirror.data.materials.append(m)
                cam_data = bpy.data.cameras.new('Surveillance'); cam = bpy.data.objects.new('Surveillance', cam_data); scene.collection.objects.link(cam)
                cam.location = (%1$f + 22, %2$f + 1, 3); cam.rotation_euler = (math.radians(88), 0, 0)
                bpy.ops.mesh.primitive_plane_add(size=1, location=(%1$f + 3.6, %2$f + 5, 1.6), rotation=(math.pi / 2, 0, 0)); tv = bpy.context.object; tv.name = 'Ecran'; tv.scale = (3.2, 1.8, 1)
                s = bpy.data.materials.new('Ecran'); s.blendermine_view = 'SCREEN'; s.blendermine_view_camera = cam; s.blendermine_view_rate = 15; tv.data.materials.append(s)
                """, ox, oy));
        sleep(1000);
        closeBlender();
        teleport(x, y, z, 180, 0);
        int before = get(() -> blendermine.client.render.Views.INSTANCE.made);
        sleep(5000);
        int made = get(() -> blendermine.client.render.Views.INSTANCE.made) - before;
        shot("views_01");
        log("pictures in 5 s: " + made + ", " + get(() -> blendermine.client.render.Views.INSTANCE.cost) + " ms each, fps " + mc.getFps());
        check("mirrors and screens are drawn", made > 30);
        double[] left = WaterScenarios.color(0.45, 0.45), right = WaterScenarios.color(0.55, 0.45), screen = WaterScenarios.color(0.79, 0.47);
        log(String.format(Locale.ROOT, "mirror left %.0f %.0f %.0f, right %.0f %.0f %.0f, screen %.0f %.0f %.0f", left[0], left[1], left[2], right[0], right[1], right[2], screen[0], screen[1], screen[2]));
        check("the mirror shows what is behind the player, the red wall on the left", left[0] > 2 * left[2] && right[2] > 1.3 * right[0]);
        check("the screen shows the gold that its camera sees", screen[0] > 150 && screen[1] > 110 && screen[2] < 0.7 * screen[0]);
        int with = steady("with a mirror and a screen");
        check("the picture of the game is as steady with them (" + with + ") as without (" + alone + ")", with <= Math.max(8, 2 * alone + 4));
        teleport(x + 3.6, y, z - 1, 180, 5);
        sleep(2000);
        shot("views_02_player");
        command(String.format("fill %d %d %d %d %d %d diamond_block", x + 20, y, z - 14, x + 24, y + 4, z - 10));
        sleep(1500);
        double[] live = WaterScenarios.color(0.5, 0.45);
        shot("views_03_live");
        log(String.format(Locale.ROOT, "screen %.0f %.0f %.0f", live[0], live[1], live[2]));
        check("live: the gold has become diamond", live[2] > live[0]);
        teleport(x + 1.5, y, z - 20, 180, 5);
        sleep(1500);
        int still = get(() -> blendermine.client.render.Views.INSTANCE.made);
        sleep(1500);
        check("nothing more is drawn when nobody looks", get(() -> blendermine.client.render.Views.INSTANCE.made) == still);
        shot("views_04_away");
        leaveWorld();
    }

    /** The ground on the left of the picture is the same in every frame: nothing flashes, no piece of the world is missing. */
    private static int steady(String what) {
        java.util.List<int[]> frames = new java.util.concurrent.CopyOnWriteArrayList<>();
        client(() -> blendermine.client.BlenderMineClient.drawn = () -> net.minecraft.client.Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int[] points = new int[400];
                for (int i = 0; i < points.length; i++) {
                    int c = image.getPixel((int) (image.getWidth() * (0.01 + i % 20 * 0.0095)), (int) (image.getHeight() * (0.58 + i / 20 * 0.0125)));
                    points[i] = ((c >> 16 & 255) + (c >> 8 & 255) + (c & 255)) / 3;
                }
                frames.add(points);
            }
        }));
        sleep(3000);
        client(() -> blendermine.client.BlenderMineClient.drawn = null);
        sleep(300);
        int worst = 0;
        for (int[] frame : frames) {
            int off = 0;
            for (int i = 0; i < frame.length; i++) {
                int k = i;
                int[] all = frames.stream().mapToInt(f -> f[k]).sorted().toArray();
                off += Math.abs(frame[i] - all[all.length / 2]) > 24 ? 1 : 0;
            }
            worst = Math.max(worst, off);
        }
        java.util.TreeMap<Integer, Integer> counts = new java.util.TreeMap<>();
        int[] where = new int[20];
        for (int[] frame : frames) {
            int off = 0;
            for (int i = 0; i < frame.length; i++) {
                int k = i;
                int[] all = frames.stream().mapToInt(f -> f[k]).sorted().toArray();
                if (Math.abs(frame[i] - all[all.length / 2]) > 24) {
                    off++;
                    where[i / 20]++;
                }
            }
            counts.merge(off, 1, Integer::sum);
        }
        log(what + ": " + frames.size() + " frames, at worst " + worst + " points of 400 differ; how many frames for each count " + counts + ", by row from the horizon " + java.util.Arrays.toString(where));
        return worst;
    }

    // ---------------------------------------------------------------- a creation as a mod of its own

    /** Makes one; {@code b_mod_after} plays it, with nothing else. */
    static void mod() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                scene = bpy.context.scene
                cube = bpy.data.objects['Cube']; cube.location = (0, 0, 0.5); cube.scale = (0.5, 0.5, 0.5); cube.name = 'Socle'
                m = bpy.data.materials.new('Bleu'); m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (0.05, 0.2, 0.9, 1); cube.data.materials.clear(); cube.data.materials.append(m)
                bpy.ops.rigidbody.world_add()
                bpy.ops.mesh.primitive_uv_sphere_add(radius=0.3, location=(0.9, 0, 3)); ball = bpy.context.object; ball.name = 'Boule'
                bpy.ops.rigidbody.object_add(type='ACTIVE'); ball.rigid_body.collision_shape = 'SPHERE'
                g = bpy.data.materials.new('Or'); s = g.node_tree.nodes['Principled BSDF']; s.inputs['Base Color'].default_value = (1, 0.6, 0.1, 1); s.inputs['Metallic'].default_value = 1; ball.data.materials.append(g)
                cube.keyframe_insert('rotation_euler', frame=1); cube.rotation_euler.z = 3; cube.keyframe_insert('rotation_euler', frame=100)
                scene.frame_end = 100
                scene.blendermine_item = True; scene.blendermine_recipe.slot_4 = 'minecraft:diamond'; scene.blendermine_item_count = 2
                """);
        closeBlender();
        var entry = scene().entry();
        command("blendermine rename " + entry.id() + " Éléphant d'or");
        sleep(500);
        java.nio.file.Path folder = java.nio.file.Path.of("blendermine", "mods");
        if (java.nio.file.Files.exists(folder)) {
            try (var files = java.nio.file.Files.list(folder)) {
                files.forEach(file -> file.toFile().delete());
            }
        }
        command("blendermine mod " + entry.id());
        java.nio.file.Path file = folder.resolve("elephant-d-or-1.0.0.jar");
        check("the mod is made", until(30, () -> java.nio.file.Files.exists(file)));
        try (var zip = new java.util.zip.ZipFile(file.toFile())) {
            var names = zip.stream().map(java.util.zip.ZipEntry::getName).toList();
            log(java.nio.file.Files.size(file) + " bytes: " + names);
            check("with Blenmine inside", names.stream().anyMatch(name -> name.startsWith("META-INF/jars/blendermine-")));
            check("without the project", names.stream().noneMatch(name -> name.endsWith(".blend")));
        }
        leaveWorld();
    }

    /** The mod alone, in a game without Blender (see {@code prodClient -PbmMods}). */
    static void modAfter() throws Exception {
        var creation = blendermine.Creations.all().stream().findFirst().orElse(null);
        check("the creation is there", creation != null);
        check("Blenmine is only inside", blendermine.Creations.alone());
        check("there is no Blender", !blendermine.core.client.Installation.present(mc.gameDirectory.toPath()));
        newWorld();
        command("execute as @p run give @s " + creation.id + " 2");
        sleep(1000);
        check("its item can be given", get(() -> mc.player.getInventory().countItem(creation.item)) == 2);
        check("its recipe is known", server(level -> level.getServer().getRecipeManager().getRecipes().stream().anyMatch(r -> r.id().identifier().getNamespace().equals(creation.id.getNamespace()))));
        var feet = get(() -> mc.player.blockPosition());
        var ground = feet.offset(0, -1, -4);
        teleport(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 180, 15);
        sleep(500);
        shot("mod_01_item");
        client(() -> mc.gameMode.useItemOn(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(ground).add(0, 0.5, 0), net.minecraft.core.Direction.UP, ground, false)));
        check("the scene is placed", until(15, () -> studio() != null && studio().scenes().size() == 1 && studio().scenes().iterator().next().model() != null));
        String id = get(() -> studio().scenes().iterator().next().entry().id());
        check("its physics works", until(10, () -> physics().place(id, "Boule") != null && physics().place(id, "Boule")[1] < ground.getY() + 1.6));
        check("its animation too", get(() -> studio().scenes().iterator().next().model().animation() != null));
        sleep(1000);
        shot("mod_02_placed");
        key(InputConstants.KEY_F8);
        sleep(1500);
        check("F8 does nothing", mc.gui.screen() == null);
        leaveWorld();
        openWorld();
        check("it is still there after", until(30, () -> studio() != null && studio().scenes().size() == 1 && studio().scenes().iterator().next().model() != null));
        leaveWorld();
    }

    // ---------------------------------------------------------------- everything in one file

    /** The complete jar, on a computer that has no Blender for it (see {@code prodClient -PbmMods -PbmRuntimes}). */
    static void bundle() throws Exception {
        check("the jar has a Blender", blendermine.core.client.Bundle.available());
        check("it is not unpacked yet", !blendermine.core.client.Bundle.ready());
        newWorld();
        java.nio.file.Path folder = blendermine.core.client.Bundle.folder();
        // F8, F9 and a command: each asks, and a no writes nothing
        int scenes = studio() == null ? 0 : studio().scenes().size();
        key(InputConstants.KEY_F8);
        check("F8 asks first", until(20, () -> mc.gui.screen() instanceof InstallScreen));
        sleep(700);
        shot("bundle_00_question");
        int scale = mc.options.guiScale().get();
        client(() -> mc.options.guiScale().set(4));
        sleep(700);
        shot("bundle_00_question_large");
        client(() -> mc.options.guiScale().set(scale));
        sleep(500);
        key(InputConstants.KEY_ESCAPE);
        check("Escape is a no", until(5, () -> mc.gui.screen() == null));
        sleep(1500);
        check("no scene is left behind", studio().scenes().size() == scenes && studio().phase() == blendermine.core.client.Studio.Phase.OFF);
        shot("bundle_00_refused");
        key(InputConstants.KEY_F9);
        check("F9 asks too", until(10, () -> mc.gui.screen() instanceof InstallScreen));
        client(() -> ((InstallScreen) mc.gui.screen()).choose(false));
        sleep(500);
        check("F9 is off again", !blendermine.client.render.GameView.INSTANCE.wanted());
        chatCommand("blendermine new Caisse");
        check("a command asks too", until(10, () -> mc.gui.screen() instanceof InstallScreen));
        client(() -> ((InstallScreen) mc.gui.screen()).choose(false));
        sleep(500);
        chatCommand("blendermine delete Caisse");
        chatCommand("blendermine install");
        sleep(1500);
        shot("bundle_00_command");
        check("nothing was written", !java.nio.file.Files.exists(folder) && !blendermine.core.client.Bundle.busy());
        key(InputConstants.KEY_F8);
        check("F8 asks again", until(20, () -> mc.gui.screen() instanceof InstallScreen));
        long start = System.currentTimeMillis();
        client(() -> ((InstallScreen) mc.gui.screen()).choose(true));
        check("a yes unpacks it", until(20, () -> blendermine.core.client.Bundle.busy()));
        sleep(3000);
        shot("bundle_01_unpacking");
        check("it is unpacked", until(400, () -> blendermine.core.client.Bundle.ready()));
        log("unpacked in " + (System.currentTimeMillis() - start) / 1000 + " s");
        check("Blender opens by itself after", until(120, () -> studio() != null && studio().ready() && scene().live()));
        check("with its cube", until(30, () -> scene().model() != null && scene().model().mesh("Cube") != null));
        log("ready after " + (System.currentTimeMillis() - start) / 1000 + " s");
        double bright = 0;
        for (int i = 0; i < 60 && bright < 45; i++) { // the first time, Blender prepares its shaders
            sleep(500);
            double[] c = WaterScenarios.color(0.2, 0.75);
            bright = Math.max(c[0], Math.max(c[1], c[2]));
        }
        log("drawn after " + (System.currentTimeMillis() - start) / 1000 + " s, " + bright);
        shot("bundle_02_blender");
        check("Blender is seen", bright >= 45);
        back();
        sleep(1000);
        chatCommand("blendermine install");
        sleep(1500);
        shot("bundle_03_where");
        check("it is where the question said", java.nio.file.Files.isRegularFile(folder.resolve("blendermine-blender.exe")));
        leaveWorld();
    }

    /** The jar for CurseForge, where nothing is installed yet; {@code -Dblendermine.archive} is what the player downloads. */
    static void fetch() throws Exception {
        check("it is the CurseForge edition", blendermine.core.client.Edition.bare() && blendermine.core.client.Edition.asks());
        for (String name : java.util.List.of("core/client/Unpacker", "core/script/PythonBox", "server/ModExport")) {
            check("nothing that makes programs: " + name, BigScenarios.class.getResource("/blendermine/" + name + ".class") == null);
        }
        check("no Blender in it", !blendermine.core.client.Bundle.available() && BigScenarios.class.getResource("/blendermine/runtime/blender.zip") == null);
        java.nio.file.Path folder = blendermine.core.client.Installation.runtimes(), archive = java.nio.file.Path.of(System.getProperty("blendermine.archive"));
        check("the archive has the name that the mod says", archive.getFileName().toString().equals(blendermine.core.client.Edition.file()));
        newWorld();
        key(InputConstants.KEY_F8);
        check("F8 says what is missing", until(20, () -> mc.gui.screen() instanceof FetchScreen));
        sleep(700);
        shot("fetch_00_question");
        int scale = mc.options.guiScale().get();
        client(() -> mc.options.guiScale().set(4));
        client(() -> ((FetchScreen) mc.gui.screen()).look());
        sleep(700);
        shot("fetch_01_missing_large");
        check("it is not there yet", mc.gui.screen() instanceof FetchScreen);
        String language = mc.getLanguageManager().getSelected();
        client(() -> {
            mc.options.guiScale().set(scale);
            mc.getLanguageManager().setSelected("fr_fr");
            mc.getLanguageManager().onResourceManagerReload(mc.getResourceManager());
        });
        client(() -> ((FetchScreen) mc.gui.screen()).look());
        sleep(700);
        shot("fetch_02_french");
        client(() -> {
            mc.getLanguageManager().setSelected(language);
            mc.getLanguageManager().onResourceManagerReload(mc.getResourceManager());
        });
        key(InputConstants.KEY_ESCAPE);
        check("Escape is a no", until(5, () -> mc.gui.screen() == null));
        sleep(500);
        key(InputConstants.KEY_F9);
        check("F9 says it too", until(10, () -> mc.gui.screen() instanceof FetchScreen));
        key(InputConstants.KEY_ESCAPE);
        sleep(500);
        check("F9 is off again", !blendermine.client.render.GameView.INSTANCE.wanted());
        chatCommand("blenmine install");
        sleep(1200);
        shot("fetch_03_command");
        try (var files = java.nio.file.Files.list(folder)) {
            check("the mod wrote nothing there", files.findAny().isEmpty());
        }
        key(InputConstants.KEY_F8);
        check("F8 says it again", until(10, () -> mc.gui.screen() instanceof FetchScreen));
        String link = blendermine.core.client.Edition.link();
        check("the link is the archive itself: " + link, link.startsWith("https://") && link.endsWith("/" + blendermine.core.client.Edition.file()));
        client(() -> mc.gui.screen().children().stream().filter(one -> one instanceof net.minecraft.client.gui.components.Button).map(one -> (net.minecraft.client.gui.components.Button) one)
                .filter(button -> button.getMessage().getString().equals("Download")).findFirst().orElseThrow().onPress(null));
        check("the address is shown before the browser opens", until(5, () -> mc.gui.screen() instanceof net.minecraft.client.gui.screens.ConfirmLinkScreen));
        sleep(500);
        shot("fetch_06_link");
        key(InputConstants.KEY_ESCAPE);
        check("then back", until(5, () -> mc.gui.screen() instanceof FetchScreen));
        // what the player does with Explorer, in a folder of the name of the archive; first the worst order: the program and the last file
        java.nio.file.Path by = folder.resolve(archive.getFileName().toString().replace(".zip", ""));
        for (boolean first : new boolean[] {true, false}) {
            try (var zip = new java.util.zip.ZipInputStream(new java.io.BufferedInputStream(java.nio.file.Files.newInputStream(archive)))) {
                for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    if (first != (entry.getName().endsWith("/blendermine-blender.exe") || entry.getName().endsWith("/blendermine-runtime.json"))) {
                        continue;
                    }
                    java.nio.file.Path file = by.resolve(entry.getName());
                    java.nio.file.Files.createDirectories(file.getParent());
                    java.nio.file.Files.copy(zip, file);
                }
            }
            if (first) {
                sleep(5000);
                check("half of it is not enough", mc.gui.screen() instanceof FetchScreen);
            }
        }
        check("the game sees it by itself", until(10, () -> !(mc.gui.screen() instanceof FetchScreen)));
        check("Blender opens", until(120, () -> studio() != null && studio().ready() && scene().live()));
        check("with its cube", until(30, () -> scene().model() != null && scene().model().mesh("Cube") != null));
        double bright = 0;
        for (int i = 0; i < 60 && bright < 45; i++) {
            sleep(500);
            double[] c = WaterScenarios.color(0.2, 0.75);
            bright = Math.max(c[0], Math.max(c[1], c[2]));
        }
        shot("fetch_04_blender");
        check("Blender is seen", bright >= 45);
        back();
        sleep(1000);
        chatCommand("blenmine mod \"" + studio().scenes().iterator().next().entry().name() + "\"");
        sleep(1500);
        shot("fetch_05_no_mod");
        java.nio.file.Path mods = mc.gameDirectory.toPath().resolve("blendermine/mods");
        long recent = System.currentTimeMillis() - 120_000;
        if (java.nio.file.Files.isDirectory(mods)) {
            try (var files = java.nio.file.Files.list(mods)) {
                check("no mod is made", files.noneMatch(file -> file.toFile().lastModified() > recent));
            }
        }
        leaveWorld();
    }

    /** After {@code h_mod}: its world, on a computer where the Blender of the complete jar is not installed yet. */
    static void bundleScripts() throws Exception {
        java.nio.file.Path folder = blendermine.core.client.Bundle.folder();
        check("Blender is not installed", blendermine.core.client.Bundle.waits());
        openWorld();
        check("the scene is there", until(30, () -> !studio().scenes().isEmpty() && studio().scenes().iterator().next().model() != null));
        sleep(6000);
        shot("bundle_10_scripts_wait");
        check("its scripts install nothing", !java.nio.file.Files.exists(folder) && !blendermine.core.client.Bundle.busy());
        check("they have not moved anything", WorldScenes.get().scenes().stream().noneMatch(entry -> LargeScenarios.moved(entry.id())));
        chatCommand("blendermine install confirm"); // what the link of the chat leads to
        check("the command installs it", until(20, () -> blendermine.core.client.Bundle.busy()));
        check("it is installed", until(400, () -> blendermine.core.client.Bundle.ready()));
        check("then the scripts run", until(60, () -> WorldScenes.get().scenes().stream().anyMatch(entry -> LargeScenarios.moved(entry.id()))));
        sleep(1500);
        shot("bundle_11_scripts_run");
        leaveWorld();
    }
}
