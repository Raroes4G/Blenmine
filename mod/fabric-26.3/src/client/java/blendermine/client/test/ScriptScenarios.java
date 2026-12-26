package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.core.client.Studio;
import blendermine.core.script.SceneScripts;
import blendermine.core.world.SceneEntry;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.world.phys.Vec3;

/** Objects of Blender that a Python script moves: a car, an elevator, a door, an animation, and what goes wrong. */
final class ScriptScenarios {
    private static final Minecraft mc = Minecraft.getInstance();
    private static String id;

    private ScriptScenarios() {}

    private static SceneEntry entry() {
        return studio().scene(id).entry();
    }

    /** Where the middle of an object is for this player. */
    private static Vec3 middle(String object) {
        return get(() -> {
            SceneScripts.Item item = studio().scene(id).motion().scripts().item(object);
            double[] at = studio().scene(id).motion().middle(entry(), item);
            return new Vec3(at[0], at[1], at[2]);
        });
    }

    /** Stands 3 blocks to the south of something and looks at it. */
    private static void face(Vec3 target) {
        double dy = target.y - entry().y() - 1.62;
        teleport(target.x, entry().y(), target.z + 3, 180, (float) -Math.toDegrees(Math.atan2(dy, 3)));
        sleep(400);
    }

    private static void rightClick() {
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        sleep(300);
    }

