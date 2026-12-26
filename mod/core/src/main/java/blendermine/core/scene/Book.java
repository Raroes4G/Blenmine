package blendermine.core.scene;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * A mesh whose number of vertices changes with time (a fluid, a fracture, nodes that add and remove): the whole of it at some
 * frames, like the pages of a flipbook, each squeezed (see {@code _page} in bake.py) and opened just before it is shown.
 */
public final class Book {
    /** Room for the open pages of one book. */
    private static final long OPEN = 96L << 20;

    private record Page(int at, int offset, int size, int unique, int corners, List<SceneModel.Range> ranges, float[] low, float[] extent, float[] spread, boolean colored) {}

    public final String mesh;
    private final ByteBuffer data;
    private final List<Page> pages = new ArrayList<>();
    private final int[] starts;
    private final int frames;
    private final Map<Integer, CompletableFuture<SceneModel.Mesh>> open = new LinkedHashMap<>(16, 0.75F, true);
    private long held;

    /** @param frames of the timeline: what comes after them, what a creature does, is not in the book */
    Book(JsonObject json, ByteBuffer data, int frames) {
        this.data = data;
        this.frames = frames;
        mesh = json.get("id").getAsString();
        for (JsonElement e : json.getAsJsonArray("pages")) {
            JsonObject p = e.getAsJsonObject();
            List<SceneModel.Range> ranges = new ArrayList<>();
            for (JsonElement r : p.getAsJsonArray("ranges")) {
                JsonArray range = r.getAsJsonArray();
                ranges.add(new SceneModel.Range(range.get(0).getAsString(), range.get(1).getAsInt(), range.get(2).getAsInt()));
            }
            Page page = new Page(p.get("at").getAsInt(), p.get("offset").getAsInt(), p.get("size").getAsInt(), p.get("unique").getAsInt(), p.get("corners").getAsInt(),
                    List.copyOf(ranges), floats(p, "min"), floats(p, "extent"), p.has("uv") ? floats(p, "uv") : null, p.has("colored") && p.get("colored").getAsBoolean());
            if (page.offset < 0 || page.size < 0 || page.corners < 0 || (long) page.offset + page.size > data.capacity()
                    || page.ranges.stream().anyMatch(r -> r.first() < 0 || r.count() < 0 || (long) r.first() + r.count() > page.corners)) {
                throw new IllegalArgumentException("Page shorter than announced");
            }
            pages.add(page);
        }
        starts = pages.stream().mapToInt(Page::at).toArray();
    }

    private static float[] floats(JsonObject json, String name) {
        JsonArray array = json.getAsJsonArray(name);
        float[] out = new float[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsFloat();
        }
        return out;
    }

    public int pages() {
        return pages.size();
    }

    List<String> materials() {
        return pages.stream().flatMap(p -> p.ranges.stream()).map(SceneModel.Range::material).distinct().toList();
    }

    /** The page of a frame, or -1. */
    public int page(float frame) {
        if (frame < 0 || frame >= frames || starts.length == 0) {
            return -1;
        }
        int found = Arrays.binarySearch(starts, (int) (frame + 1e-3F));
        return found >= 0 ? found : -found - 2;
    }

    /** The mesh at a frame, or null when the book says nothing of it. The next page opens meanwhile. */
    public SceneModel.Mesh at(float frame) {
        int page = page(frame);
        if (page < 0) {
            return null;
        }
        CompletableFuture<SceneModel.Mesh> now;
        synchronized (open) {
            now = opened(page);
            opened((page + 1) % pages.size());
            opened(page); // the last used
            var oldest = open.entrySet().iterator();
            while (held > OPEN && open.size() > 3 && oldest.hasNext()) {
                held -= room(pages.get(oldest.next().getKey()));
                oldest.remove();
            }
        }
        return now.join();
    }

    private static long room(Page page) {
        return page.corners * (SceneModel.CORNER + 4L);
    }

    private CompletableFuture<SceneModel.Mesh> opened(int page) {
        CompletableFuture<SceneModel.Mesh> found = open.get(page);
        if (found == null) {
            held += room(pages.get(page));
            found = CompletableFuture.supplyAsync(() -> read(page));
            open.put(page, found);
        }
        return found;
    }

    private SceneModel.Mesh read(int number) {
        Page page = pages.get(number);
        String id = mesh + "#page" + number;
        int unique = page.unique, corners = page.corners, wide = unique < 65536 ? 2 : 4;
        ByteBuffer out = ByteBuffer.allocate(Math.multiplyExact(corners, SceneModel.CORNER + 4)).order(ByteOrder.LITTLE_ENDIAN);
        int spread = unique * 10, colors = spread + (page.spread == null ? 0 : unique * 4), index = colors + (page.colored ? unique * 4 : 0);
        byte[] raw = new byte[index + corners * wide];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data.slice(page.offset, page.size));
            int done = 0;
            while (done < raw.length) {
                int n = inflater.inflate(raw, done, raw.length - done);
                if (n == 0) {
                    throw new IllegalArgumentException("A page of " + mesh + " is cut short");
                }
                done += n;
            }
        } catch (DataFormatException e) {
            throw new IllegalArgumentException("A page of " + mesh + " cannot be read", e);
        } finally {
            inflater.end();
        }
        ByteBuffer in = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        for (int c = 0; c < corners; c++) {
            int v = wide == 2 ? in.getShort(index + c * 2) & 0xFFFF : in.getInt(index + c * 4), o = c * SceneModel.CORNER;
            if (v < 0 || v >= unique) {
                throw new IllegalArgumentException("A page of " + mesh + " is not whole");
            }
            for (int k = 0; k < 3; k++) {
                out.putFloat(o + k * 4, page.low[k] + (in.getShort(v * 6 + k * 2) & 0xFFFF) / 65535F * page.extent[k]);
            }
            for (int k = 0; page.spread != null && k < 2; k++) {
                out.putFloat(o + 12 + k * 4, page.spread[k] + (in.getShort(spread + v * 4 + k * 2) & 0xFFFF) / 65535F * page.spread[2 + k]);
            }
            out.putInt(o + 20, in.getInt(unique * 6 + v * 4));
            out.putInt(o + 24, page.colored ? in.getInt(colors + v * 4) : -1);
            out.putInt(corners * SceneModel.CORNER + c * 4, v);
        }
        return new SceneModel.Mesh(id, -1 - number, corners, unique, page.ranges, out, null);
    }
}
