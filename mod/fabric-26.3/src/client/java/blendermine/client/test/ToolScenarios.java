package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.PlaceTool;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** What is done to the world without opening Blender: placing scenes, choosing blocks, meshes into blocks, lamps, the library. */
final class ToolScenarios {
    private static final Minecraft mc = Minecraft.getInstance();
    private static String id;

    private ToolScenarios() {}

    private static SceneEntry entry() {
        return get(() -> studio().scene(id).entry());
    }

    private static BlockState block(double x, double y, double z) throws Exception {
        return server(level -> level.getBlockState(BlockPos.containing(x, y, z)));
    }

    private static int light(double x, double y, double z) throws Exception {
        return server(level -> level.getBrightness(LightLayer.BLOCK, BlockPos.containing(x, y, z)));
    }

    private static void scroll(double amount) {
        client(() -> PlaceTool.INSTANCE.scroll(amount));
        sleep(150);
    }

    static void tools() throws Exception {
        newWorld();
        command("time set midnight");
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']
                cube.scale = (2, 2, 2)
                cube.location = (0, 0, 2)
                cube.data.materials.clear()
                cube.data.materials.append(bpy.data.materials.new('Oak Planks'))
                bpy.ops.mesh.primitive_uv_sphere_add(radius=3, location=(10, 0, 3))
                red = bpy.data.materials.new('Paint')
                red.use_nodes = True
                red.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (0.3, 0.015, 0.015, 1)
                bpy.context.object.data.materials.append(red)
                lamp = bpy.data.objects['Light']
                lamp.location = (-5, 0, 3.5)
                lamp.data.energy = 1000
                """);
        closeBlender();
        id = scene().entry().id();
        SceneEntry was = entry();
        double x = was.x(), y = was.y(), z = was.z();

        // lamps
        check("the lamp lights the world", until(5, () -> {
            try {
                return light(x - 4.5, y + 3.5, z + 0.5) >= 14;
            } catch (Exception e) {
                return false;
            }
        }));
        teleport(x - 4, y, z + 12, 180, 0);
        shot("tools_01_lamp");

        // meshes into blocks
        command("blendermine blocks " + id);
        sleep(2500);
        check("the middle of the cube is full of planks: " + block(x + 0.5, y + 1.5, z + 0.5), block(x + 0.5, y + 1.5, z + 0.5).is(Blocks.OAK_PLANKS));
        check("its corner too: " + block(x - 1.5, y + 0.5, z - 1.5), block(x - 1.5, y + 0.5, z - 1.5).is(Blocks.OAK_PLANKS));
        check("nothing outside: " + block(x + 2.5, y + 0.5, z + 0.5), block(x + 2.5, y + 0.5, z + 0.5).isAir() && block(x + 0.5, y + 4.5, z + 0.5).isAir());
        BlockState ball = block(x + 10.5, y + 3.5, z + 0.5);
        check("the sphere follows its colour: " + ball, ball.toString().contains("red_") && block(x + 12.5, y + 5.5, z + 2.5).isAir());
        teleport(x + 5, y, z + 14, 180, 0);
        command("time set noon");
        sleep(500);
        shot("tools_02_blocks");
        check("the scene made room", entry().hidden());
        command("blendermine blocks undo");
        sleep(700);
        check("the scene is back", !entry().hidden());
        check("taken back", block(x + 0.5, y + 1.5, z + 0.5).isAir() && block(x + 10.5, y + 3.5, z + 0.5).isAir());
        command("blendermine blocks " + id + " minecraft:stone");
        sleep(2000);
        check("in the block that was asked", block(x + 10.5, y + 3.5, z + 0.5).is(Blocks.STONE));
        command("blendermine blocks undo");
        sleep(700);

        // placing with the mouse
        teleport(x, y, z + 18, 180, 12);
        key(InputConstants.KEY_F10);
        sleep(600);
        check("the tool is on", get(PlaceTool.INSTANCE::active));
        scroll(1);
        scroll(1);
        shot("tools_03_placing");
        SceneEntry there = entry();
        button(InputConstants.MOUSE_BUTTON_LEFT);
        check("placed elsewhere: " + there.x() + " " + there.z(), until(5, () -> !PlaceTool.INSTANCE.active()) && Math.abs(there.z() - z) > 2);
        sleep(1500);
        SceneEntry server = server(level -> blendermine.server.WorldScenes.get().get(id));
        check("the world knows: " + server.x() + " " + server.z() + " " + server.yaw(), server.x() == there.x() && server.z() == there.z() && Math.abs(server.yaw()) == 30);
        check("the lamp followed", light(x - 4.5, y + 3.5, z + 0.5) < 14);
        key(InputConstants.KEY_F10);
        sleep(400);
        turn(150, 20);
        sleep(500);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        sleep(700);
        check("cancelled: it stays", entry().x() == server.x() && entry().z() == server.z() && entry().yaw() == server.yaw());

        // the library
        command("blendermine library save " + id);
        sleep(1500);
        String name = entry().name();
        check("in the library", SceneServer.inLibrary().contains(name));
        leaveWorld();

        newWorld();
        chatCommand("blendermine library place " + name);
        check("in another world", until(10, () -> studio().scenes().stream().anyMatch(s -> s.model() != null && s.model().mesh("Cube") != null)));
        sleep(1500);
        shot("tools_04_library");

        // choosing blocks
        command("blendermine hide " + get(() -> studio().scenes().iterator().next().entry().id()));
        command("execute as @p at @s run fill ~-1 ~ ~-6 ~1 ~2 ~-4 minecraft:bricks");
        var feet = at();
        teleport(feet.x, feet.y, feet.z, 180, 0);
        client(() -> mc.options.keyShift.setDown(true));
        key(InputConstants.KEY_F10);
        sleep(300);
        client(() -> mc.options.keyShift.setDown(false));
        turn(170, 20);
        sleep(300);
        button(InputConstants.MOUSE_BUTTON_LEFT);
        sleep(300);
        turn(-170, -8);
        sleep(400);
        shot("tools_05_select");
        button(InputConstants.MOUSE_BUTTON_LEFT);
        sleep(300);
        check("no block was broken", server(level -> level.getBlockState(BlockPos.containing(feet.x, feet.y + 1, feet.z - 4)).is(Blocks.BRICKS)));
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("the blocks are in Blender", until(90, () -> scene() != null && scene().live() && scene().model() != null && scene().model().mesh("Minecraft") != null));
        sleep(2000);
        shot("tools_06_blender");
        closeSplash();
        leaveWorld();
    }

    /** Colours made by nodes become textures; an object that players push. */
    static void materials() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                from blendermine_bridge import scripts
                cube = bpy.data.objects['Cube']
                cube.location = (0, 0, 1)
                m = bpy.data.materials.new('Checks')
                t = m.node_tree
                checks = t.nodes.new('ShaderNodeTexChecker')
                checks.inputs['Color1'].default_value = (0.9, 0.02, 0.02, 1)
                checks.inputs['Color2'].default_value = (0.02, 0.05, 0.9, 1)
                checks.inputs['Scale'].default_value = 4
                where = t.nodes.new('ShaderNodeTexCoord')
                t.links.new(where.outputs['Generated'], checks.inputs['Vector'])
                t.links.new(checks.outputs['Color'], t.nodes['Principled BSDF'].inputs['Base Color'])
                cube.data.materials.clear()
                cube.data.materials.append(m)
                bpy.ops.mesh.primitive_uv_sphere_add(location=(4, 0, 1))
                bpy.context.object.data.materials.append(m)
                engine = bpy.context.scene.render.engine
                print('BM PAINT', bpy.ops.blendermine.paint(size='256'), bpy.context.scene.render.engine == engine, len(t.nodes),
                      t.get_output_node('ALL').inputs['Surface'].links[0].from_node.type, [len(o.data.uv_layers) for o in (cube, bpy.context.object)])
                bpy.ops.mesh.primitive_cube_add(size=1, location=(-5, 0, 0.5))
                box = bpy.context.object
                box.name = 'Box'
                scripts.create(box, 'BALL', True)
                """);
        check("painted", until(60, () -> {
            var model = scene().model();
            var mesh = model.mesh("Cube");
            return mesh != null && !mesh.ranges().isEmpty() && model.material(mesh.ranges().iterator().next().material()) != null
                    && model.texture(model.material(mesh.ranges().iterator().next().material()).texture()) != null;
        }));
        var model = scene().model();
        var texture = model.texture(model.material(model.mesh("Cube").ranges().iterator().next().material()).texture());
        int red = 0, blue = 0;
        for (int i = 0; i < texture.width() * texture.height(); i++) {
            int r = texture.pixels().get(i * 4) & 255, b = texture.pixels().get(i * 4 + 2) & 255;
            red += r > 180 && b < 80 ? 1 : 0;
            blue += b > 180 && r < 80 ? 1 : 0;
        }
        log("texture " + texture.width() + " red " + red + " blue " + blue);
        check("both colours are in it", red > 5000 && blue > 5000);
        sleep(1500);
        shot("materials_01_blender");
        closeBlender();
        SceneEntry entry = scene().entry();
        id = entry.id();
        double x = entry.x(), y = entry.y(), z = entry.z();
        teleport(x + 2, y, z + 8, 180, 5);
        sleep(800);
        shot("materials_02_world");