    static void scripts() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                from blendermine_bridge import scripts, ui
                def box(name, location, size, solid=True):
                    bpy.ops.mesh.primitive_cube_add(size=1, location=location)
                    o = bpy.context.object
                    o.scale = size
                    bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
                    o.name, o.blendermine_solid = name, solid
                    return o
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                car = box('Car', (0, 0, 0.5), (2, 3, 1))
                seat = bpy.data.objects.new('siege', None)
                bpy.context.scene.collection.objects.link(seat)
                seat.parent = car
                seat.location = (0, 0.5, 0.5)
                scripts.create(car, 'CAR', True)
                lift = box('Lift', (8, 0, 0.1), (3, 3, 0.2))
                scripts.create(lift, 'LIFT', True)
                door = box('Door', (14, 0, 1), (2, 0.2, 2))
                scripts.create(door, 'DOOR', True)
                flag = box('Flag', (20, 0, 0.5), (1, 1, 1), False)
                flag.keyframe_insert('location', frame=1)
                flag.location.z = 4.5
                flag.keyframe_insert('location', frame=48)
                flag.location.z = 0.5
                scripts.create(flag, 'TRIGGER', True).from_string("if clicked:\\n    animation.play()\\n")
                bpy.context.scene.frame_end = 48
                """);
        sleep(500);
        blender("bpy.context.view_layer.objects.active = bpy.data.objects['Car']\nbpy.ops.blendermine.edit_script()");
        sleep(1500);
        shot("scripts_01_editor");
        closeBlender();
        id = scene().entry().id();
        double x = entry().x(), y = entry().y(), z = entry().z();
        check("the scripts are in the model", get(() -> studio().scene(id).model().scripts() != null && studio().moves(studio().scene(id))));

        // the car
        face(middle("Car"));
        shot("scripts_02_world");
        rightClick();
        check("sits in the car", until(5, () -> mc.player.isPassenger()));
        sleep(500);
        check("on the seat: " + at(), Math.abs(at().x - x) < 0.1 && Math.abs(at().z - (z - 0.5)) < 0.2);
        Vec3 before = middle("Car");
        press(InputConstants.KEY_W, true);
        sleep(3000);
        Vec3 after = middle("Car");
        check("the car goes: " + before + " -> " + after, after.z - before.z > 15 && Math.abs(after.x - before.x) < 0.5);
        check("at the height of the ground: " + after, Math.abs(after.y - (y + 0.5)) < 0.02);
        check("with the player: " + at(), at().distanceTo(after) < 3);
        shot("scripts_03_driving");
        float yaw = get(() -> mc.player.getYRot());
        press(InputConstants.KEY_A, true);
        sleep(1200);
        press(InputConstants.KEY_A, false);
        press(InputConstants.KEY_W, false);
        float turned = get(() -> mc.player.getYRot()) - yaw;
        check("the player turns with it: " + turned, turned < -60);
        sleep(2500);
        shot("scripts_04_turned");
        Vec3 parked = middle("Car");
        press(InputConstants.KEY_LSHIFT, true);
        sleep(300);
        press(InputConstants.KEY_LSHIFT, false);
        check("leaves it", until(5, () -> !mc.player.isPassenger()));

        // a wall stops it
        command(String.format(java.util.Locale.ROOT, "fill %d %d %d %d %d %d stone", (int) parked.x - 12, (int) y, (int) parked.z - 12, (int) parked.x + 12, (int) y + 3, (int) parked.z - 12));

        // the elevator, with the player on it
        face(middle("Lift"));
        teleport(x + 8, y + 0.5, z, 180, 80);
        sleep(800);
        check("stands on the elevator: " + at(), Math.abs(at().y - y - 0.2) < 0.05);
        client(() -> mc.mouseHandler.onButton(mc.getWindow().handle(), new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0), 1));
        sleep(700); // a long press is one click: the game clicks again every 4 ticks
        client(() -> mc.mouseHandler.onButton(mc.getWindow().handle(), new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0), 0));
        sleep(1100);
        check("rides up: " + at(), at().y > y + 2 && at().y < y + 7);
        sleep(3000);
        check("at the top: " + at(), Math.abs(at().y - y - 8.2) < 0.05);
        shot("scripts_05_elevator");

        // the door, with redstone
        command("tp @p ~ ~ ~4");
        command(String.format(java.util.Locale.ROOT, "setblock %d %d %d redstone_block", (int) Math.floor(x + 14), (int) y - 1, (int) Math.floor(z)));
        sleep(1500);
        face(middle("Door"));
        sleep(500);
        shot("scripts_06_door");
        check("the door is open", get(() -> {
            float[] m = new float[16];
            var model = studio().scene(id).model();
            var door = model.instances().stream().filter(i -> i.key().equals("Door")).findFirst().orElseThrow();
            studio().scene(id).motion().matrix(door, null, 1, -1, m);
            return Math.abs(m[4] - 1) < 0.01;
        }));

        // the animation waits for a click
        face(middle("Flag"));
        check("the animation waits", Math.abs(frame("Flag")) < 0.01);
        rightClick();
        sleep(800);
        float playing = frame("Flag");
        check("it plays: " + playing, playing > 5 && playing < 47);
        sleep(2500);
        check("once: " + frame("Flag"), Math.abs(frame("Flag") - 47) < 0.01);

        // mistakes
        openBlender();
        blender("bpy.data.objects['Flag'].blendermine_script.from_string('while True:\\n    pass\\n')\n"
                + "bpy.data.objects['Door'].blendermine_script.from_string('def on_tick():\\n    obj.nothing()\\n')");
        sleep(1200);
        closeBlender();
        check("the car is back where it is in Blender", until(5, () -> middle("Car").distanceTo(new Vec3(x, y + 0.5, z)) < 0.1));
        sleep(4000);
        shot("scripts_07_errors");
        face(middle("Car"));
        rightClick();
        check("the others go on", until(5, () -> mc.player.isPassenger()));
        press(InputConstants.KEY_W, true);
        sleep(1500);
        press(InputConstants.KEY_W, false);
        sleep(2500);
        Vec3 left = middle("Car");
        leaveWorld();

        openWorld();
        check("still there", until(30, () -> studio() != null && studio().scene(id) != null && studio().scene(id).model() != null));
        sleep(3000);
        check("the car is where it was left, without Blender: " + middle("Car") + " / " + left, middle("Car").distanceTo(left) < 1 && studio().phase() == Studio.Phase.OFF);
        shot("scripts_08_again");
        leaveWorld();
    }

    private static float frame(String object) {
        return get(() -> studio().scene(id).motion().frame(object, 1, -5));
    }
}
