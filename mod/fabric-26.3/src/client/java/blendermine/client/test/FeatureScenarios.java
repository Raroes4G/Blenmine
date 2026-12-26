package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.bridge.WorldFeed;
import blendermine.client.screen.BlenderScreen;
import blendermine.client.screen.Devices;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;

/** The features of 0.7.0. With -PbmArgs="--python .../blender/tests/remote.py". */
final class FeatureScenarios {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final Path ANSWER = Path.of(System.getenv("TEMP"), "bm_answer_" + ProcessHandle.current().pid() + ".txt"); // two games may be tested at once

    private FeatureScenarios() {}

    /** Runs Python in Blender that sets {@code answer} (a string); returns it, or "" after the time. */
    static String ask(String code, int seconds) {
        try {
            Files.deleteIfExists(ANSWER);
        } catch (Exception e) {
            // there was none
        }
        blender("import os\nanswer = ''\n" + code + "\nwith open(os.path.join(os.environ['TEMP'], '" + ANSWER.getFileName() + "'), 'w', encoding='utf-8') as f:\n    f.write(str(answer))\n");
        until(seconds, () -> Files.exists(ANSWER));
        try {
            String text = Files.readString(ANSWER).trim();
            System.out.println("BMTEST answer " + text);
            return text;
        } catch (Exception e) {
            return "";
        }
    }

