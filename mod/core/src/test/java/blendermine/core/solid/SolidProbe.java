package blendermine.core.solid;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Checks of the collisions, without Blender nor Minecraft: gradlew :core:solidProbe */
public final class SolidProbe {
    private static int failures;

    public static void main(String[] args) {
        // Blender's cube: 2 on each side, its middle 1 above the ground; the scene is at 100, 64, -50
        SolidScene cube = scene(cube(), matrix(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 1), 0, null);
        double[] player = box(100, 66.5, -50);
        near("falls on it", near(cube, player, 1).sweep(1, player, -3), -0.5);
        double[] standing = box(100, 66, -50);
        near("stands on it", near(cube, standing, 1).sweep(1, standing, -0.08), 0);
        near("walks on it", near(cube, standing, 1).sweep(0, standing, 0.3), 0.3);
        check("is not in it", !near(cube, standing, 1).touches(standing));
        double[] beside = box(98, 64, -50);
        near("stopped by its side", near(cube, beside, 2).sweep(0, beside, 1), 0.7);
        double[] against = box(98.7, 64, -50);
        near("slides along it", near(cube, against, 1).sweep(2, against, 0.4), 0.4);
        near("falls along it", near(cube, against, 1).sweep(1, against, -0.4), -0.4);
        near("goes away from it", near(cube, against, 1).sweep(0, against, -0.4), -0.4);
        near("does not go in", near(cube, against, 1).sweep(0, against, 0.4), 0);
        double[] under = box(100, 64, -50);
        check("inside it", near(cube, box(101, 64.5, -50), 1).touches(box(101, 64.5, -50)));
        near("not held inside", near(cube, under, 2).sweep(0, under, 0.2), 0.2);

        // a slope of 30 degrees, rising toward +x
        double s = Math.sin(Math.toRadians(30)), c = Math.cos(Math.toRadians(30));
        SolidScene slope = scene(cube(), matrix(10 * c, 0, -0.1 * s, 0, 0, 10, 0, 0, 10 * s, 0, 0.1 * c, 0), 0, null);
        double feet = 64 + 0.1 / c + 0.3 * Math.tan(Math.toRadians(30));
        double[] climber = box(100, feet + 1, -50);
        near("falls on the slope", near(slope, climber, 2).sweep(1, climber, -2), -1);
        climber = box(100, feet, -50);
        near("the slope stops a step", near(slope, climber, 1).sweep(0, climber, 0.2), 0);
        double[] ahead = {climber[0], climber[1] - 0.05, climber[2], climber[3] + 0.2, climber[4], climber[5]};
        near("its height ahead", near(slope, climber, 1).ground(ahead), feet + 0.2 * Math.tan(Math.toRadians(30)));
        near("goes down it freely", near(slope, climber, 1).sweep(0, climber, -0.2), -0.2);

        // too steep
        s = Math.sin(Math.toRadians(60));
        c = Math.cos(Math.toRadians(60));
        SolidScene wall = scene(cube(), matrix(10 * c, 0, -0.1 * s, 0, 0, 10, 0, 0, 10 * s, 0, 0.1 * c, 0), 0, null);
        feet = 64 + 0.1 / c + 0.3 * Math.tan(Math.toRadians(60));
        climber = box(100, feet, -50);
        check("too steep to climb", Double.isNaN(near(wall, climber, 1).ground(climber)));

        // turned and scaled scene
        SolidScene turned = scene(cube(), matrix(1, 0, 0, 3, 0, 1, 0, 0, 0, 0, 1, 1), 90, null);
        double[] south = box(100, 70, -47);
        near("turned with its scene", near(turned, south, 5).sweep(1, south, -9), -4);

        // an elevator: from 0 to 2 in 41 frames, 20 a second
        SolidScene lift = scene(cube(), matrix(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 1), 0, lift());
        double[] rider = box(100, 66, -50);
        double[] moved = lift.carry(rider, 1, true);
        check("taken along", moved != null && Math.abs(moved[1] - 0.05) < 1e-5 && Math.abs(moved[0]) < 1e-5);
        check("only when it plays", lift.carry(rider, 1, false) == null);
        Triangles later = new Triangles();
        lift.collect(new double[] {99, 60, -51, 101, 80, -49}, 10, true, later);
        double[] above = box(100, 70, -50);
        near("moved", later.sweep(1, above, -9), -3.5);

        long start = System.nanoTime();
        for (int i = 0; i < 100_000; i++) {
            near(cube, standing, 1).sweep(1, standing, -0.08);
        }
        System.out.printf("%.2f us per fall on a cube%n", (System.nanoTime() - start) / 1e8);
        System.out.println(failures == 0 ? "ALL OK" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static Triangles near(SolidScene scene, double[] box, double reach) {
        Triangles triangles = new Triangles();
        scene.collect(new double[] {box[0] - reach, box[1] - reach * 4, box[2] - reach, box[3] + reach, box[4] + reach, box[5] + reach}, 0, true, triangles);
        return triangles;
    }

    private static double[] box(double x, double y, double z) {
        return new double[] {x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3};
    }

    private static float[] matrix(double... rows) {
        float[] m = new float[16];
        for (int i = 0; i < 12; i++) {
            m[i] = (float) rows[i];
        }
        m[15] = 1;
        return m;
    }

    private static Message cube() {
        int[][] faces = {{0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}};
        ByteBuffer data = ByteBuffer.allocate(36 * (SceneModel.CORNER + 4)).order(ByteOrder.LITTLE_ENDIAN);
        int corner = 0;
        for (int[] face : faces) {
            for (int i : new int[] {0, 1, 2, 0, 2, 3}) {
                int v = face[i];
                for (int k = 0; k < 3; k++) {
                    data.putFloat(corner * SceneModel.CORNER + k * 4, (v >> k & 1) * 2 - 1);
                }
                data.putInt(36 * SceneModel.CORNER + corner * 4, v);
                corner++;
            }
        }
        JsonObject json = Message.json("mesh");
        json.addProperty("id", "Cube");
        json.addProperty("corners", 36);
        json.addProperty("vertices", 8);
        json.add("ranges", new JsonArray());
        return Message.of(json, data.array());
    }

    private static Message lift() {
        ByteBuffer data = ByteBuffer.allocate(41 * 64).order(ByteOrder.LITTLE_ENDIAN);
        for (int frame = 0; frame < 41; frame++) {
            for (float f : matrix(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 1 + frame * 0.05)) {
                data.putFloat(f);
            }
        }
        JsonObject json = Message.json("anim");
        json.addProperty("frames", 41);
        json.addProperty("fps", 20);
        JsonArray objects = new JsonArray();
        objects.add("Cube");
        json.add("objects", objects);
        json.add("meshes", new JsonArray());
        return Message.of(json, data.array());
    }

    private static SolidScene scene(Message mesh, float[] matrix, float yaw, Message animation) {
        SceneModel model = new SceneModel();
        model.apply(mesh);
        JsonObject json = Message.json("objects");
        JsonArray item = new JsonArray(), items = new JsonArray();
        item.add("Cube");
        item.add("Cube");
        item.add(true);
        items.add(item);
        json.add("items", items);
        ByteBuffer data = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : matrix) {
            data.putFloat(f);
        }
        model.apply(Message.of(json, data.array()));
        if (animation != null) {
            model.apply(animation);
        }
        SolidScene scene = SolidScene.of(model);
        scene.place(new SceneEntry("test", "Test", "minecraft:overworld", 100, 64, -50, yaw, 1, "", false, true, false, "", 1, -1, ""));
        return scene;
    }

    private static void near(String what, double value, double expected) {
        check(what + ": " + value + ", expected " + expected, Math.abs(value - expected) < 2e-5);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "ok    " : "FAIL  ") + what);
        failures += ok ? 0 : 1;
    }
}
