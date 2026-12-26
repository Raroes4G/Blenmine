package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.PhotoMode;
import blendermine.client.Ropes;
import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

/** What came with 0.10.0. With -PbmArgs="--python .../blender/tests/remote.py". */
final class EasyScenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    private EasyScenarios() {}

    private static final String TOOLS = """
            import bpy, math
            import numpy as np
            for o in list(bpy.data.objects):
                if o.type == 'MESH' and not o.get('blendermine_reference'):
                    bpy.data.objects.remove(o)
            def material(name, color=(0.8, 0.8, 0.8), metal=0.0, rough=0.5, **more):
                m = bpy.data.materials.new(name); s = m.node_tree.nodes['Principled BSDF']
                s.inputs['Base Color'].default_value = (*color, 1); s.inputs['Metallic'].default_value = metal; s.inputs['Roughness'].default_value = rough
                for k, v in more.items():
                    s.inputs[k.replace('_', ' ')].default_value = v
                return m
            def ball(x, m, y=0, z=1.05, r=0.9):
                bpy.ops.mesh.primitive_uv_sphere_add(radius=r, segments=48, ring_count=24, location=(x, y, z)); o = bpy.context.object
                bpy.ops.object.shade_smooth(); o.name = m.name; o.data.materials.append(m); return o
            def box(name, at, size, m=None):
                bpy.ops.mesh.primitive_cube_add(size=1, location=at, scale=size); o = bpy.context.object; o.name = name
                bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
                if m: o.data.materials.append(m)
                return o
            """;

    /** Brushed metal, films as thin as a soap bubble, soft shadows, the light behind glass and through a grid. */
    static void light() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                STEEL = (0.75, 0.76, 0.8)
                ball(-8, material('Rond', STEEL, 1, 0.35)); ball(-6, material('Brosse', STEEL, 1, 0.35, Anisotropic=0.9))
                ball(-4, material('Brosse tourne', STEEL, 1, 0.35, Anisotropic=0.9, Anisotropic_Rotation=0.25))
                bpy.ops.mesh.primitive_cylinder_add(radius=0.9, depth=0.3, vertices=64, location=(-2, 0, 1.05), rotation=(math.radians(90), 0, 0)); o = bpy.context.object
                o.name = 'Casserole'; o.data.materials.append(material('Casserole', STEEL, 1, 0.3, Anisotropic=0.9))
                ball(0, material('Acier film 300', STEEL, 1, 0.15, Thin_Film_Thickness=300.0, Thin_Film_IOR=1.8))
                ball(2, material('Acier film 500', STEEL, 1, 0.15, Thin_Film_Thickness=500.0, Thin_Film_IOR=1.8))
                ball(4, material('Bulle', (1, 1, 1), 0, 0.0, Transmission_Weight=1.0, IOR=1.0, Thin_Film_Thickness=450.0, Thin_Film_IOR=1.33))
                m = material('Essence', (0.01, 0.01, 0.01), 0, 0.08, Thin_Film_IOR=1.4); t = m.node_tree
                noise = t.nodes.new('ShaderNodeTexNoise'); noise.inputs['Scale'].default_value = 2.5; r = t.nodes.new('ShaderNodeMapRange')
                r.inputs['To Min'].default_value = 100; r.inputs['To Max'].default_value = 900; r.inputs['From Min'].default_value = 0.3; r.inputs['From Max'].default_value = 0.7
                t.links.new(noise.outputs[0], r.inputs['Value']); t.links.new(r.outputs[0], t.nodes['Principled BSDF'].inputs['Thin Film Thickness'])
                ball(6, m)
                # over the ground, for the shadows
                n = 128; v, u = np.mgrid[0:n, 0:n] / n; one = np.ones((n, n)); holes = (np.hypot(u * 4 % 1 - 0.5, v * 4 % 1 - 0.5) > 0.32).astype(float)
                i = bpy.data.images.new('trous', n, n, alpha=True); i.pixels.foreach_set(np.dstack((one * 0.2, one * 0.7, one * 0.3, holes)).astype(np.float32).ravel()); i.update(); i.pack()
                g = material('Grille'); t = g.node_tree; x = t.nodes.new('ShaderNodeTexImage'); x.image = i
                t.links.new(x.outputs['Color'], t.nodes['Principled BSDF'].inputs['Base Color']); t.links.new(x.outputs['Alpha'], t.nodes['Principled BSDF'].inputs['Alpha'])
                wood = material('Bois', (0.4, 0.2, 0.08))
                def plate(name, x, m, z=2.0):
                    bpy.ops.mesh.primitive_plane_add(size=2.4, location=(x, -18, z)); o = bpy.context.object; o.name = name; o.data.materials.append(m)
                plate('Dalle grille', -6, g); plate('Vitre rouge', -2.5, material('Vitre rouge', (1, 0.05, 0.05), 0, 0, Transmission_Weight=1.0))
                plate('Voile', 1, material('Voile', (0.9, 0.9, 0.9), 0, 0.5, Alpha=0.4)); box('Mat', (5, -18, 4), (0.4, 0.4, 8), wood); box('Haut', (9, -18, 7), (2.4, 2.4, 0.3), wood)
                box('Bas', (9, -22, 0.7), (2.4, 2.4, 0.3), wood)
                """);
        check("the oil is painted", FeatureScenarios.waitFor(40, "answer = bpy.data.objects['Essence'].blendermine_texture is not None", "True"::equals));
        sleep(500);
        closeBlender();
        var entry = scene().entry();
        double cx = entry.x(), cy = entry.y(), cz = entry.z();
        int x = (int) Math.floor(cx), y = (int) Math.floor(cy), z = (int) Math.floor(cz);
        command(String.format("fill %d %d %d %d %d %d white_concrete", x - 14, y - 1, z + 10, x + 14, y - 1, z + 34));
        command(String.format("fill %d %d %d %d %d %d red_concrete", x - 14, y, z + 12, x - 1, y + 5, z + 12));
        command("gamemode spectator @a");
        command("time set 3500");
        var oil = get(() -> scene().model().material("Brosse"));
        check("the grain of brushed metal arrives", oil != null && oil.finish().grain() < 0.5F && oil.finish().grainAlong() == 3);
        check("the film arrives", get(() -> scene().model().materials().stream().filter(m -> m.id().startsWith("Essence")).anyMatch(m -> m.finish().film() == 2000 && !m.surface().isEmpty())));
        teleport(cx - 5, cy + 0.1, cz + 5.2, 180, 2);
        sleep(5000);
        shot("easy_01_brushed");
        teleport(cx + 3, cy + 0.1, cz + 5.2, 180, 2);
        sleep(4000);
        shot("easy_02_film");
        teleport(cx + 1, cy + 7, cz + 30, 180, 38);
        sleep(3000);
        shot("easy_03_shadows");
        double[] floor = WaterScenarios.color(0.4, 0.9); // white, in the sun: with a shader pack too
        check(String.format(Locale.ROOT, "the world is there (%.0f %.0f %.0f)", floor[0], floor[1], floor[2]), floor[0] + floor[1] + floor[2] > 330);
        teleport(cx - 3, cy + 3, cz + 24, 180, 35);
        sleep(2000);
        shot("easy_04_glass");
        teleport(cx + 6, cy + 3, cz + 26, 180, 35);
        sleep(2000);
        shot("easy_05_soft");
        log(String.format(Locale.ROOT, "fps %d", mc.getFps()));
        command("gamemode creative @a");
        leaveWorld();
    }

    /** Where an object is drawn now, in the axes of the scene; x, y, z. */
    private static double[] drawn(String key, float partial) {
        var scene = scene() != null ? scene() : studio().scenes().iterator().next(); // without Blender: the only one
        SceneModel model = scene.model();
        SceneModel.Animation a = model.animation();
        float frame = (float) ((mc.level.getGameTime() + (double) partial) / 20 * a.fps % a.frames);
        SceneModel.Instance instance = model.instances().stream().filter(i -> i.key().equals(key)).findFirst().orElseThrow();
        float[] m = new float[16];
        if (scene.motion().drives(key)) {
            scene.motion().matrix(instance, a, partial, frame, m);
        } else if (!a.matrix(key, frame, m)) {
            m = instance.matrix();
        }
        return new double[] {m[3], m[7], m[11]};
    }

    /** What a moving platform carries; ziplines, ropes and the grapple. */
    static void move() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                bpy.ops.rigidbody.world_add()
                scene = bpy.context.scene; scene.frame_start, scene.frame_end = 1, 120; scene.render.fps = 24
                wood, steel = material('Bois', (0.5, 0.25, 0.08)), material('Acier', (0.7, 0.7, 0.75), 1, 0.3)
                p = box('Plateau', (-4, 6, 1.5), (5, 4, 0.3), steel); p.blendermine_solid = True
                for frame, x in ((1, -4), (31, 4), (61, 4), (91, -4), (120, -4)):
                    p.location.x = x; p.keyframe_insert('location', index=0, frame=frame)
                l = box('Monte', (-14, 6, 0.5), (3, 3, 0.3), steel); l.blendermine_solid = True
                for frame, z in ((1, 0.5), (50, 6), (70, 6), (120, 0.5)):
                    l.location.z = z; l.keyframe_insert('location', index=2, frame=frame)
                for name, at in (('Caisse', (-4.8, 6, 2.2)), ('Petite', (-4.8, 6, 3.0)), ('Montee', (-14, 6, 1.2))):
                    c = box(name, at, (1, 1, 1) if name != 'Petite' else (0.6, 0.6, 0.6), wood)
                    bpy.ops.rigidbody.object_add(type='ACTIVE'); c.rigid_body.mass = 20; c.rigid_body.collision_shape = 'BOX'
                n = box('Navette', (-4, 14, 1.5), (4, 4, 0.3), steel); n.blendermine_solid = True
                t = bpy.data.texts.new('Navette.py'); n.blendermine_script = t
                t.write("def on_tick():\\n    x, y, z = obj.start_location\\n    obj.location = (x + 3 * math.sin(time * 1.5), y, z)\\n")
                c = box('Passagere', (-4.5, 14, 2.2), (1, 1, 1), wood); bpy.ops.rigidbody.object_add(type='ACTIVE'); c.rigid_body.mass = 20; c.rigid_body.collision_shape = 'BOX'
                def curve(name, kind, places, how):
                    d = bpy.data.curves.new(name, 'CURVE'); d.dimensions = '3D'; s = d.splines.new(kind)
                    points = s.bezier_points if kind == 'BEZIER' else s.points
                    points.add(len(places) - 1)
                    for q, at in zip(points, places):
                        q.co = at if kind == 'BEZIER' else (*at, 1)
                        if kind == 'BEZIER': q.handle_left_type = q.handle_right_type = 'AUTO'
                    if kind == 'NURBS': s.order_u = 3; s.use_endpoint_u = True
                    o = bpy.data.objects.new(name, d); scene.collection.objects.link(o); o.data.materials.append(steel); o.blendermine_rope = how; return o
                curve('Cable', 'BEZIER', ((8, -2, 11), (8, -16, 6), (8, -30, 4)), 'ZIPLINE')
                curve('Moteur', 'NURBS', ((12, -2, 4), (12, -9, 3.6), (12, -16, 7)), 'ZIPLINE').blendermine_rope_speed = 8
                curve('Corde', 'POLY', ((16, -6, 9), (16, -6, 0.3)), 'ROPE')
                box('Perchoir', (16, -3.2, 8.4), (3, 4.8, 0.4), wood).blendermine_solid = True
                """);
        sleep(1500);
        shot("easy_10_blender");
        closeBlender();
        var entry = scene().entry();
        double cx = entry.x(), cy = entry.y(), cz = entry.z();
        teleport(cx - 5, cy + 3, cz + 8, 180, 12);
        check("the lines are there", until(5, () -> scene().model().extra("ropes") != null && scene().model().extra("ropes").json.getAsJsonArray("ropes").size() == 3));
        chatCommand("blendermine scripts allow " + entry.id()); // written by the test, not in the editor
        // where it is on the platform, as it is drawn, while that goes back and forth
        sleep(6000);
        double[] start = get(() -> new double[] {drawn("Caisse", 0.5F)[0] - drawn("Plateau", 0.5F)[0], drawn("Petite", 0.5F)[0] - drawn("Plateau", 0.5F)[0]});
        double worst = 0, small = 0, lift = 0, farthest = -100, nearest = 100, ridden = 0, shuttle = 0;
        double aboard = get(() -> drawn("Passagere", 0.5F)[0] - drawn("Navette", 0.5F)[0]), first = get(() -> drawn("Navette", 0.5F)[0]);
        for (int i = 0; i < 220; i++) {
            double[] now = get(() -> {
                float t = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
                double[] p = drawn("Plateau", t), c = drawn("Caisse", t), s = drawn("Petite", t), l = drawn("Monte", t), m = drawn("Montee", t),
                        n = drawn("Navette", t), r = drawn("Passagere", t);
                return new double[] {c[0] - p[0], s[0] - p[0], p[0], m[2] - l[2] - 0.65, r[0] - n[0], n[0]};
            });
            worst = Math.max(worst, Math.abs(now[0] - start[0]));
            small = Math.max(small, Math.abs(now[1] - start[1]));
            lift = Math.max(lift, Math.abs(now[3]));
            ridden = Math.max(ridden, Math.abs(now[4] - aboard));
            shuttle = Math.max(shuttle, Math.abs(now[5] - first));
            farthest = Math.max(farthest, now[2]);
            nearest = Math.min(nearest, now[2]);
            if (i == 60 || i == 110) {
                shot("easy_11_platform_" + i);
            }
            sleep(40);
        }
        log(String.format(Locale.ROOT, "the platform went from %.1f to %.1f; the crate slid by %.3f, the one on it by %.3f; over the lift: %.3f", nearest, farthest, worst, small, lift));
        check("what is on the platform goes with it", farthest - nearest > 7 && worst < 0.25 && small < 0.25);
        check("and the lift carries too", lift < 0.25);
        log(String.format(Locale.ROOT, "the one with a script moved by %.2f; its crate slid by %.3f", shuttle, ridden));
        check("so does what a script moves", shuttle > 2 && ridden < 0.3);

        // down the cable, in survival: no harm
        command("execute as @p run gamemode survival");
        command(String.format("fill %d %d %d %d %d %d stone", (int) cx + 7, (int) cy + 7, (int) cz + 1, (int) cx + 9, (int) cy + 7, (int) cz + 3));
        teleport(cx + 8, cy + 8, cz + 1.8, 0, -45);
        shot("easy_12_cable");
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("one takes hold of the zipline", until(2, () -> Ropes.along() >= 0));
        sleep(900);
        shot("easy_13_sliding");
        double[] fastest = new double[1];
        check("it goes down to its end", until(12, () -> {
            fastest[0] = Math.max(fastest[0], mc.player.getDeltaMovement().length() * 20);
            return !Ropes.holding();
        }));
        sleep(1200);
        Vec3 end = at();
        log(String.format(Locale.ROOT, "let go at %.1f %.1f %.1f, %.1f blocks a second at most, health %.1f", end.x - cx, end.y - cy, end.z - cz, fastest[0], mc.player.getHealth()));
        check("far from where one started", end.z - cz > 25 && fastest[0] > 5);
        check("without a scratch", get(() -> mc.player.getHealth()) >= 19.5F);
        // one with a motor, uphill
        teleport(cx + 12, cy, cz + 3, 0, -60);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("one takes hold of the other", until(2, () -> Ropes.along() >= 0));
        double[] high = new double[1];
        check("its motor goes uphill", until(12, () -> {
            high[0] = Math.max(high[0], mc.player.getY() - cy);
            return !Ropes.holding();
        }) && high[0] > 4);
        sleep(1500);
        // up the rope
        teleport(cx + 16, cy, cz + 7.2, 180, 0);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("one takes hold of the rope", until(2, () -> Ropes.along() >= 0));
        press(InputConstants.KEY_W, true);
        sleep(1800);
        shot("easy_14_climbing");
        boolean up = until(8, () -> !Ropes.holding());
        press(InputConstants.KEY_W, false);
        sleep(600);
        Vec3 top = at();
        log(String.format(Locale.ROOT, "at the top: %.2f %.2f %.2f", top.x - cx, top.y - cy, top.z - cz));
        shot("easy_15_top");
        check("up to what it hangs from", up && top.y - cy > 8.4);
        // the grapple
        command(String.format("fill %d %d %d %d %d %d stone", (int) cx - 2, (int) cy + 14, (int) cz + 20, (int) cx + 2, (int) cy + 14, (int) cz + 24));
        command("clear @p");
        command("execute as @p run gamemode creative");
        chatCommand("blendermine grapple");
        sleep(500);
        command("execute as @p run gamemode survival");
        teleport(cx, cy, cz + 14, 0, -58);
        check("a grapple is in the hand", get(() -> blendermine.server.Holding.isGrapple(mc.player.getMainHandItem())));
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("it holds", until(2, () -> Ropes.hook() != null));
        press(InputConstants.KEY_SPACE, true);
        sleep(900);
        shot("easy_16_grapple");
        check("it pulls one up", until(4, () -> mc.player.getY() > cy + 9));
        press(InputConstants.KEY_SPACE, false);
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK));
        sleep(700);
        shot("easy_17_hanging");
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON));
        double low = get(() -> mc.player.getY());
        press(InputConstants.KEY_LSHIFT, true);
        sleep(1500);
        press(InputConstants.KEY_LSHIFT, false);
        check("sneaking lets one down", get(() -> mc.player.getY()) < low - 2);
        check("the server agrees", server(level -> level.players().getFirst().position().y) - at().y < 0.5);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("and a click lets go", until(2, () -> !Ropes.holding()));
        sleep(1500);
        log("health " + get(() -> mc.player.getHealth()));
        command("execute as @p run gamemode creative");
        leaveWorld();
    }

    /** Zones of ambience: another sky, fog, light, colours and music inside of a box, little by little. */
    static void zones() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                import os, wave, struct, tempfile
                scene = bpy.context.scene
                path = os.path.join(tempfile.gettempdir(), 'bm_zone.wav')
                with wave.open(path, 'wb') as w:
                    w.setnchannels(1); w.setsampwidth(2); w.setframerate(22050)
                    w.writeframes(b''.join(struct.pack('<h', int(9000 * math.sin(i * 0.06))) for i in range(22050 * 3)))
                def zone(name, at, half, **settings):
                    o = bpy.data.objects.new(name, None); o.empty_display_type, o.empty_display_size = 'CUBE', half; scene.collection.objects.link(o); o.location = at
                    z = o.blendermine_zone; z.on = True
                    for k, v in settings.items(): setattr(z, k, v)
                    return o
                zone('Brume', (0, -40, 4), 10, sky='COLOR', sky_color=(0.6, 0.0, 0.0), fog=True, fog_color=(0.6, 0.0, 0.0), fog_start=1, fog_end=14, fade=4,
                     sound=bpy.data.sounds.load(path), volume=0.3)
                zone('Gris', (30, -40, 4), 10, grade=True, saturation=0.0, contrast=1.2, exposure=-0.5, light=True, light_power=0.2, fade=2)
                world = scene.world or bpy.data.worlds.new('W'); scene.world = world; world.use_nodes = True
                world.node_tree.nodes['Background'].inputs['Color'].default_value = (0.0, 1.0, 0.2, 1.0)
                m = box('Monde', (-30, -40, 4), (20, 20, 20)); m.blendermine_zone.sky = 'WORLD'; m.blendermine_zone.fade = 6; m.blendermine_zone.on = True
                """);
        check("the World is rendered for its zone", FeatureScenarios.waitFor(40, "import blendermine_bridge.ambiance as a\nanswer = a._sky['result'] is not None", "True"::equals));
        sleep(500);
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        check("a zone is not an object of the world", get(() -> scene().model().instances().stream().noneMatch(i -> i.key().contains("Monde"))));
        command("gamemode spectator @a");
        teleport(x, y + 2, z + 10, 180, -20);
        sleep(1000);
        double[] sky = WaterScenarios.color(0.5, 0.2);
        shot("easy_20_outside");
        check("there is a sky", sky[2] > 60);
        teleport(x, y + 2, z + 31.5, 180, -20);
        sleep(700);
        double[] edge = WaterScenarios.color(0.5, 0.2);
        float some = get(blendermine.client.render.Zones::much);
        shot("easy_21_edge");
        teleport(x, y + 2, z + 40, 180, -5);
        sleep(700);
        double[] red = WaterScenarios.color(0.5, 0.2);
        shot("easy_22_fog");
        log(String.format(Locale.ROOT, "sky %.0f %.0f %.0f, on the edge (%.2f) %.0f %.0f %.0f, inside %.0f %.0f %.0f", sky[0], sky[1], sky[2], some, edge[0], edge[1], edge[2], red[0], red[1], red[2]));
        check("the sky is red inside", red[0] > 2 * red[2] && sky[2] > sky[0]);
        check("half way on its edge", some > 0.02 && some < 0.98 && edge[2] < sky[2] && edge[2] > red[2]);
        check("its music is heard", get(blendermine.client.render.SceneSounds::playing) == 1);
        teleport(x + 30, y + 2, z + 40, 180, 10);
        sleep(700);
        double[] grey = WaterScenarios.color(0.5, 0.8);
        shot("easy_23_grey");
        log(String.format(Locale.ROOT, "grass %.0f %.0f %.0f", grey[0], grey[1], grey[2]));
        check("no colour is left in the other", Math.abs(grey[0] - grey[1]) < 5 && Math.abs(grey[1] - grey[2]) < 5);
        check("and the music is over", get(blendermine.client.render.SceneSounds::playing) == 0);
        teleport(x - 30, y + 2, z + 40, 180, -20);
        sleep(700);
        double[] green = WaterScenarios.color(0.5, 0.2);
        shot("easy_24_world");
        check("the sky of the third is the World", green[1] > 1.5 * green[0] && green[1] > 1.3 * green[2]);
        teleport(x - 30, y + 2, z + 32, 180, -20);
        sleep(700);
        shot("easy_25_world_edge");
        teleport(x, y + 2, z + 10, 180, -20);
        sleep(700);
        double[] after = WaterScenarios.color(0.5, 0.2);
        check("outside, all is as before", Math.abs(after[0] - sky[0]) + Math.abs(after[1] - sky[1]) + Math.abs(after[2] - sky[2]) < 25);
        command("gamemode creative @a");
        leaveWorld();
    }

    /** The photo mode: the game stands still, the lens blurs, a photo is taken; then Cycles renders the same view. */
    static void photo() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                ball(0, material('Or', (1.0, 0.6, 0.15), 1, 0.15)); ball(-3, material('Rouge', (0.7, 0.02, 0.02), 0, 0.3), y=4); ball(3, material('Verre', (1, 1, 1), 0, 0, Transmission_Weight=1.0), y=-3)
                """);
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        command(String.format("fill %d %d %d %d %d %d oak_log", (int) x - 8, (int) y, (int) z - 12, (int) x - 6, (int) y + 5, (int) z - 10));
        command(String.format("setblock %d %d %d lantern", (int) x + 2, (int) y, (int) z + 1));
        teleport(x + 1, y, z + 6, 170, 5);
        sleep(1500);
        key(InputConstants.KEY_F12);
        check("the photo mode opens", until(3, () -> mc.gui.screen() instanceof blendermine.client.screen.PhotoScreen && mc.isPaused()));
        client(() -> PhotoMode.look(new Vec3(x + 2.5, y + 1.6, z + 6.5), 160, 6));
        sleep(700);
        shot("easy_30_photo");
        double[] sharp = WaterScenarios.color(0.5, 0.5);
        client(() -> {
            PhotoMode.fov = 32;
            PhotoMode.aperture = 0.4;
            PhotoMode.focusAt(0.5, 0.5);
        });
        sleep(700);
        double focus = get(() -> PhotoMode.focus);
        log(String.format(Locale.ROOT, "the focus is at %.2f", focus));
        shot("easy_31_blur");
        check("the focus goes to what is in the middle", focus > 1 && focus < 60);
        press(InputConstants.KEY_W, true);
        sleep(500);
        press(InputConstants.KEY_W, false);
        client(() -> PhotoMode.look(new Vec3(x + 2.5, y + 1.6, z + 6.5), 157, 6));
        client(() -> PhotoMode.focusAt(0.5, 0.55));
        sleep(500);
        shot("easy_32_gold");
        key(InputConstants.KEY_RETURN);
        check("the photo is a file", until(5, () -> PhotoMode.lastFile.equals("game")));
        client(() -> {
            PhotoMode.samples = 24;
            PhotoMode.lastFile = "";
            PhotoMode.render();
        });
        long begin = System.currentTimeMillis();
        boolean done = until(170, () -> !PhotoMode.busy());
        sleep(500);
        String file = get(() -> PhotoMode.lastFile);
        log("Cycles: " + (System.currentTimeMillis() - begin) / 1000 + " s, " + file + " " + get(() -> PhotoMode.status().getString()));
        shot("easy_33_done");
        check("Cycles made the photo", done && file.endsWith(".png") && java.nio.file.Files.size(java.nio.file.Path.of(file)) > 100_000);
        if (file.endsWith(".png")) {
            java.nio.file.Files.copy(java.nio.file.Path.of(file), mc.gameDirectory.toPath().resolve("screenshots").resolve("bm_easy_34_cycles.png"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        String left = FeatureScenarios.ask("answer = '%d %d %d' % (len(bpy.data.scenes), len([w for w in bpy.data.worlds if 'photo' in w.name]), len([c for c in bpy.data.cameras if 'photo' in c.name]))", 10);
        check("nothing of it stays in the project: " + left, left.equals("1 0 0"));
        check("nor is anything unsaved", !studio().unsaved());
        key(InputConstants.KEY_F12);
        check("it closes", until(3, () -> mc.gui.screen() == null && !mc.isPaused()));
        sleep(500);
        shot("easy_35_after");
        leaveWorld();
    }

    private static java.util.List<String> names() {
        return get(() -> studio().scenes().stream().map(s -> s.entry().name()).sorted().toList());
    }

    /** The menu of the scenes: their portraits, what they cost, and the buttons. */
    static void menu() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                bpy.ops.mesh.primitive_monkey_add(size=2.5, location=(0, 0, 1.4)); o = bpy.context.object; o.name = 'Suzanne'
                m = o.modifiers.new('Subsurf', 'SUBSURF'); m.levels = 4; bpy.ops.object.shade_smooth(); o.data.materials.append(material('Or', (1.0, 0.6, 0.15), 1, 0.2))
                for i, (c, x) in enumerate((((0.8, 0.05, 0.05), -2.4), ((0.05, 0.3, 0.8), 2.4))):
                    box('Colonne %d' % i, (x, 0, 1.2), (0.6, 0.6, 2.4), material('Colonne %d' % i, c))
                """);
        sleep(3000);
        closeBlender();
        var first = scene().entry();
        chatCommand("blendermine rename " + first.id() + " Statue");
        chatCommand("blendermine duplicate " + first.id());
        check("the copy is there", until(8, () -> studio().scenes().size() == 2));
        String second = get(() -> studio().scenes().stream().map(s -> s.entry().id()).filter(id -> !id.equals(first.id())).findFirst().orElse(""));
        chatCommand("blendermine rename " + second + " Petite statue");
        chatCommand("blendermine scale " + second + " 0.4");
        command("execute as @p run tp @s ~3000 ~ ~"); // both are far: their portraits come all the same
        sleep(1500);
        check("the scenes are not there any more", until(8, () -> studio().scenes().stream().allMatch(s -> s.model() == null || s.live())));
        press(InputConstants.KEY_LSHIFT, true);
        sleep(200);
        key(InputConstants.KEY_F8);
        press(InputConstants.KEY_LSHIFT, false);
        check("the menu opens", until(3, () -> mc.gui.screen() instanceof blendermine.client.screen.ScenesScreen));
        check("each has its portrait", until(25, () -> blendermine.client.SceneInfos.of(first.id()).painted > 0.15 && blendermine.client.SceneInfos.of(second).painted > 0.15));
        sleep(300);
        shot("easy_40_menu");
        key(InputConstants.KEY_ESCAPE);
        teleport(first.x() + 1, first.y(), first.z() + 6, 180, 5);
        sleep(2500);
        press(InputConstants.KEY_LSHIFT, true);
        sleep(200);
        key(InputConstants.KEY_F8);
        press(InputConstants.KEY_LSHIFT, false);
        until(3, () -> mc.gui.screen() instanceof blendermine.client.screen.ScenesScreen);
        int limit = get(() -> mc.options.framerateLimit().get());
        client(() -> blendermine.client.SceneInfos.measure(java.util.List.of(first.id(), second)));
        sleep(1500);
        shot("easy_41_measuring");
        check("both are measured", until(60, () -> !blendermine.client.SceneInfos.measuring()));
        double cost = get(() -> blendermine.client.SceneInfos.of(first.id()).cost);
        long triangles = get(() -> blendermine.client.SceneInfos.of(first.id()).weight.triangles());
        client(() -> blendermine.client.screen.ScenesScreen.choose(first.id()));
        sleep(500);
        shot("easy_42_cost");
        log(String.format(Locale.ROOT, "the statue: %d triangles, %.2f ms a frame; the other: %.2f ms", triangles, cost, get(() -> blendermine.client.SceneInfos.of(second).cost)));
        check("the large one costs something, and has advice about its triangles", cost > 0.05 && triangles > 200_000 
                && get(() -> blendermine.client.SceneInfos.of(first.id()).weight.advice()) == blendermine.core.scene.Weight.Advice.TRIANGLES);
        check("the frame rate has its limit again", get(() -> mc.options.framerateLimit().get()) == limit);
        // the buttons, as a hand would
        tap("hide");
        check("it is hidden", until(5, () -> studio().scene(first.id()).entry().hidden()));
        sleep(300);
        tap("show");
        check("and shown again", until(5, () -> !studio().scene(first.id()).entry().hidden()));
        tap("delete");
        sleep(300);
        check("nothing goes at the first click", names().size() == 2);
        tap("delete.sure");
        check("it goes at the second", until(5, () -> studio().scenes().size() == 1));
        sleep(500);
        shot("easy_43_one_left");
        tap("place");
        check("the tool has the other at hand", until(3, () -> mc.gui.screen() == null && blendermine.client.PlaceTool.INSTANCE.active()));
        client(() -> blendermine.client.PlaceTool.INSTANCE.cancel(studio()));
        leaveWorld();
    }

    /** Clicks on the button of the screen that says so. */
    private static void tap(String text) {
        double[] at = get(() -> {
            for (var child : mc.gui.screen().children()) {
                if (child instanceof net.minecraft.client.gui.components.Button button && button.getMessage().getString().equals(net.minecraft.network.chat.Component.translatable("blendermine.scenes." + text).getString())) {
                    double scale = mc.getWindow().getGuiScale() * mc.getWindow().getScreenWidth() / mc.getWindow().getWidth();
                    return new double[] {(button.getX() + button.getWidth() / 2.0) * scale, (button.getY() + 10) * scale};
                }
            }
            return null;
        });
        check("there is a button " + text, at != null);
        client(() -> mc.mouseHandler.onMove(mc.getWindow().handle(), at[0], at[1], 1, 0));
        button(InputConstants.MOUSE_BUTTON_LEFT);
    }

    // ---------------------------------------------------------------- two players: e_two_host, then e_two_guest

    private static void done(String name) throws Exception {
        java.nio.file.Files.createFile(Scenarios.mark(name));
    }

    private static boolean wait(String name, int seconds) {
        return until(seconds, () -> java.nio.file.Files.exists(Scenarios.mark(name)));
    }

    static void twoHost() throws Exception {
        for (String name : new String[] {"e_open", "e_in", "e_hook", "e_end"}) {
            java.nio.file.Files.deleteIfExists(Scenarios.mark(name));
        }
        newWorld();
        Scenarios.lan();
        openBlender();
        blender(TOOLS + """
                bpy.ops.rigidbody.world_add()
                scene = bpy.context.scene; scene.frame_start, scene.frame_end = 1, 120; scene.render.fps = 24
                p = box('Plateau', (-4, 6, 1.5), (5, 4, 0.3), material('Acier', (0.7, 0.7, 0.75), 1, 0.3)); p.blendermine_solid = True
                for frame, x in ((1, -4), (31, 4), (61, 4), (91, -4), (120, -4)):
                    p.location.x = x; p.keyframe_insert('location', index=0, frame=frame)
                c = box('Caisse', (-4.8, 6, 2.2), (1, 1, 1), material('Bois', (0.5, 0.25, 0.08)))
                bpy.ops.rigidbody.object_add(type='ACTIVE'); c.rigid_body.mass = 20; c.rigid_body.collision_shape = 'BOX'
                """);
        closeBlender();
        var entry = scene().entry();
        int x = (int) entry.x(), y = (int) entry.y(), z = (int) entry.z();
        command(String.format("fill %d %d %d %d %d %d stone", x - 10, y + 14, z + 20, x + 10, y + 14, z + 24));
        done("e_open");
        check("the guest comes", wait("e_in", 200));
        for (String who : new String[] {mc.player.getScoreboardName(), "@a[name=!" + mc.player.getScoreboardName() + "]"}) {
            command("gamemode creative " + who);
            command("execute as " + who + " run blendermine grapple");
            command("gamemode survival " + who);
        }
        command(String.format("tp @a %d %d %d 0 -58", x + 1, y, z + 14));
        teleport(x - 6, y, z + 14, 0, -58);
        sleep(500);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("the grapple of the host holds", until(3, () -> Ropes.hook() != null));
        done("e_hook");
        check("the host sees the grapple of the guest", until(60, () -> Ropes.others() == 1));
        sleep(500);
        client(() -> mc.player.setYRot(-80));
        sleep(500);
        shot("easy_50_host");
        check("the guest is done", wait("e_end", 120));
        leaveWorld();
    }

    static void twoGuest() throws Exception {
        check("a host", wait("e_open", 240));
        Scenarios.joinHost();
        sleep(3000);
        done("e_in");
        check("the host hangs", wait("e_hook", 60));
        check("the guest sees their grapple", until(10, () -> Ropes.others() == 1));
        double start = get(() -> drawn("Caisse", 0.5F)[0] - drawn("Plateau", 0.5F)[0]), worst = 0, low = 100, high = -100;
        for (int i = 0; i < 120; i++) {
            double[] now = get(() -> {
                float t = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
                return new double[] {drawn("Caisse", t)[0] - drawn("Plateau", t)[0], drawn("Plateau", t)[0]};
            });
            worst = Math.max(worst, Math.abs(now[0] - start));
            low = Math.min(low, now[1]);
            high = Math.max(high, now[1]);
            sleep(40);
        }
        log(String.format(Locale.ROOT, "here, the platform went from %.1f to %.1f, and the crate slid by %.3f", low, high, worst));
        check("the crate is on the platform for the guest too", high - low > 5 && worst < 0.3);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("the grapple of the guest holds", until(3, () -> Ropes.hook() != null));
        press(InputConstants.KEY_SPACE, true);
        sleep(1200);
        press(InputConstants.KEY_SPACE, false);
        double up = at().y;
        sleep(7000); // the server throws out those who fly
        check("one may hang for long", mc.getConnection() != null && Ropes.hook() != null && Math.abs(at().y - up) < 3);
        shot("easy_51_guest");
        press(InputConstants.KEY_LSHIFT, true);
        sleep(2600);
        press(InputConstants.KEY_LSHIFT, false);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        sleep(1500);
        check("and come down unharmed: " + get(() -> mc.player.getHealth()), get(() -> mc.player.getHealth()) >= 19.5F);
        done("e_end");
        leaveWorld();
    }
}