    /** Asks again and again, from the test thread (never inside until(): its condition runs on the game's thread). */
    static boolean waitFor(int seconds, String code, java.util.function.Predicate<String> ok) {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            if (ok.test(ask(code, 5))) {
                return true;
            }
            sleep(1000);
        }
        return false;
    }

    private static double number(String text) {
        try {
            return Double.parseDouble(text.trim());
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static double light(double[] c) {
        return (c[0] + c[1] + c[2]) / 3;
    }

    // ---------------------------------------------------------------- shadows, sky, compositor, sun

    static void render() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy, math
                cube = bpy.data.objects['Cube']
                cube.location = (0, 6, 3.3)
                cube.scale = (1.6, 1.6, 0.3)
                scene = bpy.context.scene
                world = scene.world or bpy.data.worlds.new('W')
                scene.world = world
                world.use_nodes = True
                world.node_tree.nodes['Background'].inputs['Color'].default_value = (1.0, 0.0, 1.0, 1.0)
                g = bpy.data.node_groups.new('Comp', 'CompositorNodeTree')
                g.interface.new_socket('Image', in_out='OUTPUT', socket_type='NodeSocketColor')
                rl = g.nodes.new('CompositorNodeRLayers'); hs = g.nodes.new('CompositorNodeHueSat'); out = g.nodes.new('NodeGroupOutput')
                hs.inputs['Saturation'].default_value = 0.0
                g.links.new(rl.outputs['Image'], hs.inputs['Image']); g.links.new(hs.outputs[0], out.inputs[0])
                scene.compositing_node_group = g
                scene.blendermine_ambiance_radius = 0
                """);
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        // under the slab, which floats three blocks over the ground: at noon, its shadow
        teleport(x, y, z, 180, 18);
        sleep(2500);
        double[] shaded = WaterScenarios.color(0.5, 0.5);
        shot("render_01_shadow");
        check("the shadows of the objects are drawn", get(() -> blendermine.client.render.ObjectShadows.INSTANCE.frames) > 0);
        openBlender();
        blender("bpy.context.scene.blendermine_object_shadows = False");
        closeBlender();
        teleport(x, y, z, 180, 18);
        sleep(2500);
        double[] lit = WaterScenarios.color(0.5, 0.5);
        shot("render_02_no_shadow");
        log(String.format("ground under the slab: %.0f with its shadow, %.0f without", light(shaded), light(lit)));
        check("its shadow darkens the blocks", light(shaded) < 0.85 * light(lit));
        double saturation = Math.max(Math.abs(lit[0] - lit[1]), Math.abs(lit[1] - lit[2]));
        openBlender();
        blender("""
                import bpy, math
                scene = bpy.context.scene
                scene.blendermine_object_shadows = True
                scene.blendermine_sky_in_game = True
                scene.blendermine_post_in_game = True
                bpy.ops.object.light_add(type='SUN')
                sun = bpy.context.object
                sun.rotation_euler = (0, math.radians(-60), 0)
                sun.data.blendermine_sun = 'LEADS'
                """);
        sleep(6000); // the sky and the table of colours are rendered
        closeBlender();
        teleport(x, y, z, 180, -70);
        check("the sky of the scene is drawn", until(20, () -> get(() -> blendermine.client.render.Ambiance.INSTANCE.skies) > 0));
        sleep(1500);
        double[] sky = WaterScenarios.color(0.5, 0.3);
        shot("render_03_sky");
        log(String.format("sky %.0f %.0f %.0f", sky[0], sky[1], sky[2]));
        check("the compositor is applied", get(() -> blendermine.client.render.Ambiance.INSTANCE.posts) > 0);
        check("the sky is the World, with no colour left after the compositor", Math.abs(sky[0] - sky[1]) < 25 && Math.abs(sky[1] - sky[2]) < 25 && light(sky) > 60);
        teleport(x, y, z, 180, 18);
        sleep(1500);
        double[] grey = WaterScenarios.color(0.5, 0.5);
        shot("render_04_compositor");
        log(String.format("before the compositor: %.0f of colour, after: %.0f %.0f %.0f", saturation, grey[0], grey[1], grey[2]));
        check("the compositor takes the colours away", Math.max(Math.abs(grey[0] - grey[1]), Math.abs(grey[1] - grey[2])) < 6);
        long wanted = blendermine.core.world.SunTime.ticks(60);
        check("the Sun lamp gives its time to the world", until(10, () -> {
            try {
                long now = server(level -> level.getServer().clockManager().getInstance(level.dimensionType().defaultClock().get()).totalTicks()) % 24000;
                log("time " + now + " wanted " + wanted);
                return Math.abs(now - wanted) < 40;
            } catch (Exception e) {
                return false;
            }
        }));
        leaveWorld();
    }

    // ---------------------------------------------------------------- digging, real chests and signs, sowing, simulation, procedural

    static void world() throws Exception {
        newWorld();
        var feet = get(() -> mc.player.blockPosition());
        int x = feet.getX() + 4, y = feet.getY(), z = feet.getZ() + 4;
        command("fill " + x + " " + (y - 1) + " " + z + " " + (x + 4) + " " + (y - 1) + " " + (z + 4) + " stone");
        command("setblock " + (x + 1) + " " + y + " " + (z + 3) + " chest");
        command("setblock " + (x + 3) + " " + y + " " + (z + 3) + " oak_sign{front_text:{messages:['\"Bonjour\"','\"Blenmine\"','\"\"','\"\"']}}");
        sleep(2000);
        openBlender();
        var entry = scene().entry();
        client(() -> studio().toBlender(blendermine.client.bridge.BlockExport.blocks(mc.level, entry, new net.minecraft.core.BlockPos(x, y - 1, z),
                new net.minecraft.core.BlockPos(x + 4, y, z + 4), false)));
        sleep(3000);
        String imported = ask("""
                obj = bpy.data.objects.get('Minecraft')
                chest = [p for p in obj.data.polygons if obj.data.materials[p.material_index].name == 'minecraft:chest']
                texts = [o for o in bpy.data.objects if o.type == 'FONT']
                answer = '%d %s' % (len(chest), '|'.join(t.data.body for t in texts))
                """, 20);
        log("imported " + imported);
        String[] parts = imported.split(" ", 2);
        check("the chest comes as the game draws it", parts.length > 0 && number(parts[0]) > 6);
        check("the text of the sign comes", imported.contains("Bonjour") && imported.contains("Blenmine"));
        // a block of stone is deleted in Blender: the corner of the box
        double cx = x + 4 + 0.5 - entry.x(), cy = -(z + 4 + 0.5 - entry.z()), cz = y - 1 + 0.5 - entry.y();
        String dug = ask(String.format(java.util.Locale.ROOT, """
                import bmesh, mathutils
                obj = bpy.data.objects['Minecraft']
                mesh = obj.data
                target = mathutils.Vector((%f, %f, %f))
                cells = mesh.attributes['blendermine_cell'].data
                bm = bmesh.new(); bm.from_mesh(mesh)
                layer = bm.faces.layers.float_vector['blendermine_cell']
                gone = [f for f in bm.faces if (mathutils.Vector(f[layer]) - target).length < 0.1]
                bmesh.ops.delete(bm, geom=gone, context='FACES')
                bm.to_mesh(mesh); bm.free(); mesh.update()
                answer = len(gone)
                """, cx, cy, cz), 10);
        check("the faces of that block are deleted (" + dug + ")", number(dug) >= 1);
        closeBlender();
        command("blendermine blocks \"" + entry.name() + "\"");
        sleep(2000);
        check("the deleted block is dug out of the world", until(10, () -> NewScenarios.block(x + 4, y - 1, z + 4).equals("minecraft:air")));
        check("the others stay", NewScenarios.block(x + 3, y - 1, z + 4).equals("minecraft:stone") && NewScenarios.block(x + 4, y - 1, z + 3).equals("minecraft:stone"));
        command("blendermine blocks undo");
        check("and comes back with undo", until(10, () -> NewScenarios.block(x + 4, y - 1, z + 4).equals("minecraft:stone")));
        // the world in Blender: sowing, cloth on the blocks, procedural colours
        openBlender();
        blender("area.ui_type = 'MC_VIEW_3D'");
        check("the world is in Blender", until(90, () -> WorldFeed.INSTANCE.complete()));
        sleep(2000);
        String sown = ask("""
                scene = bpy.context.scene
                scene.cursor.location = (0, 0, 0)
                bpy.ops.blendermine.sow(radius=5, density=1.0, sky=True)
                obj = bpy.context.object
                zs = [v.co.z for v in obj.data.vertices]
                answer = '%d %.3f %.3f' % (len(zs), min(zs) if zs else 99, max(zs) if zs else 99)
                """, 20);
        String[] s = sown.split(" ");
        check("sown on the blocks (" + sown + ")", s.length == 3 && number(s[0]) > 10 && Math.abs(number(s[1])) < 0.6 && Math.abs(number(s[2])) < 0.6);
        String cloth = ask("""
                scene = bpy.context.scene
                bpy.ops.mesh.primitive_grid_add(x_subdivisions=8, y_subdivisions=8, size=2, location=(2, 2, 2.5))
                sheet = bpy.context.object
                sheet.modifiers.new('Cloth', 'CLOTH')
                from blendermine_bridge import nature
                nature.touch(scene)
                touched = sum(1 for o in bpy.data.collections['Minecraft World'].objects if o.modifiers.get(nature.COLLISION))
                for frame in range(1, 61):
                    scene.frame_set(frame)
                ev = sheet.evaluated_get(bpy.context.evaluated_depsgraph_get())
                low = min((ev.matrix_world @ v.co).z for v in ev.data.vertices)
                scene.frame_set(1)
                answer = '%d %.3f' % (touched, low)
                """, 60);
        String[] c = cloth.split(" ");
        check("the blocks near the cloth collide (" + cloth + ")", c.length == 2 && number(c[0]) >= 1);
        check("the cloth lies on the blocks, not under them", c.length == 2 && number(c[1]) > -0.25 && number(c[1]) < 1.5);
        blender("""
                bpy.ops.mesh.primitive_cube_add(location=(-3, 3, 1))
                cube = bpy.context.object
                cube.name = 'Noisy'
                m = bpy.data.materials.new('Noise')
                noise = m.node_tree.nodes.new('ShaderNodeTexNoise')
                m.node_tree.links.new(noise.outputs['Color'], m.node_tree.nodes['Principled BSDF'].inputs['Base Color'])
                cube.data.materials.append(m)
                bpy.ops.object.mode_set(mode='OBJECT')
                """);
        check("the procedural colours are painted by themselves", waitFor(40, """
                obj = bpy.data.objects.get('Noisy')
                answer = 1 if obj is not None and obj.blendermine_texture is not None else 0
                """, a -> number(a) == 1));
        sleep(1500);
        shot("world_01_blender");
        closeBlender();
        leaveWorld();
    }

    // ---------------------------------------------------------------- creatures, skeletons, motion capture, particles

    static void creatures() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy, math
                from bpy_extras import anim_utils
                cube = bpy.data.objects['Cube']
                cube.location = (0, 0, 1)
                for name, path, index, values in (('marche', 'rotation_euler', 2, (0, math.pi)), ('attaque', 'location', 2, (1, 2.5))):
                    action = bpy.data.actions.new(name)
                    slot = action.slots.new(id_type='OBJECT', name=cube.name)
                    bag = anim_utils.action_ensure_channelbag_for_slot(action, slot)
                    curve = bag.fcurves.new(path, index=index)
                    curve.keyframe_points.insert(1, values[0])
                    curve.keyframe_points.insert(12, values[1])
                    action.use_fake_user = True
                bpy.ops.mesh.primitive_plane_add(size=1, location=(4, 0, 2))
                plane = bpy.context.object
                plane.modifiers.new('Smoke', 'PARTICLE_SYSTEM')
                plane.particle_systems[0].settings.blendermine_particle = 'minecraft:flame'
                plane.particle_systems[0].settings.count = 200
                """);
        sleep(2000);
        closeBlender();
        log("extras: " + get(() -> scene().model().extraKinds()));
        check("the actions are baked as what creatures do", until(20, () -> {
            var model = scene().model();
            var clips = model == null ? null : model.extra("clips");
            return clips != null && clips.json.getAsJsonObject("clips").has("walk") && clips.json.getAsJsonObject("clips").has("attack");
        }));
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        teleport(x + 6, y, z + 6, 135, 10);
        check("particles of Blender come", until(15, () -> get(() -> blendermine.client.render.SceneParticles.made) > 5));
        command("summon minecraft:pig " + (x + 2) + " " + y + " " + (z + 2) + " {NoAI:1b,Tags:[\"bmtest\"]}");
        sleep(500);
        command("blendermine look \"" + entry.name() + "\" @e[tag=bmtest]");
        sleep(1500);
        log("server sees: " + server(level -> level.getEntities(net.minecraft.world.entity.EntityTypes.PIG, e -> e.entityTags().contains("bmtest")).stream()
                .map(e -> e.entityTags() + " box " + java.util.Arrays.toString(blendermine.Hitboxes.of(e)) + " width " + e.getBbWidth()
                        + " shown " + (blendermine.server.WorldScenes.get().shown(entry.id()) != null) + " kinds "
                        + (blendermine.server.WorldScenes.get().shown(entry.id()) == null ? "" : blendermine.server.WorldScenes.get().shown(entry.id()).extraKinds()))
                .toList()));
        check("the creature is as big as the scene, for the server", until(10, () -> {
            try {
                return server(level -> level.getEntities(net.minecraft.world.entity.EntityTypes.PIG, e -> e.entityTags().contains("bmtest")).stream()
                        .anyMatch(e -> blendermine.Hitboxes.of(e) != null && e.getBbWidth() > 1.5 && Math.abs(e.getBbWidth() - blendermine.Hitboxes.of(e)[0]) < 0.05
                                && Math.abs(e.getBbHeight() - 2) < 0.05));
            } catch (Exception e) {
                return false;
            }
        }));
        check("and for the player", until(10, () -> get(() -> {
            for (var e : mc.level.entitiesForRendering()) {
                if (blendermine.client.render.Worn.of(e) != null) {
                    return e.getBbWidth() > 1.5 && Math.abs(e.getBbHeight() - 2) < 0.05;
                }
            }
            return false;
        })));
        float[] frames = get(() -> {
            for (var e : mc.level.entitiesForRendering()) {
                if (e instanceof net.minecraft.world.entity.LivingEntity living && blendermine.client.render.Worn.of(e) != null) {
                    float still = blendermine.client.render.Worn.frame(blendermine.client.render.Worn.of(e), e, 0);
                    ((blendermine.client.mixin.WalkAnimationStateAccessor) living.walkAnimation).blendermine$setSpeed(1.0F);
                    ((blendermine.client.mixin.WalkAnimationStateAccessor) living.walkAnimation).blendermine$setSpeedOld(1.0F);
                    float walking = blendermine.client.render.Worn.frame(blendermine.client.render.Worn.of(e), e, 0);
                    return new float[] {still, walking, scene().model().animation().frames};
                }
            }
            return new float[] {-1, -1, -1};
        });
        log(String.format("creature frames: %.1f still, %.1f walking, timeline %.0f", frames[0], frames[1], frames[2]));
        check("walking, it plays its action of walking", frames[1] >= frames[2]);
        sleep(600);
        shot("creatures_01_zombie");
        // a pig with its skeleton
        command("summon minecraft:pig " + (x + 3) + " " + y + " " + (z + 6) + " {NoAI:1b}");
        teleport(x + 3, y, z + 9, 180, 20);
        openBlender();
        String pig = ask("""
                bpy.ops.blendermine.rig_import(which='LOOKED')
                import time
                """, 5);
        check("the pig comes with its skeleton", waitFor(20, """
                rigs = [o for o in bpy.data.objects if o.type == 'ARMATURE' and o.get('blendermine_entity') == 'minecraft:pig']
                answer = len(rigs[0].data.bones) if rigs else 0
                """, a -> number(a) >= 6));
        back();
        // motion capture: a take while the player walks
        key(InputConstants.KEY_F4);
        sleep(300);
        press(InputConstants.KEY_W, true);
        sleep(1500);
        press(InputConstants.KEY_W, false);
        sleep(300);
        key(InputConstants.KEY_F4);
        sleep(1500);
        openBlender();
        blender("bpy.ops.blendermine.take_import()");
        check("the take comes with the skeleton of the player, animated", waitFor(30, """
                rigs = [o for o in bpy.data.objects if o.type == 'ARMATURE' and o.name.startswith('Capture')]
                moved = 0
                if rigs and rigs[0].animation_data and rigs[0].animation_data.action:
                    import math
                    from bpy_extras import anim_utils
                    rig = rigs[0]
                    bag = anim_utils.action_get_channelbag_for_slot(rig.animation_data.action, rig.animation_data.action_slot)
                    for curve in bag.fcurves:
                        if 'leg' in curve.data_path and 'rotation' in curve.data_path:
                            values = [k.co[1] for k in curve.keyframe_points]
                            moved = max(moved, max(values) - min(values))
                answer = moved
                """, a -> number(a) > 0.05));
        sleep(1000);
        shot("creatures_02_capture");
        back();
        leaveWorld();
    }

    // ---------------------------------------------------------------- survival item, cutscene, long animation

    static void play() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy, math
                scene = bpy.context.scene
                scene.frame_start, scene.frame_end = 1, 2000
                cube = bpy.data.objects['Cube']
                cube.scale = (0.5, 0.5, 0.5)
                cube.location = (0, 0, 0.5)
                cube.keyframe_insert('location', frame=1)
                cube.location = (0, 0, 3)
                cube.keyframe_insert('location', frame=2000)
                scene.blendermine_item = True
                scene.blendermine_recipe.slot_4 = 'minecraft:diamond'
                cam = scene.camera
                cam.location = (0, -8, 3)
                cam.rotation_euler = (math.radians(80), 0, 0)
                scene.blendermine_cutscene = True
                scene.blendermine_cutscene_radius = 5
                ed = scene.sequence_editor_create()
                strip = ed.strips.new_effect(name='Sub', type='TEXT', channel=1, frame_start=1, length=60)
                strip.text = 'Bonjour Blenmine'
                """);
        closeBlender();
        check("a long animation keeps its frames", until(30, () -> {
            var model = scene().model();
            return model != null && model.animation() != null && model.animation().frames >= 1900;
        }));
        log("frames: " + get(() -> scene().model().animation() == null ? -1 : scene().model().animation().frames));
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        // the cutscene: a player comes near
        teleport(x + 20, y, z, 90, 0);
        teleport(x + 2, y, z + 2, 90, 0);
        check("the cutscene starts when the player comes", until(10, () -> get(() -> blendermine.client.Cutscenes.playing())));
        sleep(800);
        var eyes = get(() -> mc.gameRenderer.mainCamera().position());
        var player = get(() -> mc.player.getEyePosition());
        log("camera " + eyes + " player " + player);
        check("the camera of the scene takes the view", eyes.distanceTo(player) > 4 && Math.abs(eyes.y - (y + 3)) < 0.6);
        shot("play_01_cutscene");
        client(() -> blendermine.client.Cutscenes.skip());
        // the scene as an item
        String name = entry.name();
        command("execute as @p run blendermine item \"" + name + "\" 2");
        sleep(500);
        check("the item is given", until(5, () -> mc.player.getMainHandItem().getCount() == 2 || mc.player.getInventory().getItem(0).getCount() == 2));
        command("gamemode survival @p");
        sleep(500);
        int before = get(() -> studio().scenes().size());
        var feet = get(() -> mc.player.blockPosition());
        var ground = feet.offset(3, -1, 0);
        client(() -> {
            mc.player.getInventory().setSelectedSlot(0);
            mc.gameMode.useItemOn(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND,
                    new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(ground).add(0, 0.5, 0), net.minecraft.core.Direction.UP, ground, false));
        });
        check("a copy of the scene is placed", until(10, () -> get(() -> studio().scenes().size()) == before + 1));
        sleep(1500);
        shot("play_02_placed");
        client(() -> blendermine.client.Cutscenes.skip()); // the copy has one too, and the player is near it
        sleep(300);
        check("one item used", get(() -> mc.player.getInventory().getItem(0).getCount()) == 1);
        client(() -> mc.player.getInventory().setSelectedSlot(4));
        press(InputConstants.KEY_LSHIFT, true);
        sleep(600);
        log("sneaking: " + get(() -> mc.player.isShiftKeyDown()));
        client(() -> mc.gameMode.useItemOn(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(ground.above()), net.minecraft.core.Direction.UP, ground, false)));
        sleep(800);
        press(InputConstants.KEY_LSHIFT, false);
        check("taken back by sneaking", until(10, () -> get(() -> studio().scenes().size()) == before));
        check("the item is back", until(5, () -> get(() -> mc.player.getInventory().countItem(net.minecraft.world.item.Items.PAPER)) == 2));
        check("its recipe is in a data pack of the world", until(15, () -> {
            try {
                return server(level -> level.getServer().getRecipeManager().getRecipes().stream()
                        .anyMatch(r -> r.id().identifier().getPath().equals("scene_" + entry.id())));
            } catch (Exception e) {
                return false;
            }
        }));
        leaveWorld();
    }

    // ---------------------------------------------------------------- pen, 3D mouse, input methods

    static void input() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                import builtins
                builtins.bm_seen = []
                class BMPressure(bpy.types.Operator):
                    bl_idname = 'wm.bm_pressure'
                    bl_label = 'pressure'
                    def modal(self, context, event):
                        if event.type == 'MOUSEMOVE':
                            builtins.bm_seen.append(event.pressure)
                        return {'PASS_THROUGH'} if len(builtins.bm_seen) < 200 else {'FINISHED'}
                    def invoke(self, context, event):
                        context.window_manager.modal_handler_add(self)
                        return {'RUNNING_MODAL'}
                bpy.utils.register_class(BMPressure)
                bpy.ops.wm.bm_pressure('INVOKE_DEFAULT')
                """);
        move(0.5, 0.5);
        Devices.pretend(new int[] {0, Float.floatToIntBits(0.37F), Float.floatToIntBits(0.2F), 0, 1});
        for (int i = 0; i < 6; i++) {
            move(0.5 + i * 0.01, 0.5);
        }
        String pressure = ask("import builtins\nanswer = '%.3f' % (builtins.bm_seen[-1] if builtins.bm_seen else -1)", 5);
        log("pressure " + pressure);
        check("Blender feels the pressure of the pen", Math.abs(number(pressure) - 0.37) < 0.01);
        Devices.pretend(new int[] {0, Float.floatToIntBits(1), 0, 0, 0});
        String before = ask("""
                rv = [a for a in window.screen.areas if a.type == 'VIEW_3D'][0].spaces.active.region_3d
                answer = '%.4f %.4f %.4f %.4f' % tuple(rv.view_rotation)
                """, 5);
        move(0.5, 0.5);
        for (int i = 0; i < 20; i++) {
            Devices.pretend(new int[] {1, 0, 0, 0, 0, 300, 0});
            move(0.5, 0.5 + (i % 2) * 0.001);
            sleep(30);
        }
        Devices.pretend(new int[] {1, 0, 0, 0, 0, 0, 0});
        move(0.5, 0.5);
        sleep(500);
        String after = ask("""
                rv = [a for a in window.screen.areas if a.type == 'VIEW_3D'][0].spaces.active.region_3d
                answer = '%.4f %.4f %.4f %.4f' % tuple(rv.view_rotation)
                """, 5);
        log("3D mouse: " + before + " -> " + after);
        check("a 3D mouse turns the view", !before.isEmpty() && !before.equals(after));
        blender("""
                text = bpy.data.texts.new('IME')
                area.ui_type = 'TEXT_EDITOR'
                area.spaces.active.text = text
                """);
        move(0.5, 0.4);
        button(0);
        client(() -> {
            BlenderScreen screen = BlenderScreen.active();
            screen.preeditUpdated(new net.minecraft.client.input.PreeditEvent("にほんご", 4, java.util.List.of("にほんご"), 0));
        });
        sleep(400);
        shot("input_01_composing");
        client(() -> {
            BlenderScreen screen = BlenderScreen.active();
            screen.preeditUpdated(null); // what the game gives when composing ends
            for (int code : "日本語".codePoints().toArray()) {
                screen.charTyped(new net.minecraft.client.input.CharacterEvent(code));
            }
        });
        sleep(800);
        String typed = ask("answer = bpy.data.texts['IME'].as_string()", 5);
        check("what an input method composed is typed in Blender", typed.contains("日本語"));
        shot("input_02_typed");
        back();
        leaveWorld();
    }

    // ---------------------------------------------------------------- the library of the Asset Browser

    static void library() throws Exception {
        newWorld();
        openBlender();
        Path file = Path.of(System.getProperty("user.home"), ".blendermine", "assets", "Minecraft.blend");
        long before = Files.exists(file) ? Files.getLastModifiedTime(file).toMillis() : 0;
        blender("bpy.ops.blendermine.library()");
        check("the library is written", until(300, () -> {
            try {
                return Files.exists(file) && Files.getLastModifiedTime(file).toMillis() > before && Files.size(file) > 500_000;
            } catch (Exception e) {
                return false;
            }
        }));
        check("it is in the Asset Browser", waitFor(20, """
                answer = 1 if any(l.name == 'Minecraft' for l in bpy.context.preferences.filepaths.asset_libraries) else 0
                """, "1"::equals));
        String counted = ask("""
                import subprocess, os
                path = os.path.join(os.path.expanduser('~'), '.blendermine', 'assets', 'Minecraft.blend')
                with bpy.data.libraries.load(path, assets_only=True) as (data_from, data_to):
                    answer = '%d %d' % (len(data_from.objects), len(data_from.collections))
                """, 30);
        log("library: " + counted);
        String[] n = counted.split(" ");
        check("blocks and items as assets (" + counted + ")", n.length == 2 && number(n[0]) > 800);
        check("creatures as assets", n.length == 2 && number(n[1]) > 30);
        back();
        leaveWorld();
    }
}
