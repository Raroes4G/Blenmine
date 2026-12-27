package blendermine.client.test;

import static blendermine.client.test.FeatureScenarios.ask;
import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.render.Surfaces;
import blendermine.core.scene.SceneModel;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/** The materials of Blender in the game, without F9 (0.9.0). With -PbmArgs="--python .../blender/tests/remote.py". */
final class MaterialScenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    /** Balls and cubes with one material each; and images made on the spot: a map of roughness, metal and occlusion, relief, a grid with holes. */
    private static final String GALLERY = """
            import bpy, math
            import numpy as np
            for o in list(bpy.data.objects):
                if o.type == 'MESH' and not o.get('blendermine_reference'):
                    bpy.data.objects.remove(o)
            def image(name, pixels, data=True):
                h, w = pixels.shape[:2]
                i = bpy.data.images.new(name, w, h, alpha=True)
                if data: i.colorspace_settings.name = 'Non-Color'
                i.pixels.foreach_set(pixels.astype(np.float32).ravel()); i.update(); i.pack()
                return i
            def material(name, color=(0.8, 0.8, 0.8), metal=0.0, rough=0.5, **more):
                m = bpy.data.materials.new(name); s = m.node_tree.nodes['Principled BSDF']
                s.inputs['Base Color'].default_value = (*color, 1); s.inputs['Metallic'].default_value = metal; s.inputs['Roughness'].default_value = rough
                for k, v in more.items():
                    s.inputs[k.replace('_', ' ')].default_value = v
                return m, s
            def ball(x, m, y=0, z=1.05):
                bpy.ops.mesh.primitive_uv_sphere_add(radius=0.9, segments=48, ring_count=24, location=(x, y, z)); o = bpy.context.object
                bpy.ops.object.shade_smooth(); o.name = m.name; o.data.materials.append(m); return o
            def cube(x, m, y=3.2, z=3.6):
                bpy.ops.mesh.primitive_cube_add(size=1.7, location=(x, y, z), rotation=(0, 0, 0.5)); o = bpy.context.object
                o.name = m.name; o.data.materials.append(m); return o
            GOLD, RED = (1.0, 0.6, 0.15), (0.7, 0.02, 0.02)
            ball(-8, material('Or poli', GOLD, 1, 0.05)[0]); ball(-6, material('Or satine', GOLD, 1, 0.25)[0]); ball(-4, material('Or mat', GOLD, 1, 0.65)[0])
            ball(-2, material('Plastique brillant', RED, 0, 0.05)[0]); ball(0, material('Plastique', RED, 0, 0.45)[0]); ball(2, material('Craie', RED, 0, 1.0)[0])
            ball(4, material('Vernis', (0.02, 0.05, 0.4), 0.6, 0.5, Coat_Weight=1.0)[0])
            ball(6, material('Verre', (1, 1, 1), 0, 0.0, Transmission_Weight=1.0)[0]); ball(8, material('Verre depoli', (0.6, 0.9, 1), 0, 0.35, Transmission_Weight=1.0)[0])
            n = 256; v, u = np.mgrid[0:n, 0:n] / n; one = np.ones((n, n))
            tiles = ((np.floor(u * 4) + np.floor(v * 4)) % 2)
            orm = np.dstack((np.where(np.minimum(u * 4 % 1, v * 4 % 1) < 0.12, 0.15, 1.0), 0.08 + 0.8 * tiles, tiles, one))
            height = np.sin(u * 2 * np.pi * 5) * np.sin(v * 2 * np.pi * 5) * 0.03
            gy, gx = np.gradient(height, 1 / n); normal = np.dstack((-gx, -gy, one)); normal /= np.linalg.norm(normal, axis=2, keepdims=True)
            holes = (np.hypot(u * 4 % 1 - 0.5, v * 4 % 1 - 0.5) > 0.32).astype(float)
            m, s = material('Trois cartes', (0.9, 0.85, 0.8)); t = m.node_tree
            tex = t.nodes.new('ShaderNodeTexImage'); tex.image = image('orm', orm); sep = t.nodes.new('ShaderNodeSeparateColor')
            t.links.new(tex.outputs['Color'], sep.inputs[0]); t.links.new(sep.outputs['Green'], s.inputs['Roughness']); t.links.new(sep.outputs['Blue'], s.inputs['Metallic'])
            g = bpy.data.node_groups.new('glTF Material Output', 'ShaderNodeTree'); g.interface.new_socket('Occlusion', in_out='INPUT', socket_type='NodeSocketFloat')
            gn = t.nodes.new('ShaderNodeGroup'); gn.node_tree = g; t.links.new(sep.outputs['Red'], gn.inputs['Occlusion'])
            cube(-8, m)
            m, s = material('Relief', (0.35, 0.4, 0.5), 0, 0.3); t = m.node_tree
            tex = t.nodes.new('ShaderNodeTexImage'); tex.image = image('normal', np.dstack((normal * 0.5 + 0.5, one))); nm = t.nodes.new('ShaderNodeNormalMap')
            t.links.new(tex.outputs['Color'], nm.inputs['Color']); t.links.new(nm.outputs[0], s.inputs['Normal']); cube(-6, m)
            m, s = material('Grille', (0.2, 0.6, 0.2)); t = m.node_tree
            tex = t.nodes.new('ShaderNodeTexImage'); tex.image = image('trous', np.dstack((one * 0.2, one * 0.7, one * 0.3, holes)), False)
            t.links.new(tex.outputs['Color'], s.inputs['Base Color']); t.links.new(tex.outputs['Alpha'], s.inputs['Alpha']); cube(-4, m)
            m, s = material('Opacite 0.4', (0.1, 0.3, 0.9), 0, 0.2); s.inputs['Alpha'].default_value = 0.4; cube(-2, m)
            cube(0, material('Lueur', (0.1, 0.1, 0.1), Emission_Color=(0.1, 1, 0.5, 1), Emission_Strength=1.0)[0])
            m, s = material('Bruit', (0.9, 0.9, 0.9), 1.0); t = m.node_tree; noise = t.nodes.new('ShaderNodeTexNoise'); noise.inputs['Scale'].default_value = 3
            ramp = t.nodes.new('ShaderNodeValToRGB'); ramp.color_ramp.elements[0].position = 0.45; ramp.color_ramp.elements[1].position = 0.55
            t.links.new(noise.outputs[0], ramp.inputs[0]); t.links.new(ramp.outputs[0], s.inputs['Roughness']); cube(2, m)
            cube(4, material('Velours', (0.25, 0.02, 0.1), 0, 0.9, Sheen_Weight=1.0)[0])
            grey, _ = material('Coins', (0.8, 0.8, 0.8), 0, 0.9)
            for dx, dz, size in ((6, 3.2, 1.2), (6.9, 3.0, 0.8), (6.5, 4.0, 0.6), (7.4, 3.6, 0.5)):
                bpy.ops.mesh.primitive_cube_add(size=size, location=(dx, 3, dz)); bpy.context.object.name = 'Coin'; bpy.context.object.data.materials.append(grey)
            """;

    private MaterialScenarios() {}

    /** The colour of a small square around a point of the picture, and how much it varies: r, g, b, spread. */
    private static double[] patch(double fx, double fy, int half) {
        CompletableFuture<double[]> found = new CompletableFuture<>();
        client(() -> Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                double[] sum = new double[4];
                double squares = 0;
                int n = 0;
                for (int dx = -half; dx <= half; dx++) {
                    for (int dy = -half; dy <= half; dy++) {
                        int c = image.getPixel((int) (image.getWidth() * fx) + dx, (int) (image.getHeight() * fy) + dy);
                        double grey = ((c >> 16 & 255) + (c >> 8 & 255) + (c & 255)) / 3.0;
                        sum[0] += c >> 16 & 255;
                        sum[1] += c >> 8 & 255;
                        sum[2] += c & 255;
                        sum[3] += grey;
                        squares += grey * grey;
                        n++;
                    }
                }
                found.complete(new double[] {sum[0] / n, sum[1] / n, sum[2] / n, Math.sqrt(Math.max(0, squares / n - sum[3] / n * (sum[3] / n)))});
            }
        }));
        return found.join();
    }

    private static String text(double[] v) {
        return String.format(Locale.ROOT, "%.0f %.0f %.0f ~%.1f", v[0], v[1], v[2], v[3]);
    }

    private static SceneModel.Material find(String name) {
        return get(() -> scene().model().material(name));
    }

    /** @param all with F9 and at night too, which takes longer */
    static void gallery(boolean all) throws Exception {
        newWorld();
        openBlender();
        blender(GALLERY);
        sleep(1500);
        check("the noise is painted", FeatureScenarios.waitFor(40, "answer = bpy.data.objects['Bruit'].blendermine_texture is not None", "True"::equals));
        sleep(500);
        closeBlender();
        var entry = scene().entry();
        double cx = entry.x(), cy = entry.y(), cz = entry.z();
        int x = (int) Math.floor(cx), y = (int) Math.floor(cy), z = (int) Math.floor(cz);
        command(String.format("fill %d %d %d %d %d %d red_concrete", x - 14, y, z + 14, x - 1, y + 7, z + 14)); // something to mirror, behind the player
        command(String.format("fill %d %d %d %d %d %d blue_concrete", x, y, z + 14, x + 14, y + 7, z + 14));
        command("gamemode spectator @a"); // stays in the air
        teleport(cx, cy + 0.6, cz + 9.5, 180, 0);
        sleep(6000);
        int[] first = get(() -> Surfaces.INSTANCE.reflections());
        shot("mat_01");
        log("reflections " + first[0] + ", ready " + first[1] + ", parts " + get(() -> Surfaces.INSTANCE.parts) + ", fps " + mc.getFps());
        check("the materials are drawn", get(() -> Surfaces.INSTANCE.frames) > 10 && first[1] >= 1);
        SceneModel.Material maps = find("Trois cartes"), relief = find("Relief"), grid = find("Grille"), glass = find("Verre");
        check("one image for roughness, metal and occlusion", maps != null && !maps.surface().isEmpty() && maps.finish().normal().isEmpty());
        check("an image of relief", relief != null && !relief.finish().normal().isEmpty() && relief.surface().isEmpty());
        check("a grid is cut out", grid != null && grid.finish().cut() && !grid.blend());
        check("glass", glass != null && glass.finish().transmission() > 0.99F);
        teleport(cx - 6, cy, cz + 3.6, 180, 5);
        sleep(3000);
        shot("mat_02_gold");
        double[] polished = patch(0.5, 0.5, 40);
        teleport(cx - 4, cy, cz + 3.6, 180, 5);
        sleep(2500);
        shot("mat_03_rough");
        double[] rough = patch(0.5, 0.5, 40);
        log("satin gold " + text(polished) + ", rough gold " + text(rough));
        check("both are gold", polished[0] > 1.3 * polished[2] && rough[0] > 1.3 * rough[2]);
        teleport(cx, cy, cz + 3.6, 180, 5);
        sleep(2500);
        shot("mat_04_plastic");
        teleport(cx + 6, cy, cz + 3.6, 180, 5);
        sleep(2500);
        shot("mat_05_glass");
        teleport(cx - 7, cy + 2.4, cz + 1.2, 180, 5);
        sleep(2500);
        shot("mat_06_maps");
        teleport(cx - 3, cy + 2.4, cz + 1.2, 180, 5);
        sleep(2500);
        shot("mat_07_opacity");
        teleport(cx + 1, cy + 2.4, cz + 1.2, 180, 5);
        sleep(2500);
        shot("mat_08_glow");
        teleport(cx + 6.6, cy + 2.6, cz + 0.2, 180, 8);
        sleep(2500);
        shot("mat_09_corners");
        teleport(cx, cy + 0.6, cz + 9.5, 180, 0);
        if (!all) {
            command("gamemode creative @a");
            leaveWorld();
            return;
        }
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F9);
        sleep(mc.getFps() < 40 ? 9000 : 45000); // EEVEE prepares its shaders first
        shot("mat_10_f9");
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F9);
        sleep(1500);
        command("time set midnight");
        sleep(4000);
        shot("mat_11_night");
        command("gamemode creative @a");
        leaveWorld();
    }

    /** How long a frame takes with the materials, and without. */
    static void cost() throws Exception {
        newWorld();
        int limit = get(() -> mc.options.framerateLimit().get());
        boolean sync = get(() -> mc.options.enableVsync().get());
        openBlender();
        blender(GALLERY);
        FeatureScenarios.waitFor(40, "answer = bpy.data.objects['Bruit'].blendermine_texture is not None", "True"::equals);
        closeBlender();
        var entry = scene().entry();
        command("gamemode spectator @a");
        client(() -> {
            mc.options.enableVsync().set(false);
            mc.options.framerateLimit().set(260);
        });
        for (double[] place : new double[][] {{0, 0.6, 9.5}, {-3, 0.2, 2.6}}) {
            teleport(entry.x() + place[0], entry.y() + place[1], entry.z() + place[2], 180, 0);
            sleep(4000);
            double[] sum = new double[3];
            for (int turn = 0; turn < 9; turn++) { // one after the other: the computer gets warm
                int which = turn % 3;
                client(() -> Surfaces.INSTANCE.measure(which == 0, which == 1));
                sleep(700);
                int[] frames = new int[1];
                client(() -> blendermine.client.BlenderMineClient.drawn = () -> frames[0]++);
                long begin = System.nanoTime();
                sleep(2500);
                sum[which] += (System.nanoTime() - begin) / 1e6 / Math.max(1, frames[0]) / 3;
                client(() -> blendermine.client.BlenderMineClient.drawn = null);
            }
            client(() -> Surfaces.INSTANCE.measure(false, false));
            log(String.format(Locale.ROOT, "ms per frame at %.0f: simple %.2f, materials %.2f, and new reflections %.2f", place[2], sum[0], sum[1], sum[2]));
        }
        client(() -> {
            mc.options.enableVsync().set(sync);
            mc.options.framerateLimit().set(limit);
        });
        command("gamemode creative @a");
        leaveWorld();
    }

    /** Materials made as those of characters often are: shaders that are switched off (M), or in groups, or whose light is turned into a colour. */
    static void rigs() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                import numpy as np
                for o in list(bpy.data.objects):
                    if o.type == 'MESH' and not o.get('blendermine_reference'):
                        bpy.data.objects.remove(o)
                def blank(name):
                    m = bpy.data.materials.new(name); t = m.node_tree; t.nodes.clear()
                    return m, t, t.nodes.new('ShaderNodeOutputMaterial')
                def cube(x, m):
                    bpy.ops.mesh.primitive_cube_add(size=1.8, location=(x, 0, 1.2)); o = bpy.context.object; o.name = m.name; o.data.materials.append(m)
                data = np.ones((8, 8, 4), dtype=np.float32); data[..., :3] = (0.75, 0.1, 0.1); data[:4, :, :3] = (0.1, 0.15, 0.8)
                skin = bpy.data.images.new('peau', 8, 8, alpha=True); skin.pixels.foreach_set(data.ravel()); skin.update(); skin.pack()
                m, t, end = blank('Rig'); n, l = t.nodes.new, t.links.new
                x, d, g, c, a, b = n('ShaderNodeTexImage'), n('ShaderNodeBsdfDiffuse'), n('ShaderNodeBsdfAnisotropic'), n('ShaderNodeBsdfTransparent'), n('ShaderNodeMixShader'), n('ShaderNodeMixShader')
                x.image = skin; x.interpolation = 'Closest'; g.inputs['Roughness'].default_value = 0.316; g.mute = b.mute = True; b.name = 'Reflets'; g.name = 'Brillant'
                l(x.outputs[0], d.inputs[0]); l(x.outputs[1], a.inputs[0]); l(c.outputs[0], a.inputs[1]); l(d.outputs[0], a.inputs[2]); l(a.outputs[0], b.inputs[1]); l(g.outputs[0], b.inputs[2]); l(b.outputs[0], end.inputs[0])
                b.inputs[0].default_value = 0.9
                cube(-6, m)
                tree = bpy.data.node_groups.new('Peinture', 'ShaderNodeTree')
                tree.interface.new_socket('Tint', in_out='INPUT', socket_type='NodeSocketColor'); tree.interface.new_socket('Shader', in_out='OUTPUT', socket_type='NodeSocketShader')
                i, o, s = tree.nodes.new('NodeGroupInput'), tree.nodes.new('NodeGroupOutput'), tree.nodes.new('ShaderNodeBsdfPrincipled')
                s.name = 'Fond'; s.inputs['Roughness'].default_value = 0.7; tree.links.new(i.outputs[0], s.inputs['Base Color']); tree.links.new(s.outputs[0], o.inputs[0])
                m, t, end = blank('Groupe'); q = t.nodes.new('ShaderNodeGroup'); q.node_tree = tree; q.inputs[0].default_value = (0.05, 0.6, 0.1, 1); t.links.new(q.outputs[0], end.inputs[0])
                cube(-3, m)
                def cartoon(name, source):
                    m, t, end = blank(name); d, r, w, e = (t.nodes.new(k) for k in ('ShaderNodeBsdfDiffuse', 'ShaderNodeShaderToRGB', 'ShaderNodeValToRGB', 'ShaderNodeEmission'))
                    t.links.new(d.outputs[0], r.inputs[0]); t.links.new(e.outputs[0], end.inputs[0])
                    if source is None:
                        w.color_ramp.interpolation = 'CONSTANT'; w.color_ramp.elements[0].color = (0.2, 0.1, 0, 1); w.color_ramp.elements[1].color = (0.9, 0.5, 0.02, 1); w.color_ramp.elements[1].position = 0.4
                        t.links.new(r.outputs[0], w.inputs[0]); t.links.new(w.outputs[0], e.inputs[0])
                    else:
                        k = t.nodes.new(source); k.inputs['Color1'].default_value = (0.8, 0.05, 0.05, 1); k.inputs['Color2'].default_value = (0.05, 0.05, 0.8, 1); k.inputs['Scale'].default_value = 2
                        t.links.new(k.outputs[0], d.inputs[0]); t.links.new(r.outputs[0], e.inputs[0])
                    return m
                cube(0, cartoon('Dessin', None)); cube(3, cartoon('Dessin a carreaux', 'ShaderNodeTexChecker'))
                m, t, end = blank('Translucide'); d = t.nodes.new('ShaderNodeBsdfTranslucent'); d.inputs[0].default_value = (0.05, 0.5, 0.6, 1); t.links.new(d.outputs[0], end.inputs[0])
                cube(6, m)
                """);
        check("the pattern is painted", FeatureScenarios.waitFor(40, "answer = bpy.data.objects['Dessin a carreaux'].blendermine_texture is not None", "True"::equals));
        sleep(1000);
        SceneModel.Material rig = find("Rig"), group = find("Groupe"), cartoon = find("Dessin");
        check("the rig is matt, with its skin", rig != null && rig.metallic() == 0 && rig.roughness() == 1 && rig.texture().equals("peau") && rig.nearest());
        check("what is in the group is read", group != null && Math.abs(group.roughness() - 0.7F) < 0.01F && group.color()[1] > 2 * group.color()[0]);
        check("the cartoon has its colour and does not shine", cartoon != null && cartoon.color()[0] > 0.9F && cartoon.color()[2] < 0.3F && cartoon.finish().shine()[0] == 0);
        blender("import bpy\nn = bpy.data.materials['Rig'].node_tree.nodes\nn['Reflets'].mute = n['Brillant'].mute = False\n");
        check("switched on in Blender, the metal is there at once", until(8, () -> find("Rig").metallic() > 0.5F));
        blender("import bpy\nn = bpy.data.materials['Rig'].node_tree.nodes\nn['Reflets'].mute = n['Brillant'].mute = True\n");
        check("and gone when it is switched off", until(8, () -> find("Rig").metallic() == 0));
        blender("import bpy\nbpy.data.node_groups['Peinture'].nodes['Fond'].inputs['Roughness'].default_value = 0.4\n");
        check("a slider inside of the group arrives", until(8, () -> Math.abs(find("Groupe").roughness() - 0.4F) < 0.01F));
        closeBlender();
        var entry = scene().entry();
        command("gamemode spectator @a");
        teleport(entry.x(), entry.y() + 0.2, entry.z() + 6.5, 180, 0);
        sleep(6000);
        shot("mat_20_rigs");
        teleport(entry.x() - 6, entry.y() - 0.4, entry.z() + 3.2, 180, 0);
        sleep(2500);
        shot("mat_21_rig");
        double[] low = patch(0.5, 0.62, 12), high = patch(0.5, 0.38, 12);
        log("skin above " + text(high) + ", below " + text(low));
        check("the two colours of the skin are seen", (high[0] > 2 * high[2]) != (low[0] > 2 * low[2]) && (high[2] > 1.5 * high[0]) != (low[2] > 1.5 * low[0]));
        teleport(entry.x() - 3, entry.y() - 0.4, entry.z() + 3.2, 180, 0);
        sleep(2500);
        double[] green = patch(0.5, 0.5, 12);
        check("the group is green: " + text(green), green[1] > 1.1 * green[0] && green[1] > 1.1 * green[2]); // a pack may wash colours out
        teleport(entry.x(), entry.y() + 0.2, entry.z() + 6.5, 180, 0);
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F9);
        sleep(mc.getFps() < 40 ? 9000 : 25000);
        shot("mat_22_rigs_f9");
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F9);
        command("gamemode creative @a");
        leaveWorld();
    }

    /** The objects of the file {@code file.blend} of the run folder, as they are in the game and with F9. */
    static void file() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                for o in list(bpy.data.objects):
                    if o.type == 'MESH' and not o.get('blendermine_reference'):
                        bpy.data.objects.remove(o)
                with bpy.data.libraries.load('HERE/file.blend') as (a, b):
                    b.objects = [n for n in a.objects]
                for o in b.objects:
                    if o is not None and o.name not in bpy.context.scene.collection.all_objects:
                        bpy.context.scene.collection.objects.link(o)
                """.replace("HERE", java.nio.file.Path.of("").toAbsolutePath().toString().replace('\\', '/')));
        sleep(15000);
        log(ask("""
                import mathutils
                box = [o.matrix_world @ mathutils.Vector(c) for o in bpy.context.scene.objects if o.type == 'MESH' and o.visible_get() and not o.get('blendermine_reference') for c in o.bound_box]
                answer = [tuple(round(f(v[i] for v in box), 2) for i in range(3)) for f in (min, max)]
                """, 20));
        closeBlender();
        var entry = scene().entry();
        command("gamemode spectator @a");
        for (int i = 0; i < 2; i++) {
            teleport(entry.x(), entry.y() + 0.4, entry.z() + (i == 0 ? 5 : 2.5), 180, 5);
            sleep(5000);
            shot("file_" + i);
        }
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F9);
        sleep(mc.getFps() < 40 ? 9000 : 30000);
        shot("file_f9");
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F9);
        command("gamemode creative @a");
        leaveWorld();
    }

    /** Sliders move in Blender: the game has the new number at once; and what they change is seen. */
    static void live() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']
                m = cube.data.materials[0] if cube.data.materials else bpy.data.materials.new('Vif')
                m.name = 'Vif'
                if not cube.data.materials: cube.data.materials.append(m)
                """);
        check("the material is there", until(10, () -> scene().model() != null && scene().model().material("Vif") != null));
        String[][] steps = {{"Roughness", "0.11"}, {"Metallic", "0.77"}, {"Alpha", "0.5"}, {"Coat Weight", "0.66"}, {"Transmission Weight", "0.44"}};
        for (String[] step : steps) {
            float to = Float.parseFloat(step[1]);
            long begin = System.nanoTime();
            var code = blendermine.core.link.Message.json("exec");
            code.addProperty("code", "import bpy\nbpy.data.materials['Vif'].node_tree.nodes['Principled BSDF'].inputs['" + step[0] + "'].default_value = " + step[1] + "\n");
            client(() -> studio().post(blendermine.core.link.Message.of(code)));
            boolean there = until(5, () -> {
                SceneModel.Material m = scene().model().material("Vif");
                float now = switch (step[0]) {
                    case "Roughness" -> m.roughness();
                    case "Metallic" -> m.metallic();
                    case "Alpha" -> m.color()[3];
                    case "Coat Weight" -> m.finish().coat();
                    default -> m.finish().transmission();
                };
                return Math.abs(now - to) < 0.01F;
            });
            check(step[0] + " arrives, in " + (System.nanoTime() - begin) / 1_000_000 + " ms", there);
        }
        // images: painted on, moved, and taken away
        blender("""
                import bpy
                import numpy as np
                m = bpy.data.materials['Vif']; t = m.node_tree; s = t.nodes['Principled BSDF']
                i = bpy.data.images.new('carte', 64, 64); i.colorspace_settings.name = 'Non-Color'; i.pixels.foreach_set(np.full(64 * 64 * 4, 0.25, dtype=np.float32)); i.update()
                x = t.nodes.new('ShaderNodeTexImage'); x.image = i; x.name = 'Carte'; inv = t.nodes.new('ShaderNodeInvert')
                t.links.new(x.outputs['Color'], inv.inputs['Color']); t.links.new(inv.outputs[0], s.inputs['Roughness'])
                """);
        check("an image behind an inversion is worked out", until(8, () -> red() == 191));
        blender("import bpy\nimport numpy as np\ni = bpy.data.images['carte']; i.pixels.foreach_set(np.full(64 * 64 * 4, 0.5, dtype=np.float32)); i.update()\n");
        check("and again when it is painted on", until(8, () -> Math.abs(red() - 128) <= 1));
        float before = get(MaterialScenarios::spread);
        blender("""
                import bpy
                t = bpy.data.materials['Vif'].node_tree
                c = t.nodes.new('ShaderNodeTexCoord'); p = t.nodes.new('ShaderNodeMapping'); p.inputs['Scale'].default_value = (3, 3, 1)
                t.links.new(c.outputs['UV'], p.inputs['Vector']); t.links.new(p.outputs[0], t.nodes['Carte'].inputs['Vector'])
                """);
        check("a Mapping node spreads it", until(8, () -> Math.abs(spread() - 3 * before) < 0.05F));
        blender("import bpy\nt = bpy.data.materials['Vif'].node_tree\nt.nodes.remove(t.nodes['Carte'])\nt.nodes['Principled BSDF'].inputs['Roughness'].default_value = 0.3\n");
        ask("t = bpy.data.materials['Vif'].node_tree\n[t.links.remove(l) for l in list(t.nodes['Principled BSDF'].inputs['Roughness'].links)]", 5);
        check("without it, the number is back", until(8, () -> scene().model().material("Vif").surface().isEmpty() && Math.abs(scene().model().material("Vif").roughness() - 0.3F) < 0.01F));
        closeBlender();
        leaveWorld();
    }

    /** The roughness that the image of the material says, from 0 to 255. */
    private static int red() {
        SceneModel.Material m = scene().model().material("Vif");
        SceneModel.Texture t = m == null || m.surface().isEmpty() ? null : scene().model().texture(m.surface());
        return t == null ? -1 : t.pixels().get(0) & 255;
    }

    /** How far the UV of the cube go. */
    private static float spread() {
        var mesh = scene().model().mesh("Cube");
        float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
        for (int i = 0; i < mesh.corners(); i++) {
            float u = mesh.data().getFloat(i * SceneModel.CORNER + 12);
            low = Math.min(low, u);
            high = Math.max(high, u);
        }
        return high - low;
    }
}
