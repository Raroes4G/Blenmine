package blendermine.client.screen;

import blendermine.client.BlenderMineClient;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The settings of a scene made with Geometry Nodes (extra "tune", see {@code tune.py}): Blender, behind, works it out again at
 * each move of a slider, and the world shows it at once. It is kept, or it is as it was before.
 */
public final class TuneScreen extends Screen {
    private static final int WIDE = 170, ROW = 24;
    private final String id;
    /** What is set, by object, modifier and input. */
    private final Map<String, JsonObject> set = new LinkedHashMap<>();
    private final Map<String, JsonObject> waiting = new LinkedHashMap<>();
    private long sent;
    private int first, rows;
    private boolean asked, done;
    private Button keep;

    private TuneScreen(String id) {
        super(Component.translatable("blendermine.tune.title"));
        this.id = id;
    }

    /** What Blender has of another scene is not put aside for this. */
    public static void open(String id) {
        Studio studio = BlenderMineClient.studio();
        if (studio == null || studio.scene(id) == null) {
            return;
        }
        if (studio.unsaved() && studio.current() != null && !studio.current().entry().id().equals(id)) {
            BlenderMineClient.tell(true, "tune.busy", studio.current().entry().name());
            return;
        }
        Minecraft.getInstance().gui.setScreen(new TuneScreen(id));
    }

    private ClientScene scene() {
        return BlenderMineClient.studio() == null ? null : BlenderMineClient.studio().scene(id);
    }

    /** Blender has the scene: what is set is seen. */
    public boolean ready() {
        Studio studio = BlenderMineClient.studio();
        return studio != null && studio.ready() && studio.current() != null && studio.current().entry().id().equals(id) && scene().live();
    }

    private static String key(JsonObject item) {
        return item.get("object").getAsString() + "|" + item.get("modifier").getAsString() + "|" + item.get("input").getAsString();
    }

    private List<JsonObject> items() {
        Message extra = scene() == null || scene().model() == null ? null : scene().model().extra("tune");
        List<JsonObject> out = new ArrayList<>();
        if (extra != null) {
            for (JsonElement e : extra.json.getAsJsonArray("items")) {
                out.add(e.getAsJsonObject());
            }
        }
        return out;
    }

    @Override
    protected void init() {
        if (!asked) {
            asked = true;
            BlenderMineClient.studio().openQuietly(id);
        }
        List<JsonObject> items = items();
        rows = Math.max(1, (height - 74) / ROW);
        first = Math.clamp(first, 0, Math.max(0, items.size() - rows));
        int x = width - WIDE - 8, y = 26;
        for (JsonObject item : items.subList(first, Math.min(items.size(), first + rows))) {
            JsonObject now = set.computeIfAbsent(key(item), k -> item.deepCopy());
            if (now.get("kind").getAsString().equals("bool") || now.get("kind").getAsString().equals("menu")) {
                addRenderableWidget(Button.builder(label(now), button -> {
                    int many = now.has("names") ? now.getAsJsonArray("names").size() : 2;
                    change(now, (now.get("value").getAsInt() + 1) % many);
                    button.setMessage(label(now));
                }).bounds(x, y, WIDE, 20).build());
            } else {
                addRenderableWidget(new Slider(x, y, now));
            }
            y += ROW;
        }
        keep = addRenderableWidget(Button.builder(Component.translatable("blendermine.tune.keep"), button -> finish(true)).bounds(x, height - 26, WIDE / 2 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("blendermine.tune.cancel"), button -> finish(false)).bounds(x + WIDE / 2 + 2, height - 26, WIDE / 2 - 2, 20).build());
        keep.active = ready();
    }

    private static Component label(JsonObject item) {
        String kind = item.get("kind").getAsString();
        double value = item.get("value").getAsDouble();
        Object shown = switch (kind) {
            case "bool" -> Component.translatable(value > 0 ? "options.on" : "options.off");
            case "menu" -> item.getAsJsonArray("names").get((int) value).getAsString();
            case "int" -> String.valueOf(Math.round(value));
            default -> String.format(Locale.ROOT, "%.2f", value);
        };
        return Component.literal(item.get("name").getAsString() + " : ").append(shown instanceof Component c ? c : Component.literal(shown.toString()));
    }

    private void change(JsonObject item, double value) {
        item.addProperty("value", value);
        waiting.put(key(item), item);
    }

    /** For the tests: as if the slider was moved. */
    public boolean set(String name, double value) {
        for (JsonObject item : set.values()) {
            if (item.get("name").getAsString().equals(name)) {
                change(item, value);
                rebuildWidgets();
                return true;
            }
        }
        return false;
    }

    private final class Slider extends AbstractSliderButton {
        private final JsonObject item;

        Slider(int x, int y, JsonObject item) {
            super(x, y, WIDE, 20, label(item), 0);
            this.item = item;
            double low = item.get("low").getAsDouble(), high = item.get("high").getAsDouble();
            value = Math.clamp((item.get("value").getAsDouble() - low) / (high - low), 0, 1);
        }

        @Override
        protected void updateMessage() {
            setMessage(label(item));
        }

        @Override
        protected void applyValue() {
            double low = item.get("low").getAsDouble(), high = item.get("high").getAsDouble(), now = low + value * (high - low);
            change(item, item.get("kind").getAsString().equals("int") ? Math.round(now) : now);
        }
    }

    @Override
    public void tick() {
        if (BlenderMineClient.studio() == null || scene() == null) {
            done = true;
            onClose();
            return;
        }
        if (keep != null) {
            keep.active = ready();
        }
        if (ready() && !waiting.isEmpty() && System.nanoTime() - sent > 90_000_000L) {
            JsonObject json = Message.json("mc_tune");
            JsonArray items = new JsonArray();
            waiting.values().forEach(items::add);
            json.add("items", items);
            BlenderMineClient.studio().post(Message.of(json));
            waiting.clear();
            sent = System.nanoTime();
        }
    }

    public void finish(boolean kept) {
        done = true;
        BlenderMineClient.studio().finish(kept);
        super.onClose();
    }

    @Override
    public void onClose() { // Escape: as it was before
        if (!done) {
            finish(false);
            return;
        }
        super.onClose();
    }

    @Override
    public boolean mouseScrolled(double x, double y, double across, double up) {
        first -= (int) Math.signum(up);
        rebuildWidgets();
        return true;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partial) {
        graphics.fill(width - WIDE - 14, 0, width, height, 0xA0101014);
        String name = scene() == null ? "" : scene().entry().name();
        graphics.text(font, Component.literal(name), width - WIDE - 8, 10, 0xFFFFC163);
        if (!ready()) {
            graphics.text(font, Component.translatable("blendermine.tune.wait"), width - WIDE - 8, height - 40, 0xFFCCCCCC);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
