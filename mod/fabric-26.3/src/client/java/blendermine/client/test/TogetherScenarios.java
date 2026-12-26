package blendermine.client.test;

import static blendermine.client.test.FeatureScenarios.ask;
import static blendermine.client.test.FeatureScenarios.waitFor;
import static blendermine.client.test.Scenarios.*;
import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Files;
import net.minecraft.client.Minecraft;

/** Two Minecraft on this computer, two Blender, one scene: {@code b_together_host} and {@code b_together_guest} at the same time. */
final class TogetherScenarios {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final String[] MARKS = {"t_open", "t_scene", "t_joined", "t_moved", "t_data", "t_undone", "t_saved", "t_left", "t_end"};

    private TogetherScenarios() {}

    private static void done(String name) throws Exception {
        Files.createFile(mark(name));
    }

    private static void wait(String what, String name, int seconds) {
        check(what, until(seconds, () -> Files.exists(mark(name))));
    }

    private static final String PLACES = "answer = ' '.join('%s:%.2f' % (o.name, o.location.x) for o in sorted(bpy.data.objects, key=lambda o: o.name) if o.type == 'MESH')";

    static void host() throws Exception {
        for (String name : MARKS) {
            Files.deleteIfExists(mark(name));
        }
        newWorld();
        lan();
        openBlender();
        blender("""
                import bpy
                bpy.ops.object.select_all(action='DESELECT')
                bpy.ops.mesh.primitive_uv_sphere_add(radius=0.5, location=(3, 0, 1)); bpy.context.object.name = 'Boule'
                bpy.ops.object.select_all(action='DESELECT'); cube = bpy.data.objects['Cube']; cube.select_set(True); bpy.context.view_layer.objects.active = cube
                """);
        sleep(1000);
        done("t_open");
        wait("the guest is in the scene", "t_joined", 200);
        check("two editors", until(10, () -> get(() -> studio().editors()) == 2 && !get(() -> studio().guest())));
        // the host moves the cube, that they have selected
        blender("bpy.data.objects['Cube'].location.x = -2");
        wait("the guest moved the ball and saw the cube", "t_moved", 60);
        check("the host sees the ball where the guest put it", waitFor(15, PLACES, a -> a.contains("Boule:5.00")));
        check("the host cannot take what the guest has", ask("""
                import time
                ball = bpy.data.objects['Boule']; ball.select_set(True)
                from blendermine_bridge import together
                together._claim(*together._scene())
                answer = '%s %s' % (ball.select_get(), bpy.data.objects['Cube'].select_get())
                """, 10).equals("False True"));
        shot("together_host_1");
        check("the world of the host shows both", until(10, () -> {
            for (var instance : scene().model().instances()) {
                if (instance.key().equals("Boule")) {
                    return Math.abs(instance.matrix()[3] - 5) < 0.01;
                }
            }
            return false;
        }));
        // the shape, the material, and a new object of the guest
        wait("the guest changed a shape", "t_data", 60);
        check("shape, material and new object are here", waitFor(20, """
                ball = bpy.data.objects['Boule']; new = bpy.data.objects.get('Cone')
                answer = '%d %s %s %d %d' % (len(ball.data.vertices), ball.active_material.name if ball.active_material else '-', new is not None,
                    sum(1 for o in bpy.data.objects if o.name.startswith('Boule')), sum(1 for m in bpy.data.meshes if m.name.startswith('Sph')))
                """, a -> a.startsWith("8 Vert True 1 1")));
        // an undo of the host does not take back what the guest did
        blender("""
                bpy.ops.ed.undo_push(message='avant')
                bpy.data.objects['Cube'].location.x = -4
                bpy.ops.ed.undo_push(message='cube')
                """);
        sleep(1500);
        blender("bpy.ops.ed.undo()");
        sleep(2500);
        String after = ask("ball = bpy.data.objects['Boule']; answer = '%d %.1f %.1f' % (len(ball.data.vertices), bpy.data.objects['Cube'].location.x, ball.location.x)", 10);
        log("after the undo: " + after);
        check("the undo is only for the host's own", after.equals("8 -2.0 5.0"));
        done("t_undone");
        // the guest saves
        int before = get(() -> scene().entry().revision());
        wait("the guest asked for a save", "t_saved", 60);
        check("the host's Blender has saved for both", until(30, () -> scene().entry().revision() > before));
        shot("together_host_2");
        // the host leaves the scene: it goes on with the guest
        back();
        sleep(1500);
        done("t_left");
        wait("the guest is done", "t_end", 120);
        var scene = get(() -> studio().scenes().iterator().next());
        check("what the guest did alone is saved in the world", until(20, () -> {
            for (var instance : scene.model().instances()) {
                if (instance.key().equals("Cube")) {
                    return Math.abs(instance.matrix()[3] - 1) < 0.01;
                }
            }
            return false;
        }));
        key(InputConstants.KEY_F8);
        check("the host opens it again", until(90, () -> studio().ready() && scene().live()));
        sleep(2500);
        check("with all of it", waitFor(10, PLACES, a -> a.contains("Cube:1.00") && a.contains("Boule:5.00") && a.contains("Cone")));
        shot("together_host_3");
        back();
        leaveWorld();
    }