        // pushed towards -z
        teleport(x - 5, y, z + 1.3, 180, 10);
        sleep(2500);
        check("the box was pushed away", until(5, () -> {
            var motion = studio().scene(id).motion();
            double[] at = motion.middle(studio().scene(id).entry(), motion.scripts().item("Box"));
            return at[2] < z - 1;
        }));
        shot("materials_03_pushed");
        leaveWorld();
    }

    /** Pigs and the player look like a scene. */
    static void replace() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                def box(name, location, size, color):
                    bpy.ops.mesh.primitive_cube_add(size=1, location=location)
                    o = bpy.context.object
                    o.name, o.scale = name, size
                    m = bpy.data.materials.new(name)
                    m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = color
                    o.data.materials.append(m)
                    return o
                box('Body', (0, 0, 1), (0.8, 1.2, 0.6), (0.1, 0.5, 0.1, 1))
                box('Head', (0, -0.9, 1.4), (0.5, 0.5, 0.5), (0.9, 0.3, 0.05, 1))
                for i, x in enumerate((-0.3, 0.3)):
                    leg = box('Leg%d' % i, (x, 0, 0.35), (0.2, 0.2, 0.7), (0.05, 0.05, 0.05, 1))
                    for frame, y in ((1, -0.4), (12, 0.4), (24, -0.4)):
                        leg.location.y = y if i else -y
                        leg.keyframe_insert('location', frame=frame)
                bpy.context.scene.frame_end = 24
                """);
        closeBlender();
        SceneEntry entry = scene().entry();
        id = entry.id();
        double x = entry.x(), y = entry.y(), z = entry.z();
        teleport(x, y, z + 7, 180, 10);
        for (int i = -1; i <= 1; i++) {
            command(String.format(java.util.Locale.ROOT, "summon minecraft:pig %.2f %.2f %.2f {NoAI:1b,Rotation:[%df,0f]}", x + i * 2.5, y, z, 45 * i));
        }
        sleep(1000);
        shot("replace_01_before");
        command("blendermine replace " + id + " type minecraft:pig");
        sleep(1200);
        check("the pigs wear it", entry().wearer().equals("minecraft:pig"));
        check("three are drawn", get(() -> blendermine.client.render.SceneRenderer.INSTANCE.draws) >= 12);
        shot("replace_02_pigs");
        command("kill @e[type=pig]");
        sleep(1500);
        check("nothing without a pig", get(() -> blendermine.client.render.SceneRenderer.INSTANCE.draws) == 0);
        command("blendermine replace " + id + " entity @p");
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK));
        sleep(1000);
        client(() -> mc.options.keyUp.setDown(true));
        sleep(700);
        shot("replace_03_player");
        client(() -> mc.options.keyUp.setDown(false));
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON));
        sleep(800);
        check("not in the eyes of the player", get(() -> blendermine.client.render.SceneRenderer.INSTANCE.draws) == 0);
        command("blendermine replace " + id + " nothing");
        sleep(800);
        check("back in its place", entry().wearer().isEmpty() && get(() -> blendermine.client.render.SceneRenderer.INSTANCE.draws) >= 0);
        shot("replace_04_back");
        leaveWorld();
    }
}
