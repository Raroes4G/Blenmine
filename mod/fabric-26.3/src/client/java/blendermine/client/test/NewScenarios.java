package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.TexturePack;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;

/** The ideas of 0.3: painted textures of the game, roughness and metal from nodes... */
final class NewScenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    private NewScenarios() {}

    /** What scripts may do now: make and lead creatures, give redstone and items, talk to each other, show buttons. */
    static void powers() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                from blendermine_bridge import scripts
                cube = bpy.data.objects['Cube']
                cube.name = 'Boss'
                cube.location = (0, 6, 2)
                scripts.create(cube, 'TRIGGER', True).from_string(
                    'def on_start():\\n'
                    '    state.pig = world.spawn("pig", (0, 9, 0), name="Rosa").id\\n'
                    '    obj.emit_redstone(True, below=2)\\n'
                    '    obj.send("Helper", "hello", 42)\\n'
                    'def on_enter(player):\\n'
                    '    player.give("diamond", 3)\\n'
                    '    obj.show_buttons(player, ["Haut", "Bas"], "Ascenseur")\\n'
                    'def on_button(player, label):\\n'
                    '    if label == "Bas":\\n'
                    '        world.set_block((0, 6, 5), "diamond_block")\\n'
                    '        for c in world.creatures((0, 9, 0), 6, "pig"):\\n'
                    '            c.move_to((4, 9, 0))\\n'
                    '        obj.particles("heart", 10)\\n')
                bpy.ops.mesh.primitive_cube_add(size=1, location=(6, 6, 0.5))
                helper = bpy.context.object
                helper.name = 'Helper'
                scripts.create(helper, 'TRIGGER', True).from_string(
                    'def on_message(sender, message, value):\\n'
                    '    if message == "hello" and value == 42:\\n'
                    '        world.set_block((6, 6, 4), "gold_block")\\n')
                """);
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        check("a message went from one object to the other", until(20, () -> block(x + 6, y + 4, z - 6).equals("minecraft:gold_block")));
        check("redstone under the object", until(5, () -> block(x, y, z - 6).equals("minecraft:redstone_block")));
        check("a pig called Rosa was made", until(5, () -> !blockless(() -> server(level -> level.getEntities(net.minecraft.world.entity.EntityTypes.PIG,
                p -> p.hasCustomName() && p.getCustomName().getString().equals("Rosa")).isEmpty()))));
        teleport(x, y, z - 4, 180, 10);
        check("buttons on the screen", until(10, () -> get(() -> mc.gui.screen() instanceof blendermine.client.screen.ButtonsScreen)));
        shot("powers_01_buttons");
        check("three diamonds given", get(() -> mc.player.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND)) == 3);
        client(() -> mc.gui.screen().children().stream().filter(w -> w instanceof net.minecraft.client.gui.components.Button b
                && b.getMessage().getString().equals("Bas")).findFirst().ifPresent(w -> ((net.minecraft.client.gui.components.Button) w).onPress(null)));
        check("the button was answered", until(10, () -> block(x, y + 5, z - 6).equals("minecraft:diamond_block")));
        sleep(1500);
        shot("powers_02_after");
        leaveWorld();
    }

    private static boolean blockless(java.util.concurrent.Callable<Boolean> task) {
        try {
            return task.call();
        } catch (Exception e) {
            return true;
        }
    }

    static String block(double x, double y, double z) {
        try {
            return server(level -> net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                    level.getBlockState(net.minecraft.core.BlockPos.containing(x, y, z)).getBlock()).toString());
        } catch (Exception e) {
            return "";
        }
    }

    /** A scene held as a sword, then worn as a helmet by a zombie. */
    static void items() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']
                cube.scale = (0.15, 0.15, 0.6)
                cube.location = (0, 0, 0)
                m = bpy.data.materials.new('Glow')
                m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (0.1, 0.9, 1.0, 1)
                cube.data.materials.clear()
                cube.data.materials.append(m)
                bpy.ops.mesh.primitive_uv_sphere_add(radius=0.3, location=(0, 0, 0.6))
                bpy.context.object.data.materials.append(m)
                """);
        closeBlender();
        String id = scene().entry().id();
        command("blendermine replace " + id + " item minecraft:diamond_sword");
        command("give @p minecraft:diamond_sword");
        sleep(1500);
        int before = blendermine.client.render.SceneItems.drawn;
        check("the scene is drawn as the sword", until(10, () -> blendermine.client.render.SceneItems.drawn > before + 5));
        shot("items_01_held");
        command("blendermine replace " + id + " item minecraft:diamond_helmet");
        teleport(scene().entry().x(), scene().entry().y(), scene().entry().z(), 180, 10);
        sleep(500);
        command("execute as @p at @s run summon minecraft:zombie ~ ~ ~-3 {NoAI:1b,Rotation:[0f,0f],equipment:{head:{id:\"minecraft:diamond_helmet\",count:1}}}");
        sleep(1500);
        int helmets = blendermine.client.render.SceneItems.drawn;
        sleep(1000);
        check("the scene is worn as a helmet", blendermine.client.render.SceneItems.drawn > helmets + 5);
        shot("items_02_helmet");
        leaveWorld();
    }

    /** A speaker loops a sound where it stands; a film plays on a screen. */
    static void media() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy, math, os, struct, tempfile, wave
                folder = tempfile.gettempdir()
                tone = os.path.join(folder, 'bm_tone.wav')
                with wave.open(tone, 'wb') as w:
                    w.setnchannels(1); w.setsampwidth(2); w.setframerate(22050)
                    w.writeframes(b''.join(struct.pack('<h', int(8000 * math.sin(i * 440 * 2 * math.pi / 22050))) for i in range(22050)))
                bpy.ops.object.speaker_add(location=(0, 4, 1))
                speaker = bpy.context.object
                speaker.data.sound = bpy.data.sounds.load(tone)
                speaker.data.distance_max = 20
                # a film of three seconds: the colour of the world changes
                film = bpy.data.scenes.new('film maker')
                film.render.engine = 'BLENDER_WORKBENCH'
                film.render.resolution_x, film.render.resolution_y = 320, 180
                film.frame_start, film.frame_end = 1, 72
                film.world = bpy.data.worlds.new('film sky')
                film.display.shading.background_type = 'WORLD'
                for frame, colour in ((1, (1, 0, 0)), (36, (0, 0, 1)), (72, (0, 1, 0))):
                    film.world.color = colour
                    film.world.keyframe_insert('color', frame=frame)
                film.render.image_settings.media_type = 'VIDEO'
                film.render.image_settings.file_format = 'FFMPEG'
                film.render.ffmpeg.format, film.render.ffmpeg.codec = 'MPEG4', 'H264'
                film.render.filepath = os.path.join(folder, 'bm_film_')
                cam = bpy.data.objects.new('film cam', bpy.data.cameras.new('film cam'))
                film.collection.objects.link(cam)
                film.camera = cam
                film.sequence_editor_create().strips.new_sound('tone', tone, 1, 1)
                film.render.ffmpeg.audio_codec = 'AAC'
                bpy.ops.render.render(animation=True, scene=film.name)
                path = film.render.frame_path(frame=1)
                print('BM FILM', path, os.path.exists(path), flush=True)
                bpy.data.scenes.remove(film)
                bpy.ops.mesh.primitive_plane_add(size=2, location=(3, 4, 1.5), rotation=(math.radians(90), 0, 0))
                screen = bpy.context.object
                m = bpy.data.materials.new('Screen')
                tex = m.node_tree.nodes.new('ShaderNodeTexImage')
                tex.image = bpy.data.images.load(path)
                tex.image.source = 'MOVIE'
                m.node_tree.links.new(tex.outputs['Color'], m.node_tree.nodes['Principled BSDF'].inputs['Base Color'])
                screen.data.materials.append(m)
                """);
        check("the film comes as images", until(90, () -> {
            var model = scene().model();
            return model != null && model.textures().stream().anyMatch(t -> t.frames() > 5);
        }));
        check("as JPEG, sharper", get(() -> scene().model().textures().stream().anyMatch(t -> blendermine.core.scene.Films.encoded(t) && t.width() == 512)));
        check("with its sound", until(30, () -> get(() -> scene().model().speakers().size()) >= 2));
        closeBlender();
        var entry = scene().entry();
        teleport(entry.x() + 1.5, entry.y(), entry.z() - 1, 180, 0);
        check("the speaker and the film are heard", until(10, () -> get(blendermine.client.render.SceneSounds::playing) > 1));
        sleep(1200);
        shot("media_01_screen");
        sleep(1500);
        shot("media_02_screen_later");
        teleport(entry.x() + 200, entry.y(), entry.z(), 180, 0);
        check("far away it stops", until(10, () -> get(blendermine.client.render.SceneSounds::playing) == 0));
        leaveWorld();
    }

    /** A platform takes two blocks, rides away turning a quarter, and puts them down. */
    static void cargo() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                from blendermine_bridge import scripts
                cube = bpy.data.objects['Cube']
                cube.name = 'Lift'
                cube.location = (0.5, 6.5, 0.25)
                cube.scale = (1, 1, 0.25)
                scripts.create(cube, 'TRIGGER', True).from_string(
                    'def on_start():\\n'
                    '    world.set_block((0.5, 6.5, 1.5), "oak_log[axis=x]")\\n'
                    '    world.set_block((0.5, 6.5, 2.5), "glowstone")\\n'
                    '    state.carried = obj.carry_blocks(2)\\n'
                    '    state.t = 0\\n'
                    'def on_tick():\\n'
                    '    state.t += 1\\n'
                    '    if state.t <= 40:\\n'
                    '        obj.location = obj.location + Vector((0.1, 0, 0.05))\\n'
                    '        obj.rotation = obj.rotation + Vector((0, 0, 90 / 40))\\n'
                    '    elif state.t == 60:\\n'
                    '        state.put = obj.drop_blocks()\\n'
                    '        world.set_block((0, 0, 6), "diamond_block" if state.carried == 2 and state.put == 2 else "dirt")\\n')
                """);
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        teleport(x + 2.5, y, z - 1, 180, 15);
        check("the blocks left the world", until(10, () -> block(x + 0.5, y + 1.5, z - 6.5).equals("minecraft:air")
                && !blockless(() -> server(level -> level.getEntities(net.minecraft.world.entity.EntityTypes.BLOCK_DISPLAY, d -> true).isEmpty()))));
        sleep(800);
        shot("cargo_01_riding");
        check("both put down", until(10, () -> block(x, y + 6, z).equals("minecraft:diamond_block")));
        // 4 blocks east, 2 up, turned a quarter: the log lies along z now
        check("the log is where the platform stopped", block(x + 4.5, y + 3.5, z - 6.5).equals("minecraft:oak_log"));
        check("the log turned with it", server(level -> level.getBlockState(net.minecraft.core.BlockPos.containing(x + 4.5, y + 3.5, z - 6.5))
                .getOptionalValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS).orElse(null)) == net.minecraft.core.Direction.Axis.Z);
        check("the glowstone over it", block(x + 4.5, y + 4.5, z - 6.5).equals("minecraft:glowstone"));
        sleep(500);
        shot("cargo_02_put_down");
        leaveWorld();
    }

    /** A zombie made with the look of a scene; pigs given it afterwards. */
    static void looks() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']
                cube.scale = (0.4, 0.4, 0.9)
                cube.location = (0, 0, 0.9)
                m = bpy.data.materials.new('Purple')
                m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (0.5, 0.1, 0.9, 1)
                cube.data.materials.clear()
                cube.data.materials.append(m)
                bpy.ops.mesh.primitive_cone_add(radius1=0.4, depth=0.6, location=(0, 0, 2.1))
                """);
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        teleport(x, y, z + 6, 180, 10);
        command("execute positioned " + x + " " + y + " " + (z + 2) + " run blendermine creature \"" + entry.name() + "\" minecraft:zombie");
        command("summon minecraft:pig " + (x + 2) + " " + y + " " + (z + 2) + " {NoAI:1b}");
        command("summon minecraft:pig " + (x - 2) + " " + y + " " + (z + 2) + " {NoAI:1b}");
        sleep(500);
        command("blendermine look \"" + entry.name() + "\" @e[type=minecraft:pig]");
        check("three creatures look like the scene", until(10, () -> get(() -> {
            int n = 0;
            for (var e : mc.level.entitiesForRendering()) {
                if (blendermine.client.render.Worn.of(e) == scene()) {
                    n++;
                }
            }
            return n;
        }) == 3));
        check("the scene left its place", get(() -> scene().entry().wearer()).equals("creatures"));
        sleep(800);
        shot("looks_01_creatures");
        command("blendermine unlook @e[type=minecraft:pig]");
        check("the pigs look like pigs again", until(10, () -> get(() -> {
            int n = 0;
            for (var e : mc.level.entitiesForRendering()) {
                if (blendermine.client.render.Worn.of(e) == scene()) {
                    n++;
                }
            }
            return n;
        }) == 1));
        sleep(500);
        shot("looks_02_pigs_again");
        leaveWorld();
    }

    /** Water, lava, a chest and a sign go to Blender with the blocks around them. */
    static void imports() throws Exception {
        newWorld();
        var feet = get(() -> mc.player.blockPosition());
        int x = feet.getX() + 4, y = feet.getY(), z = feet.getZ() + 4;
        command("fill " + x + " " + (y - 1) + " " + z + " " + (x + 4) + " " + (y - 1) + " " + (z + 4) + " stone");
        command("setblock " + (x + 1) + " " + (y - 1) + " " + (z + 1) + " water");
        command("setblock " + (x + 3) + " " + (y - 1) + " " + (z + 1) + " lava");
        command("setblock " + (x + 1) + " " + y + " " + (z + 3) + " chest");
        command("setblock " + (x + 3) + " " + y + " " + (z + 3) + " oak_sign");
        sleep(2000);
        openBlender();
        var entry = scene().entry();
        int water = get(() -> quads(new net.minecraft.core.BlockPos(x + 1, y - 1, z + 1)));
        int chest = get(() -> quads(new net.minecraft.core.BlockPos(x + 1, y, z + 3)));
        int sign = get(() -> quads(new net.minecraft.core.BlockPos(x + 3, y, z + 3)));
        check("water comes (" + water + " faces)", water >= 2);
        check("the chest comes as its shape at least (" + chest + " faces)", chest >= 6);
        check("the sign comes as its shape (" + sign + " faces)", sign >= 6);
        client(() -> studio().toBlender(blendermine.client.bridge.BlockExport.blocks(mc.level, entry, new net.minecraft.core.BlockPos(x, y - 1, z),
                new net.minecraft.core.BlockPos(x + 4, y, z + 4), false)));
        sleep(3000);
        blender("""
                import bpy, os
                obj = bpy.data.objects.get('Minecraft')
                with open(os.path.join(os.environ['TEMP'], 'bm_imports.txt'), 'w') as f:
                    f.write('%d' % (len(obj.data.polygons) if obj else -1))
                with open(os.path.join(os.environ['TEMP'], 'bm_imports_names.txt'), 'w') as f:
                    f.write(','.join(sorted(m.name for m in obj.data.materials)) if obj else '')
                for area in bpy.context.window.screen.areas:
                    if area.type == 'VIEW_3D':
                        with bpy.context.temp_override(area=area, region=area.regions[-1]):
                            bpy.ops.view3d.view_selected()
                """);
        Path stats = Path.of(System.getenv("TEMP"), "bm_imports.txt");
        check("Blender has the blocks", until(20, () -> faces(stats) > 30));
        String names = Files.readString(Path.of(System.getenv("TEMP"), "bm_imports_names.txt"));
        System.out.println("BMTEST materials " + names);
        check("a material for each block", names.contains("minecraft:stone") && names.contains("minecraft:chest") && names.contains("minecraft:water"));
        sleep(1500);
        shot("imports_01_blender");
        Files.deleteIfExists(stats);
        closeBlender();
        leaveWorld();
    }

    private static int faces(Path stats) {
        try {
            return Integer.parseInt(Files.readString(stats).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private static int quads(net.minecraft.core.BlockPos pos) {
        var message = blendermine.client.bridge.BlockExport.blocks(mc.level, scene().entry(), pos, pos, false);
        return message == null ? 0 : message.integer("quads");
    }

    /** A scene exported as a structure file, placed again by the game's own command. */
    static void structure() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']
                cube.location = (0, 0, 1)
                m = bpy.data.materials.new('gold_block')
                cube.data.materials.clear()
                cube.data.materials.append(m)
                """);
        closeBlender();
        var entry = scene().entry();
        command("blendermine export \"" + entry.name() + "\"");
        Path file = get(() -> mc.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.GENERATED_DIR)
                .resolve("minecraft/structure/scene_1.nbt").toAbsolutePath().normalize());
        check("the structure file is written", until(10, () -> Files.exists(file)));
        check("and the data pack", until(5, () -> Files.exists(file.getParent().getParent().getParent().getParent().resolve("datapacks/blendermine_structures/pack.mcmeta"))));
        int x = (int) Math.floor(entry.x()) + 10, y = (int) Math.floor(entry.y()), z = (int) Math.floor(entry.z());
        command("place template minecraft:scene_1 " + x + " " + y + " " + z);
        check("the game places it: gold blocks", until(10, () -> block(x, y, z).equals("minecraft:gold_block")
                && block(x + 1, y + 1, z + 1).equals("minecraft:gold_block")));
        check("the scene's place is untouched", block(entry.x(), entry.y() + 0.5, entry.z()).equals("minecraft:air"));
        teleport(x + 1, y, z + 6, 180, 15);
        sleep(1000);
        shot("structure_01_placed");
        leaveWorld();
    }

    /** Nodes instead of Python: a block at the start, another after three seconds counted by the nodes. */
    static void logic() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy, os
                cube = bpy.data.objects['Cube']
                bpy.context.view_layer.objects.active = cube
                tree = bpy.data.node_groups.new('Door', 'BlenderMineLogicTree')
                n = tree.nodes
                start = n.new('BMLogicStart'); start.location = (0, 300)
                put = n.new('BMLogicSetBlock'); put.block = 'gold_block'; put.offset = (0, 0, 3)
                tick = n.new('BMLogicTick'); tick.every = 20; tick.location = (0, 0)
                count = n.new('BMLogicRemember'); count.key = 'n'; count.value = '1'; count.add = True
                enough = n.new('BMLogicIs'); enough.key = 'n'; enough.value = '3'; enough.at_least = True
                more = n.new('BMLogicSetBlock'); more.block = 'diamond_block'; more.offset = (0, 0, 4)
                l = tree.links
                l.new(start.outputs[0], put.inputs[0])
                l.new(tick.outputs[0], count.inputs[0])
                l.new(count.outputs[0], enough.inputs[0])
                l.new(enough.outputs[0], more.inputs[0])
                cube.blendermine_logic = tree
                text = bpy.data.texts['Logic Door.py']
                with open(os.path.join(os.environ['TEMP'], 'bm_logic.py'), 'w', encoding='utf-8') as f:
                    f.write(text.as_string() + '#assigned=%s' % (cube.blendermine_script == text))
                for area in bpy.context.window.screen.areas:
                    if area.type == 'VIEW_3D':
                        area.ui_type = 'BlenderMineLogicTree'
                        area.spaces[0].node_tree = tree
                        break
                """);
        Path code = Path.of(System.getenv("TEMP"), "bm_logic.py");
        check("the nodes wrote a script", until(10, () -> Files.exists(code)));
        sleep(300);
        String text = Files.readString(code);
        System.out.println("BMTEST script\n" + text);
        check("given to the object", text.contains("#assigned=True"));
        sleep(1500);
        shot("logic_01_nodes");
        Files.deleteIfExists(code);
        closeBlender();
        var entry = scene().entry();
        check("on start: gold", until(10, () -> block(entry.x(), entry.y() + 3.5, entry.z()).equals("minecraft:gold_block")));
        check("after three seconds: diamond", until(10, () -> block(entry.x(), entry.y() + 4.5, entry.z()).equals("minecraft:diamond_block")));
        leaveWorld();
    }

    /** A sphere that loses its faces as the timeline plays: sent as a flipbook of whole meshes. */
    static void flipbook() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                bpy.ops.mesh.primitive_uv_sphere_add(radius=1.5, location=(0, 0, 2), segments=48, ring_count=24)
                ball = bpy.context.object
                ball.name = 'Ball'
                d = ball.modifiers.new('Less', 'DECIMATE')
                d.ratio = 1.0
                d.keyframe_insert('ratio', frame=1)
                d.ratio = 0.02
                d.keyframe_insert('ratio', frame=600)
                scene = bpy.context.scene
                scene.frame_start, scene.frame_end = 1, 600
                """);
        closeBlender();
        java.util.function.IntSupplier book = () -> {
            var model = scene().model();
            var found = model == null || model.animation() == null ? null : model.animation().books.get("Ball");
            return found == null ? 0 : found.pages();
        };
        check("pages of the flipbook came", until(60, () -> get(book::getAsInt) == 600));
        long pages = get(book::getAsInt);
        int first = get(() -> scene().model().animation().books.get("Ball").at(0).corners()), last = get(() -> scene().model().animation().books.get("Ball").at(599).corners());
        System.out.println("BMTEST corners " + first + " " + last + ", bytes " + get(() -> scene().model().animation().bytes()));
        check("a page of its own at each frame", first > 5000 && last < 400);
        System.out.println("BMTEST pages " + pages);
        var entry = scene().entry();
        command("blendermine play \"" + entry.name() + "\"");
        teleport(entry.x(), entry.y() + 1, entry.z() + 6, 180, 5);
        check("it plays", until(10, () -> get(() -> studio().animates(scene()))));
        for (int i = 1; i <= 4; i++) {
            sleep(450);
            shot("flipbook_0" + i);
        }
        leaveWorld();
    }

    /** A pig filmed while it walks, then gone: Blender gets the camera, MC Renderer brings the pig back in the film. */
    static void take() throws Exception {
        newWorld();
        decorate();
        turn(180, 8);
        command("execute as @p at @s run summon minecraft:pig ~-3 ~ ~-6 {NoAI:1b,Tags:[\"actor\"]}");
        sleep(1000);
        int before = get(() -> blendermine.client.Recorder.recording() ? 1 : 0);
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F4);
        check("filming", until(5, blendermine.client.Recorder::recording));
        for (int i = 0; i < 40; i++) {
            command("execute as @e[tag=actor] at @s run tp @s ~0.15 ~ ~ ~5 ~");
            turn(180 + i * 0.5F, 8);
            sleep(50);
        }
        key(com.mojang.blaze3d.platform.InputConstants.KEY_F4);
        check("stopped", until(5, () -> !blendermine.client.Recorder.recording()) && before == 0);
        java.nio.file.Path folder = blendermine.client.Recorder.folder();
        check("the take is kept", until(5, () -> {
            try (var files = java.nio.file.Files.list(folder)) {
                return files.anyMatch(f -> f.toString().endsWith(".json.gz"));
            } catch (java.io.IOException e) {
                return false;
            }
        }));
        command("kill @e[tag=actor]");
        sleep(500);
        openBlender();
        blender("""
                import bpy
                print('BM IMPORT', bpy.ops.blendermine.take_import())
                """);
        sleep(3000);
        blender("""
                import bpy, os
                scene = window.scene
                print('BM TAKE', scene.get('blendermine_recording'), scene.camera and scene.camera.name, scene.frame_start, scene.frame_end,
                      len([o for o in scene.objects if o.get('blendermine_entity') == 'minecraft:pig']))
                scene.view_settings.view_transform = 'Standard'
                scene.render.resolution_x, scene.render.resolution_y = 640, 360
                scene.frame_set((scene.frame_start + scene.frame_end) // 2)
                scene.render.filepath = os.path.join(os.environ.get('TEMP', '.'), 'bm_take.png')
                bpy.ops.render.render(write_still=True)
                print('BM TAKE RENDER', os.path.getsize(scene.render.filepath), flush=True)
                """);
        check("the pig is played again", until(30, () -> blendermine.client.Replay.puppets() > 0));
        check("the film frame is there", until(30, () -> java.nio.file.Files.exists(java.nio.file.Path.of(System.getenv("TEMP"), "bm_take.png"))));
        shot("take_01_blender");
        closeBlender();
        sleep(6000);
        check("the copies are gone afterwards", get(() -> blendermine.client.Replay.puppets() == 0));
        shot("take_02_world");
        leaveWorld();
    }

    /** Oak planks painted shiny in Blender become a LabPBR resource pack; procedural roughness becomes an image. */
    static void pbr() throws Exception {
        Path pack = TexturePack.folder();
        if (Files.exists(pack)) {
            try (var files = Files.walk(pack)) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        newWorld();
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']
                cube.location = (0, 3, 1)
                m = bpy.data.materials.new('Rusty')
                t = m.node_tree
                noise = t.nodes.new('ShaderNodeTexNoise')
                t.links.new(noise.outputs['Fac'], t.nodes['Principled BSDF'].inputs['Roughness'])
                t.nodes['Principled BSDF'].inputs['Metallic'].default_value = 1
                cube.data.materials.clear()
                cube.data.materials.append(m)
                print('BM PAINT', bpy.ops.blendermine.paint(size='128'))
                print('BM ASK', bpy.ops.blendermine.texture_new('EXEC_DEFAULT', path='block/oak_planks'))
                """);
        check("the surface image is sent", until(60, () -> {
            var model = scene().model();
            var mesh = model == null ? null : model.mesh("Cube");
            if (mesh == null || mesh.ranges().isEmpty()) {
                return false;
            }
            var material = model.material(mesh.ranges().iterator().next().material());
            return material != null && !material.surface().isEmpty() && model.texture(material.surface()) != null;
        }));
        sleep(3000);
        // painted when the mod was called BlenderMine: it must come along
        Path before = pack.resolveSibling("BlenderMine"), old = Path.of("assets/minecraft/textures/block/old_paint.txt");
        Files.createDirectories(before.resolve(old).getParent());
        Files.writeString(before.resolve(old), "painted before");
        Files.writeString(before.resolve("pack.mcmeta"), "{}");
        blender("""
                import bpy, numpy as np
                obj = bpy.data.objects.get('Texture block/oak_planks')
                print('BM TEXTURE OBJECT', obj is not None, obj and len(obj.data.polygons))
                rough = bpy.data.images['MC block/oak_planks roughness']
                metal = bpy.data.images['MC block/oak_planks metal']
                w, h = rough.size
                values = np.ones((h, w, 4), dtype=np.float32)
                values[:, : w // 2, :3] = 0.1
                rough.pixels.foreach_set(values.ravel())
                metal.pixels.foreach_set(np.ones(w * h * 4, dtype=np.float32))
                print('BM WRITE', bpy.ops.blendermine.texture_write())
                """);
        Path color = pack.resolve("assets/minecraft/textures/block/oak_planks.png"), specular = pack.resolve("assets/minecraft/textures/block/oak_planks_s.png");
        check("the textures are written", until(30, () -> Files.exists(color) && Files.exists(specular) && Files.exists(pack.resolve("pack.mcmeta"))));
        check("no relief was painted", !Files.exists(pack.resolve("assets/minecraft/textures/block/oak_planks_n.png")));
        check("the pack is on", until(30, () -> mc.getResourcePackRepository().getSelectedIds().contains("file/" + TexturePack.NAME)));
        check("the older pack took the new name with its textures", Files.exists(pack.resolve(old)) && !Files.exists(before));
        var commands = mc.getSingleplayerServer().getCommands().getDispatcher().getRoot();
        check("the command answers to both names", commands.getChild("blenmine") != null && commands.getChild("blendermine") != null
                && commands.getChild("blenmine").getChildren().size() == commands.getChild("blendermine").getChildren().size());
        try (var image = com.mojang.blaze3d.platform.NativeImage.read(Files.readAllBytes(specular))) {
            int left = image.getPixel(1, 1), right = image.getPixel(image.getWidth() - 2, 1);
            log("specular left " + Integer.toHexString(left) + " right " + Integer.toHexString(right));
            check("smooth on the left, rough on the right, metal", (left >> 16 & 255) > 150 && (right >> 16 & 255) < 10 && (left >> 8 & 255) == 255);
        }
        sleep(4000);
        shot("pbr_01_blender");
        closeBlender();
        shot("pbr_02_world");
        leaveWorld();
        try (var files = Files.walk(pack)) { // the next tests see vanilla planks
            files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
        client(() -> {
            var selected = new java.util.ArrayList<>(mc.getResourcePackRepository().getSelectedIds());
            selected.remove("file/" + TexturePack.NAME);
            mc.getResourcePackRepository().setSelected(selected);
            mc.options.updateResourcePacks(mc.getResourcePackRepository());
        });
        sleep(3000);
    }
}