    static void guest() throws Exception {
        check("a host", until(300, () -> Files.exists(mark("t_open"))));
        joinHost();
        check("the scene is there", until(60, () -> studio() != null && studio().scenes().size() == 1));
        String id = get(() -> studio().scenes().iterator().next().entry().id());
        chatCommand("blendermine open " + id);
        check("Blender opens", until(120, () -> studio().ready() && scene().live()));
        check("as a guest", until(10, () -> studio().guest() && studio().editors() == 2));
        sleep(2500);
        check("the scene of the host, though it was never saved", ask(PLACES, 10).contains("Boule:3.00"));
        blender("""
                import bpy
                bpy.ops.object.select_all(action='DESELECT'); ball = bpy.data.objects['Boule']; ball.select_set(True); bpy.context.view_layer.objects.active = ball
                """);
        sleep(1200);
        done("t_joined");
        check("the cube moves as the host moves it", waitFor(20, PLACES, a -> a.contains("Cube:-2.00")));
        blender("bpy.data.objects['Boule'].location.x = 5");
        sleep(1500);
        done("t_moved");
        shot("together_guest_1");
        sleep(4000);
        blender("""
                import bpy, bmesh
                ball = bpy.data.objects['Boule']
                bm = bmesh.new(); bmesh.ops.create_cube(bm, size=1.0); bm.to_mesh(ball.data); bm.free(); ball.data.update()
                m = bpy.data.materials.new('Vert'); m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (0, 0.6, 0.1, 1)
                ball.data.materials.append(m)
                bpy.ops.mesh.primitive_cone_add(location=(0, 3, 1)); bpy.context.object.name = 'Cone'
                bpy.ops.object.select_all(action='DESELECT'); ball.select_set(True)
                """);
        sleep(3000);
        done("t_data");
        wait("the host did an undo", "t_undone", 60);
        check("the guest still has the same", ask(PLACES, 10).contains("Boule:5.00"));
        blender("bpy.ops.blendermine.save()");
        done("t_saved");
        wait("the host left", "t_left", 60);
        check("the scene is the guest's now", until(20, () -> !studio().guest() && studio().editors() == 1));
        blender("cube = bpy.data.objects['Cube']; cube.location.x = 1");
        sleep(1500);
        shot("together_guest_2");
        int before = get(() -> scene().entry().revision());
        back();
        check("saved by the guest", until(60, () -> scene().entry().revision() > before));
        sleep(1500);
        done("t_end");
        sleep(3000);
        leaveWorld();
    }
}
