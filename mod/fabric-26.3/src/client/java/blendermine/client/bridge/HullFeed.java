package blendermine.client.bridge;

import blendermine.client.render.HullView;
import blendermine.core.client.ClientScene;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.water.Flood;
import blendermine.core.water.Hulls;
import blendermine.core.water.Water.Key;
import blendermine.core.water.WaterState;
import blendermine.water.Waters;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;

/** What is closed among the objects of the scene, for the water of Blender's own views: see {@link HullView}. */
final class HullFeed {
    private static final int MOST = 4;

    private List<Hulls.Grid> sent = List.of();
    private String before = "";
    private int stamp;

    void forget() {
        sent = List.of();
        before = "";
    }

    /** Null if Blender knows it already. */
    Message update(ClientLevel level, ClientScene scene, BlockPos origin, Vec3 eyes) {
        WaterState water = null;
        for (WaterState state : Waters.states(level)) {
            water = scene != null && state.entry.id().equals(scene.entry().id()) ? state : water;
        }
        List<Hulls.Hull> hulls = water == null ? List.of() : new ArrayList<>(Waters.hulls(level, water, 1));
        if (hulls.isEmpty() && sent.isEmpty()) {
            return null;
        }
        if (hulls.size() > 1) {
            hulls.sort(Comparator.comparingDouble(hull -> HullView.away(hull, eyes)));
            hulls = hulls.subList(0, Math.min(MOST, hulls.size()));
        }
        List<Hulls.Grid> grids = hulls.stream().map(Hulls.Hull::grid).toList();
        boolean same = grids.size() == sent.size();
        for (int i = 0; same && i < grids.size(); i++) {
            same = grids.get(i) == sent.get(i);
        }
        JsonArray items = new JsonArray();
        int height = 0;
        stamp += same ? 0 : 1;
        for (Hulls.Hull hull : hulls) {
            Hulls.Grid grid = hull.grid();
            Vector4f around = HullView.outside(level, water, hull, origin.getY());
            int tint = BiomeColors.getAverageWaterColor(level, BlockPos.containing(hull.toWorld()[3], hull.toWorld()[7], hull.toWorld()[11]));
            SceneModel.Instance instance = scene.model().instances().stream().filter(one -> one.key().equals(hull.key())).findFirst().orElse(null);
            JsonObject item = new JsonObject();
            item.addProperty("key", hull.key());
            item.addProperty("stamp", stamp);
            item.add("matrix", numbers(instance == null ? new double[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1} : doubles(instance.matrix())));
            item.add("from", numbers(grid.from));
            item.add("side", numbers(grid.side));
            item.add("size", numbers(grid.nx, grid.ny, grid.nz));
            item.addProperty("across", HullView.layers(grid));
            item.addProperty("row", height);
            item.addProperty("water", round(Math.max(-1e5, hull.water() - origin.getY())));
            item.addProperty("open", around.x >= 1 ? 0 : round(WaterState.run(water.get(Key.FLOOD), Math.min(Flood.REACH, around.x * 127.5), water.fade)));
            item.addProperty("sea", round(around.y));
            item.addProperty("stays", round(around.z));
            item.add("tint", numbers((tint >> 16 & 255) / 255.0, (tint >> 8 & 255) / 255.0, (tint & 255) / 255.0));
            items.add(item);
            height += grid.ny * ((grid.nz + HullView.layers(grid) - 1) / HullView.layers(grid));
        }
        String now = items.toString();
        if (same && now.equals(before)) {
            return null;
        }
        before = now;
        sent = grids;
        JsonObject json = Message.json("mc_hulls");
        json.add("items", items);
        if (same) {
            return Message.of(json);
        }
        height = Math.max(1, height);
        json.addProperty("width", HullView.WIDTH);
        json.addProperty("height", height);
        json.addProperty("stamp", stamp);
        byte[] cubes = new byte[HullView.WIDTH * height];
        int row = 0;
        for (Hulls.Grid grid : grids) {
            int across = HullView.layers(grid);
            for (int z = 0; z < grid.nz; z++) {
                for (int y = 0; y < grid.ny; y++) {
                    System.arraycopy(grid.cubes, (z * grid.ny + y) * grid.nx, cubes, (row + z / across * grid.ny + y) * HullView.WIDTH + z % across * grid.nx, grid.nx);
                }
            }
            row += grid.ny * ((grid.nz + across - 1) / across);
        }
        return Message.of(json, cubes);
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    private static double[] doubles(float[] values) {
        double[] out = new double[values.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = values[i];
        }
        return out;
    }

    private static JsonArray numbers(double... values) {
        JsonArray array = new JsonArray();
        for (double value : values) {
            array.add(value == Math.rint(value) && Math.abs(value) < 1e6 ? (Number) (int) value : (Number) value);
        }
        return array;
    }
}
