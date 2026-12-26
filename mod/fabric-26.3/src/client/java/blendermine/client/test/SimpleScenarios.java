package blendermine.client.test;

import static blendermine.client.test.LightScenario.light;
import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.blender;
import static blendermine.client.test.WorldScenarios.closeBlender;
import static blendermine.client.test.WorldScenarios.openBlender;
import static blendermine.client.test.WorldScenarios.server;
import static blendermine.client.test.WorldScenarios.teleport;

import blendermine.core.world.SceneEntry;
import java.util.Locale;
import net.minecraft.client.Minecraft;

/** The five simple ones of 0.3.2: light in shades, things held and on the ground in Blender, undo, versions, one file. */
final class SimpleScenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    private SimpleScenarios() {}

    /** A long wall with a torch at one end, at night: bright there, dark at the other end. Then half in a cave, by day. */
    static void shades() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']
                cube.scale = (12, 0.4, 2)
                cube.location = (0, 0, 2)
                for o in [o for o in bpy.data.objects if o.type == 'LIGHT']:
                    bpy.data.objects.remove(o)
                """);
        closeBlender();
        SceneEntry entry = scene().entry();
        int x = (int) entry.x(), y = (int) entry.y(), z = (int) entry.z();
        command("time set midnight");
        teleport(x, y, z + 14, 180, 0);
        sleep(1500);
        double dark = light(0.5, 0.45);
        command("setblock " + (x - 10) + " " + y + " " + (z + 2) + " minecraft:torch");
        sleep(2500);
        shot("shades_01_torch");
        double near = light(0.18, 0.45), middle = light(0.5, 0.45), far = light(0.82, 0.45);
        log(String.format(Locale.ROOT, "without a torch %.0f; near %.0f, middle %.0f, far %.0f", dark, near, middle, far));
        check("bright near the torch", near > dark + 35);
        check("less in the middle", middle < near - 15 && middle > far - 3);
        check("dark at the other end", far < dark + 12);

        command("setblock " + (x - 10) + " " + y + " " + (z + 2) + " minecraft:air");
        command("time set noon");
        // the left half under stone
        command("fill " + (x - 16) + " " + (y + 5) + " " + (z - 9) + " " + x + " " + (y + 6) + " " + (z + 9) + " minecraft:stone");
        command("fill " + (x - 16) + " " + y + " " + (z - 9) + " " + (x - 14) + " " + (y + 5) + " " + (z + 9) + " minecraft:stone");
        command("fill " + (x - 16) + " " + y + " " + (z - 9) + " " + x + " " + (y + 5) + " " + (z - 7) + " minecraft:stone");
        command("fill " + (x - 16) + " " + y + " " + (z + 7) + " " + x + " " + (y + 5) + " " + (z + 9) + " minecraft:stone");
        command("fill " + (x - 10) + " " + y + " " + (z + 7) + " " + (x + 1) + " " + (y + 4) + " " + (z + 9) + " minecraft:glass");
        sleep(3000);
        shot("shades_02_cave");
        teleport(x - 4, y, z + 5, 180, 0);
        sleep(2500);
        shot("shades_03_inside");
        double inside = light(0.2, 0.4), opening = light(0.9, 0.4);
        log(String.format(Locale.ROOT, "by day: deep inside %.0f, near the opening %.0f", inside, opening));
        check("darker deep inside", inside < opening - 15);
        leaveWorld();
    }

    /** What creatures hold and wear, and what lies on the ground, in the MC Viewport. */
    static void held() throws Exception {
        newWorld();
        command("execute as @p at @s run tp @s ~ ~ ~ 180 10");
        sleep(800);
        command("execute as @p at @s run summon minecraft:zombie ~-2 ~ ~-7 {NoAI:1b,PersistenceRequired:1b,equipment:{mainhand:{id:\"minecraft:diamond_sword\",count:1},"
                + "offhand:{id:\"minecraft:shield\",count:1},head:{id:\"minecraft:golden_helmet\",count:1},chest:{id:\"minecraft:iron_chestplate\",count:1}}}");
        command("execute as @p at @s run summon minecraft:skeleton ~0 ~ ~-7 {NoAI:1b,PersistenceRequired:1b,equipment:{mainhand:{id:\"minecraft:bow\",count:1},"
                + "head:{id:\"minecraft:carved_pumpkin\",count:1}}}");
        command("execute as @p at @s run summon minecraft:item ~1.5 ~ ~-5 {NoGravity:1b,Item:{id:\"minecraft:apple\",count:1},PickupDelay:32767,Age:-32768}");
        command("execute as @p at @s run summon minecraft:item ~2.5 ~ ~-5 {NoGravity:1b,Item:{id:\"minecraft:crafting_table\",count:20},PickupDelay:32767,Age:-32768}");
        command("execute as @p at @s run summon minecraft:item ~3.5 ~ ~-5 {NoGravity:1b,Item:{id:\"minecraft:grass_block\",count:1},PickupDelay:32767,Age:-32768}");
        command("execute as @p at @s run summon minecraft:block_display ~2 ~ ~-8 {block_state:{id:\"minecraft:furnace\"}}");
        command("execute as @p at @s run summon minecraft:falling_block ~4 ~1 ~-8 {NoGravity:1b,Time:-1000000,BlockState:{Name:\"minecraft:sand\"}}");
        command("item replace entity @p weapon.mainhand with minecraft:golden_axe");
        sleep(1500);
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK));
        sleep(500);
        shot("held_01_game");
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON));
        openBlender();
        blender("bpy.data.objects.remove(bpy.data.objects['Cube'])\narea.ui_type = 'MC_VIEW_3D'");
        check("the world is in Blender", until(60, () -> blendermine.client.bridge.WorldFeed.INSTANCE.complete()));
        sleep(1500);
        closeSplash();
        blender("bpy.ops.blendermine.player_view()\narea.spaces.active.shading.type = 'MATERIAL'");
        sleep(9000);
        shot("held_02_blender");
        java.nio.file.Path found = java.nio.file.Path.of(System.getenv("TEMP"), "bm_held.txt");
        java.nio.file.Files.deleteIfExists(found);
        blender("""
                import os
                with open(os.path.join(os.environ['TEMP'], 'bm_held.txt'), 'w') as f:
                    for name in ('Mobs', 'Player'):
                        for m in bpy.data.objects['Minecraft Creature ' + name].data.materials:
                            image = bpy.data.images.get(m.name)
                            print(name, m.name, tuple(image.size) if image else None, file=f)
                """);
        until(10, () -> java.nio.file.Files.exists(found));
        sleep(300);
        String list = java.nio.file.Files.readString(found);
        log(list.replace('\n', '|'));
        for (String what : new String[] {"diamond_sword", "shield", "equipment/humanoid/gold", "equipment/humanoid/iron", "item/bow", "pumpkin", "item/apple", "crafting_table",
                "grass_block", "furnace", "block/sand"}) {
            check(what, list.lines().anyMatch(line -> line.startsWith("Mobs") && line.contains(what) && !line.endsWith("None")));
        }
        check("the axe of the player", list.lines().anyMatch(line -> line.startsWith("Player") && line.contains("golden_axe")));
        check("nothing is a box", list.lines().noneMatch(line -> line.startsWith("Mobs") && line.endsWith("Creature  None")));
        int images = blendermine.client.bridge.WorldFeed.INSTANCE.posted;
        sleep(3000);
        check("what lies still is not sent again: " + images, blendermine.client.bridge.WorldFeed.INSTANCE.posted <= images + 1);
        closeBlender();
        leaveWorld();
    }

    private static String block(double x, double y, double z) throws Exception {
        return server(level -> net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                level.getBlockState(net.minecraft.core.BlockPos.containing(x, y, z)).getBlock()).getPath());
    }

    /** Three conversions over each other, one over a full chest; the world is closed; all are taken back. */
    static void undo() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                bpy.data.objects['Cube'].scale = (2, 2, 2)
                bpy.data.objects['Cube'].location = (0, 0, 2)
                """);
        closeBlender();
        SceneEntry entry = scene().entry();
        String id = entry.id();
        double x = entry.x(), y = entry.y(), z = entry.z();
        command(String.format(Locale.ROOT, "setblock %d %d %d minecraft:chest[facing=east]{Items:[{Slot:3b,id:\"minecraft:emerald\",count:7}]}", (int) x, (int) y, (int) z));
        sleep(300);
        for (String what : new String[] {"stone", "gold_block", "glass"}) {
            command("blendermine blocks " + id + " minecraft:" + what);
            String now = what;
            check("became " + what, until(15, () -> {
                try {
                    return block(x, y, z).equals(now);
                } catch (Exception e) {
                    return false;
                }
            }));
            sleep(300);
        }
        check("the chest did not spill", server(level -> level.getEntities(net.minecraft.world.entity.EntityTypes.ITEM, e -> e.getItem().is(net.minecraft.world.item.Items.EMERALD)).isEmpty()));
        command("blendermine blocks undo");
        sleep(600);
        check("one step back: " + block(x, y, z), block(x, y, z).equals("gold_block"));
        leaveWorld();
        openWorld();
        sleep(2500);
        check("still gold in the world opened again", block(x, y, z).equals("gold_block"));
        command("blendermine blocks undo");
        sleep(800);
        check("a step of before the world was closed: " + block(x, y, z), block(x, y, z).equals("stone"));
        command("blendermine blocks undo 5");
        sleep(800);
        check("the chest is back: " + block(x, y, z), block(x, y, z).equals("chest") && block(x + 1, y + 1, z).equals("air"));
        int emeralds = server(level -> ((net.minecraft.world.level.block.entity.ChestBlockEntity) level.getBlockEntity(net.minecraft.core.BlockPos.containing(x, y, z)))
                .getItem(3).getCount());
        check("with what it held: " + emeralds, emeralds == 7);
        check("the scene is shown", until(5, () -> studio().scene(id) != null && !studio().scene(id).entry().hidden()));
        command("blendermine blocks undo");
        sleep(500);
        shot("undo_01_end");
        leaveWorld();
    }

    /** The width of the cube, as the world shows it. */
    private static float width(String id) {
        return get(() -> {
            var scene = studio().scene(id);
            return scene == null || scene.model() == null || scene.model().mesh("Cube") == null ? -1 : reach(scene, "Cube");
        });
    }

    private static java.util.List<String> saved(String id) {
        return blendermine.server.WorldScenes.get().versions(id);
    }

    private static void widen(float factor) {
        blender("cube = bpy.data.objects['Cube']\nfor v in cube.data.vertices:\n    v.co.x *= " + factor + "\ncube.data.update()\nbpy.ops.ed.undo_push(message='wide')");
        sleep(1500);
    }

    private static boolean wide(String id, float expected) {
        return until(20, () -> Math.abs(width(id) - expected) < 0.01F);
    }

    /** Each save is a version; back to the first one with changes that are not saved, then from the game, then without Blender. */
    static void versions() throws Exception {
        newWorld();
        openBlender();
        String id = scene().entry().id();
        blender("bpy.ops.blendermine.save()");
        check("one version", until(20, () -> saved(id).size() == 1));
        widen(3);
        blender("bpy.ops.blendermine.save()");
        check("two versions", until(20, () -> saved(id).size() == 2));
        widen(2);
        check("not saved: " + width(id), studio().unsaved() && wide(id, 6));
        String first = saved(id).getLast();
        java.nio.file.Path found = java.nio.file.Path.of(System.getenv("TEMP"), "bm_versions.txt");
        java.nio.file.Files.deleteIfExists(found);
        blender("import os, sys\nui = sys.modules['blendermine_bridge.ui']\nopen(os.path.join(os.environ['TEMP'], 'bm_versions.txt'), 'w').write(' '.join(ui._versions))");
        until(5, () -> java.nio.file.Files.exists(found));
        sleep(200);
        check("in the menu of Blender: " + java.nio.file.Files.readString(found), java.nio.file.Files.readString(found).equals(String.join(" ", saved(id))));
        blender("bpy.ops.wm.call_menu(name='BLENDERMINE_MT_versions')");
        sleep(1500);
        shot("versions_01_menu");
        key(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE);
        sleep(500);
        blender("bpy.ops.blendermine.restore(version='" + first + "')");
        check("the first version is back in Blender and in the world", wide(id, 1));
        check("Blender is still there", until(20, () -> studio().ready() && blendermine.client.screen.BlenderScreen.active() != null && studio().settled()));
        sleep(2500);
        check("what was not saved is a version too: " + saved(id), saved(id).size() == 3);
        check("nothing to save", !studio().unsaved());
        shot("versions_02_first");
        widen(4);
        check("it can be changed again", wide(id, 4) && studio().unsaved());
        blender("bpy.ops.blendermine.save()");
        check("and saved", until(20, () -> saved(id).size() == 4));
        back();
        check("back, with nothing to ask", until(10, () -> mc.gui.screen() == null));
        sleep(1000);

        // from the game, Blender in the background
        String wide = saved(id).get(1);
        chatCommand("blendermine versions " + id);
        sleep(600);
        shot("versions_03_list");
        chatCommand("blendermine restore " + id + " " + wide);
        check("the wide one is back: " + width(id), wide(id, 6));
        check("Blender stays away", blendermine.client.screen.BlenderScreen.active() == null);
        sleep(3000);
        check("and it stays: " + width(id), Math.abs(width(id) - 6) < 0.01F);
        openBlender();
        check("the same in Blender", wide(id, 6));
        back();
        check("back, with nothing to ask", until(10, () -> mc.gui.screen() == null));
        sleep(1000);
        leaveWorld();

        // without Blender
        openWorld();
        check("kept", wide(id, 6));
        chatCommand("blendermine restore " + id + " " + first);
        check("back to the first without Blender", wide(id, 1) && get(() -> studio().phase() == blendermine.core.client.Studio.Phase.OFF));
        chatCommand("blendermine restore " + id + " 2001-01-01_00-00-00");
        sleep(800);
        check("no such version: " + saved(id).size(), width(id) == 1 && saved(id).size() == 4);
        openBlender();
        check("Blender opens the same", wide(id, 1));
        back();
        check("back, with nothing to ask", until(10, () -> mc.gui.screen() == null));
        sleep(1000);
        leaveWorld();
    }

    /** A scene with a texture, a sound, a film and a script goes in a file, and comes back in another world. */
    static void share() throws Exception {
        java.nio.file.Path shared = blendermine.client.SharedScenes.folder();
        blendermine.core.client.Parcel.delete(shared);
        newWorld();
        openBlender();
        blender("""
                import bpy, math, os, struct, tempfile, wave
                folder = os.path.join(tempfile.gettempdir(), 'bm_share')
                os.makedirs(folder, exist_ok=True)
                picture = bpy.data.images.new('Painting', 64, 64)
                picture.pixels[:] = [1, 0.1, 0.1, 1] * (64 * 64)
                picture.filepath_raw, picture.file_format = os.path.join(folder, 'painting.png'), 'PNG'
                picture.save()
                bpy.data.images.remove(picture)
                tone = os.path.join(folder, 'tone.wav')
                with wave.open(tone, 'wb') as w:
                    w.setnchannels(1); w.setsampwidth(2); w.setframerate(22050)
                    w.writeframes(b''.join(struct.pack('<h', int(8000 * math.sin(i * 440 * 2 * math.pi / 22050))) for i in range(22050)))
                film = bpy.data.scenes.new('film maker')
                film.render.engine = 'BLENDER_WORKBENCH'
                film.render.resolution_x, film.render.resolution_y = 64, 64
                film.frame_start, film.frame_end = 1, 8
                film.camera = bpy.data.objects['Camera']
                film.render.image_settings.media_type = 'VIDEO'
                film.render.filepath = os.path.join(folder, 'clip.mp4')
                film.render.use_file_extension = False
                bpy.ops.render.render(animation=True, scene='film maker')
                bpy.data.scenes.remove(film)

                def material(name, image):
                    m = bpy.data.materials.new(name)
                    t = m.node_tree
                    n = t.nodes.new('ShaderNodeTexImage')
                    n.image = image
                    n.image_user.frame_duration = 8
                    t.links.new(n.outputs['Color'], t.nodes['Principled BSDF'].inputs['Base Color'])
                    return m
                cube = bpy.data.objects['Cube']
                cube.location = (0, 0, 1)
                cube.data.materials.clear()
                cube.data.materials.append(material('Painting', bpy.data.images.load(os.path.join(folder, 'painting.png'))))
                bpy.ops.mesh.primitive_plane_add(location=(4, 0, 1), rotation=(math.pi / 2, 0, 0))
                bpy.context.object.name = 'Screen'
                bpy.context.object.data.materials.append(material('Film', bpy.data.images.load(os.path.join(folder, 'clip.mp4'))))
                bpy.ops.object.speaker_add(location=(0, 4, 1))
                bpy.context.object.data.sound = bpy.data.sounds.load(tone)
                lost = bpy.data.images.load(os.path.join(folder, 'painting.png'))
                lost.name, lost.filepath_raw, lost.use_fake_user = 'Lost', os.path.join(folder, 'nowhere.png'), True
                bpy.data.texts.new('Notes').from_string('for you')
                """);
        sleep(4000);
        command("blendermine rename " + scene().entry().id() + " Musée d'été");
        sleep(500);
        // not saved yet: that comes first
        blender("bpy.ops.blendermine.share()");
        java.nio.file.Path file = shared.resolve("Musée d_été.blendermine");
        check("the file is there", until(90, () -> java.nio.file.Files.exists(file)));
        sleep(700);
        shot("share_01_blender");
        java.util.List<String> names = new java.util.ArrayList<>();
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file.toFile())) {
            zip.stream().forEach(e -> names.add(e.getName() + " " + e.getSize()));
        }
        log("in it: " + names);
        check("with the film next to the project", names.stream().anyMatch(n -> n.startsWith("files/clip.mp4")));
        check("the project in Blender is the same", studio().ready() && !studio().unsaved());
        back();
        check("back, with nothing to ask", until(10, () -> mc.gui.screen() == null));
        sleep(1000);
        check("no leftovers", !java.nio.file.Files.exists(shared.resolveSibling("shared-work")));
        leaveWorld();
        blendermine.core.client.Parcel.delete(java.nio.file.Path.of(System.getenv("TEMP"), "bm_share")); // another computer does not have them

        newWorld();
        client(() -> mc.mouseHandler.onDrop(mc.getWindow().handle(), java.util.List.of(file.toAbsolutePath().toString())));
        check("in front of the player", until(20, () -> studio() != null && studio().scenes().stream().anyMatch(s -> s.model() != null && s.model().mesh("Cube") != null)));
        sleep(2000);
        shot("share_02_received");
        check("with its name", get(() -> studio().scenes().iterator().next().entry().name()).equals("Musée d'été"));
        java.nio.file.Files.writeString(shared.resolve("broken.blendermine"), "nothing of the kind");
        chatCommand("blendermine receive broken.blendermine");
        sleep(1200);
        check("a broken file adds nothing", get(() -> studio().scenes().size()) == 1);
        shot("share_03_broken");
        openBlender();
        sleep(1500);
        java.nio.file.Path found = java.nio.file.Path.of(System.getenv("TEMP"), "bm_shared.txt");
        java.nio.file.Files.deleteIfExists(found);
        blender("""
                import os
                with open(os.path.join(os.environ['TEMP'], 'bm_shared.txt'), 'w') as f:
                    for i in bpy.data.images:
                        print(i.name, i.source, i.packed_file is not None, i.filepath, os.path.isfile(bpy.path.abspath(i.filepath)), tuple(i.size), file=f)
                    for x in bpy.data.sounds:
                        print('sound', x.packed_file is not None, x.filepath, file=f)
                    print('text', bpy.data.texts['Notes'].as_string(), file=f)
                """);
        until(10, () -> java.nio.file.Files.exists(found));
        sleep(400);
        String list = java.nio.file.Files.readString(found).replace('\\', '/');
        log(list.replace('\n', '|'));
        check("the texture is inside", list.lines().anyMatch(l -> l.startsWith("painting.png FILE True //textures/painting.png")));
        check("the film is found", list.lines().anyMatch(l -> l.startsWith("clip.mp4 MOVIE False //files") && l.contains("clip.mp4 True (64, 64)")));
        check("the sound is inside", list.lines().anyMatch(l -> l.startsWith("sound True //sounds/tone.wav")));
        check("nothing tells where it was on the other computer", !list.contains("Temp") && !list.contains("Users") && !list.contains(".."));
        check("the text too", list.contains("text for you"));
        shot("share_04_blender");
        back();
        check("back, with nothing to ask", until(10, () -> mc.gui.screen() == null));
        sleep(1000);
        leaveWorld();
    }
}
