package blendermine.core.water;

import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/** What is closed and what is not, without Minecraft nor Blender: gradlew :core:hullProbe */
public final class HullProbe {
    private static int failed;

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "ok      " : "FAILED  ") + what);
        failed += ok ? 0 : 1;
    }

    /** Sheets: x, y, z, then two sides each. */
    private static void mesh(SceneModel model, String id, double[]... sheets) {
        int corners = sheets.length * 6;
        ByteBuffer data = ByteBuffer.allocate(corners * 32).order(ByteOrder.LITTLE_ENDIAN);
        int at = 0;
        for (double[] s : sheets) {
            for (int[] c : new int[][] {{0, 0}, {1, 0}, {1, 1}, {0, 0}, {1, 1}, {0, 1}}) {
                for (int k = 0; k < 3; k++) {
                    data.putFloat(at * 28 + k * 4, (float) (s[k] + s[3 + k] * c[0] + s[6 + k] * c[1]));
                }
                data.putInt(corners * 28 + at * 4, at);
                at++;
            }
        }
        JsonObject json = Message.json("mesh");
        json.addProperty("id", id);
        json.addProperty("corners", corners);
        json.addProperty("vertices", corners);
        JsonArray ranges = new JsonArray(), range = new JsonArray();
        range.add("");
        range.add(0);
        range.add(corners);
        ranges.add(range);
        json.add("ranges", ranges);
        model.apply(Message.of(json, data.array()));
    }

    private static void place(SceneModel model, String id, double x, double y, double z, double turn) {
        JsonObject json = Message.json("objects");
        JsonArray items = new JsonArray(), item = new JsonArray();
        item.add(id);
        item.add(id);
        item.add(false);
        items.add(item);
        json.add("items", items);
        ByteBuffer m = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        double c = Math.cos(turn), s = Math.sin(turn);
        for (double v : new double[] {c, -s, 0, x, s, c, 0, y, 0, 0, 1, z, 0, 0, 0, 1}) {
            m.putFloat((float) v);
        }
        model.apply(Message.of(json, m.array()));
    }

    private static List<Hulls.Hull> at(Hulls hulls, SceneModel model, float frame) throws InterruptedException {
        SceneEntry entry = new SceneEntry("test", "Test", "minecraft:overworld", 100, 64, -50, 30, 1, "", false, true, false, "", 1, 0, "");
        List<Hulls.Hull> found = List.of();
        for (int i = 0; i < 100; i++) {
            found = hulls.at(entry, model, null, frame, 24, null, 1, 0.15F, box -> true);
            hulls.refresh();
            Thread.sleep(5);
        }
        return found;
    }

    public static void main(String[] args) throws Exception {
        SceneModel model = new SceneModel();
        // a car: 4 x 2 x 1.5, a door of 1 x 1 in a side, a window of 1 x 0.5 in the front, with a crack of 1 cm around the door
        mesh(model, "car", new double[] {0, 0, 0, 4, 0, 0, 0, 2, 0}, new double[] {0, 0, 1.5, 4, 0, 0, 0, 2, 0}, new double[] {0, 2, 0, 4, 0, 0, 0, 0, 1.5},
                new double[] {0, 0, 0, 0, 2, 0, 0, 0, 1.5}, new double[] {4, 0, 0, 0, 2, 0, 0, 0, 0.8}, new double[] {4, 0, 1.4, 0, 2, 0, 0, 0, 0.1},
                new double[] {4, 0, 0.8, 0, 0.5, 0, 0, 0, 0.6}, new double[] {4, 1.5, 0.8, 0, 0.5, 0, 0, 0, 0.6},
                new double[] {0, 0, 0, 1.5, 0, 0, 0, 0, 1.5}, new double[] {2.5, 0, 0, 1.5, 0, 0, 0, 0, 1.5}, new double[] {1.5, 0, 0, 1, 0, 0, 0, 0, 0.2},
                new double[] {1.5, 0, 1.2, 1, 0, 0, 0, 0, 0.3});
        mesh(model, "door", new double[] {0.01, 0, 0.01, 0.98, 0, 0, 0, 0, 0.98});
        mesh(model, "glass", new double[] {0, 0, 0, 0, 1, 0, 0, 0, 0.6});
        place(model, "car", 0, 0, 0, 0);
        place(model, "door", 1.5, 0, 0.2, 0);
        place(model, "glass", 4, 0.5, 0.8, 0);
        Hulls hulls = new Hulls();
        List<Hulls.Hull> closed = at(hulls, model, 10);
        check("a closed car: " + closed.size(), closed.size() == 1);
        Hulls.Hull hull = closed.get(0);
        double yaw = Math.toRadians(-30); // scene to world
        double bx = 2, by = 1, bz = 0.7;
        double[] in = {100 + Math.cos(yaw) * bx + Math.sin(yaw) * -by, 64 + bz, -50 - Math.sin(yaw) * bx + Math.cos(yaw) * -by};
        check("its inside is dry", hull.dry(in[0], in[1], in[2]));
        check("not what is around", !hull.dry(in[0], in[1] + 1.2, in[2]) && !hull.dry(in[0], in[1] - 1, in[2]));
        check("in the axes of the largest: " + hull.key(), hull.key().equals("car"));
        place(model, "door", 1.5, 0, 0.2, -1.2);
        List<Hulls.Hull> opening = at(hulls, model, 30);
        check("a door opens: water comes in", opening.size() == 1 && opening.get(0).water() > 64 && opening.get(0).water() < 65.5);
        check("full after a while", at(hulls, model, 10 + 24 * 3).isEmpty());
        check("back in time, dry again", at(hulls, model, 10).isEmpty()); // the pose is still the one of an open door
        place(model, "door", 1.5, 0, 0.2, 0);
        check("closed again", at(hulls, model, 100).size() == 1);
        place(model, "glass", 4, 0.5, 5, 0);
        check("without its window, it is open", at(hulls, model, 400).isEmpty());
        System.out.println(failed == 0 ? "PASSED" : failed + " FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
