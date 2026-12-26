package blendermine.client.screen;

import blendermine.client.BlenderMineClient;
import blendermine.client.PlaceTool;
import blendermine.client.SceneInfos;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.scene.Weight;
import blendermine.core.world.SceneEntry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;

/** The scenes of the world, with a picture of each: open, place, hide, copy, share them, and see what they cost. */
public final class ScenesScreen extends Screen {
    private static final int ROW = 52, SIDE = 206, TOP = 24, BOTTOM = 28;
    private static String chosen = "";
    private double scroll;
    private boolean renaming, sure;
    private EditBox name;

    public ScenesScreen() {
        super(Component.translatable("blendermine.scenes.title"));
    }

    private static Studio studio() {
        return BlenderMineClient.studio();
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("blendermine.scenes." + key, args);
    }

    private double distance(SceneEntry entry) {
        return here(entry) ? entry.distanceTo(minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ()) : Double.MAX_VALUE;
    }

    private boolean here(SceneEntry entry) {
        return minecraft.level != null && entry.dimension().equals(minecraft.level.dimension().identifier().toString());
    }

    /** The nearest first. */
    private List<ClientScene> scenes() {
        List<ClientScene> list = studio() == null || minecraft.player == null ? List.of() : new ArrayList<>(studio().scenes());
        list.removeIf(scene -> scene.entry().generated());
        if (list.size() > 1) {
            list.sort(Comparator.comparingDouble((ClientScene scene) -> distance(scene.entry())).thenComparing(scene -> scene.entry().name()));
        }
        return list;
    }

    private ClientScene chosen() {
        ClientScene scene = studio() == null ? null : studio().scene(chosen);
        if (scene == null) {
            List<ClientScene> all = scenes();
            scene = all.isEmpty() ? null : all.getFirst();
            chosen = scene == null ? "" : scene.entry().id();
        }
        return scene;
    }

    /** Of the large portrait: what is written under it goes first. */
    private int tall() {
        return Math.clamp(height - BOTTOM - 4 * 22 - 122, 30, 119);
    }

    private int side() {
        return width - SIDE;
    }

    @Override
    protected void init() {
        ClientScene scene = chosen();
        int x = side() + 8, half = (SIDE - 20) / 2, y = height - BOTTOM - 4 * 22;
        if (scene != null) {
            SceneEntry entry = scene.entry();
            if (renaming) {
                name = addRenderableWidget(new EditBox(font, x, 8 + tall() + 3, SIDE - 38, 18, text("rename")));
                name.setMaxLength(blendermine.core.world.SceneServer.MAX_NAME);
                name.setValue(entry.name());
                setInitialFocus(name);
                addRenderableWidget(Button.builder(Component.literal("✔"), button -> rename()).bounds(x + SIDE - 36, 8 + tall() + 2, 20, 20).build());
            }
            if (scene.model() != null && scene.model().extra("tune") != null) { // made to be set from here
                add(x, y - 22, SIDE - 16, "tune", button -> TuneScreen.open(entry.id()));
            }
            add(x, y, half, "open", button -> {
                onClose();
                studio().open(entry.id());
            });
            add(x + half + 4, y, half, "place", button -> {
                onClose();
                if (entry.hidden()) {
                    command("show " + entry.id());
                }
                PlaceTool.INSTANCE.begin(scene);
            });
            add(x, y += 22, half, "duplicate", button -> command("duplicate " + entry.id()));
            add(x + half + 4, y, half, entry.hidden() ? "show" : "hide", button -> command((entry.hidden() ? "show " : "hide ") + entry.id()));
            add(x, y += 22, half, "share", button -> {
                onClose();
                studio().share(entry.id());
            }).active = entry.revision() > 0;
            add(x + half + 4, y, half, entry.playing() ? "stop" : "play", button -> command((entry.playing() ? "stop " : "play ") + entry.id()))
                    .active = scene.model() == null || scene.model().animation() != null;
            add(x, y += 22, half, "rename", button -> {
                renaming = !renaming;
                rebuildWidgets();
            });
            Button delete = add(x + half + 4, y, half, sure ? "delete.sure" : "delete", button -> {
                if (sure) {
                    command("delete " + entry.id());
                }
                sure = !sure;
                rebuildWidgets();
            });
            delete.setTooltip(Tooltip.create(text("delete.about")));
        }
        int each = Math.min(130, (side() - 16) / 3);
        add(6, height - 24, each, "new", button -> {
            onClose();
            BlenderMineClient.create(minecraft);
        });
        Button measure = add(6 + each + 4, height - 24, each, "measure", button -> SceneInfos.measure(scenes().stream().filter(one -> one.model() != null
                && here(one.entry()) && one.entry().placed() && distance(one.entry()) < 128).map(one -> one.entry().id()).toList()));
        measure.setTooltip(Tooltip.create(text("measure.about")));
        add(6 + 2 * (each + 4), height - 24, each, "grapple", button -> command("grapple"));
        add(x, height - 24, half, "montage", button -> minecraft.gui.setScreen(new MontageScreen()));
        add(x + half + 4, height - 24, half, "close", button -> onClose());
    }

    private Button add(int x, int y, int width, String key, Button.OnPress press) {
        return addRenderableWidget(Button.builder(text(key), press).bounds(x, y, width, 20).build());
    }

    private void command(String command) {
        minecraft.player.connection.sendCommand(blendermine.server.SceneCommands.COMMAND + " " + command);
    }

    private void rename() {
        if (name != null && !name.getValue().isBlank()) {
            command("rename " + chosen + " " + name.getValue().strip());
        }
        renaming = false;
        rebuildWidgets();
    }

    private String shown = "";

    @Override
    public void tick() {
        if (studio() == null || minecraft.player == null) {
            onClose();
            return;
        }
        SceneInfos.look(studio());
        ClientScene scene = chosen();
        String now = scene == null ? "" : scene.entry().id() + scene.entry().hidden() + scene.entry().playing() + scene.entry().revision();
        if (!now.equals(shown)) { // the buttons say what may be done with it
            shown = now;
            if (!renaming) {
                rebuildWidgets();
            }
        }
    }

    /** The world goes on behind: what a scene costs is measured on it. */
    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        graphics.fill(0, 0, width, height, SceneInfos.measuring() ? 0x60101014 : 0xB0101014);
        graphics.fill(side(), 0, width, height, 0x60000000);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
        List<ClientScene> scenes = scenes();
        graphics.text(font, text("count", scenes.size()), 8, 8, 0xFFFFFFFF, false);
        if (scenes.isEmpty()) {
            graphics.centeredText(font, text("none"), side() / 2, height / 2, 0xFFB0B0B0);
        }
        int bottom = height - BOTTOM;
        scroll = Math.clamp(scroll, 0, Math.max(0, scenes.size() * ROW - (bottom - TOP)));
        graphics.enableScissor(0, TOP, side(), bottom);
        for (int i = 0; i < scenes.size(); i++) {
            int y = TOP + i * ROW - (int) scroll;
            if (y > bottom || y + ROW < TOP) {
                continue;
            }
            SceneEntry entry = scenes.get(i).entry();
            boolean over = mouseX < side() && mouseY >= Math.max(TOP, y) && mouseY < Math.min(bottom, y + ROW);
            if (entry.id().equals(chosen) || over) {
                graphics.fill(4, y, side() - 4, y + ROW - 2, entry.id().equals(chosen) ? 0x60E8913A : 0x30FFFFFF);
            }
            portrait(graphics, SceneInfos.of(entry.id()), 6, y + 1, 76, 48);
            graphics.text(font, font.plainSubstrByWidth(entry.name(), side() - 100), 88, y + 5, entry.hidden() ? 0xFF909090 : 0xFFFFFFFF, false);
            graphics.text(font, place(entry), 88, y + 18, 0xFFB0B0B0, false);
            graphics.text(font, cost(entry.id(), true), 88, y + 31, 0xFFB0B0B0, false);
        }
        graphics.disableScissor();
        if (scenes.size() * ROW > bottom - TOP) {
            int whole = bottom - TOP, size = Math.max(16, whole * whole / (scenes.size() * ROW)), at = (int) (scroll / (scenes.size() * ROW - whole) * (whole - size));
            graphics.fill(side() - 3, TOP + at, side() - 1, TOP + at + size, 0x80FFFFFF);
        }
        ClientScene scene = chosen();
        if (scene != null) {
            details(graphics, scene.entry());
        }
    }

    private static void portrait(GuiGraphicsExtractor graphics, SceneInfos.Info info, int x, int y, int w, int h) {
        graphics.fill(x, y, x + w, y + h, 0x40000000);
        if (info.portrait != null) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, info.portrait, x, y, 0, 0, w, h, SceneInfos.WIDTH, SceneInfos.HEIGHT, SceneInfos.WIDTH, SceneInfos.HEIGHT);
        }
    }

    private Component place(SceneEntry entry) {
        Component where = !entry.wearer().isEmpty() ? text("worn") : here(entry) ? text("distance", Math.round(distance(entry))) : Component.literal(entry.dimension().replace("minecraft:", ""));
        return entry.hidden() ? text("hidden", where) : where;
    }

    private static String number(double v) {
        return v >= 1e6 ? String.format(Locale.getDefault(), "%.1f M", v / 1e6) : v >= 1e4 ? String.format(Locale.getDefault(), "%.0f k", v / 1e3) : String.format(Locale.getDefault(), "%.0f", v);
    }

    /** In one line: what was measured, or what there is to draw. */
    private static Component cost(String id, boolean brief) {
        SceneInfos.Info info = SceneInfos.of(id);
        if (id.equals(SceneInfos.measured())) {
            return text("measuring", Math.round(SceneInfos.progress() * 100));
        }
        if (!Double.isNaN(info.cost)) {
            int color = info.cost < 1.5 ? 0x80E080 : info.cost < 5 ? 0xFFD060 : 0xFF7050;
            return text(brief ? "cost" : "cost.long", String.format(Locale.getDefault(), "%.1f", info.cost), Math.round(info.without), Math.round(info.with))
                    .copy().withStyle(style -> style.withColor(color));
        }
        return info.weight == null ? Component.empty() : text("triangles", number(info.weight.triangles()));
    }

    private void details(GuiGraphicsExtractor graphics, SceneEntry entry) {
        int x = side() + 8, y = 8, tall = tall(), wide = Math.min(SIDE - 16, tall * SceneInfos.WIDTH / SceneInfos.HEIGHT);
        SceneInfos.Info info = SceneInfos.of(entry.id());
        portrait(graphics, info, x + (SIDE - 16 - wide) / 2, y, wide, tall);
        y += tall + 5;
        if (!renaming) {
            graphics.text(font, Component.literal(font.plainSubstrByWidth(entry.name(), SIDE - 16)).withStyle(ChatFormatting.BOLD), x, y, 0xFFFFFFFF, false);
        }
        y += renaming ? 20 : 12;
        int limit = height - BOTTOM - 4 * 22 - 8;
        List<Component> lines = new ArrayList<>();
        if (info.weight != null) {
            Weight w = info.weight;
            lines.add(text("weight", number(w.triangles()), w.parts(), String.format(Locale.getDefault(), "%.0f", w.bytes() / 1e6)));
            lines.add(cost(entry.id(), false));
            if (Double.isNaN(info.cost) || SceneInfos.measuring()) {
                lines.removeLast();
            }
            lines.add(advice(w).copy().withStyle(ChatFormatting.YELLOW));
        } else {
            lines.add(text(entry.revision() == 0 ? "unsaved" : "reading"));
        }
        for (Component line : lines) {
            for (var part : font.split(line, SIDE - 16)) {
                if (y + 9 > limit) {
                    return;
                }
                graphics.text(font, part, x, y, 0xFFC8C8C8, false);
                y += 10;
            }
            y += 3;
        }
    }

    private static Component advice(Weight w) {
        return switch (w.advice()) {
            case LIGHT -> text("advice.light");
            case TRIANGLES -> text("advice.triangles", w.heaviest(), number(w.heaviestTriangles()));
            case PARTS -> text("advice.parts", w.parts());
            case IMAGES -> text("advice.images", w.largest(), w.largestSize());
            case ANIMATION -> text("advice.animation", Math.round(w.animation() / 1e6));
            case VIEWS -> text("advice.views", w.views());
            case PARTICLES -> text("advice.particles", w.emitters());
        };
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (event.x() < side() && event.y() >= TOP && event.y() < height - BOTTOM) {
            int row = (int) ((event.y() - TOP + scroll) / ROW);
            List<ClientScene> scenes = scenes();
            if (row >= 0 && row < scenes.size()) {
                String id = scenes.get(row).entry().id();
                if (doubleClick && id.equals(chosen)) {
                    onClose();
                    studio().open(id);
                    return true;
                }
                chosen = id;
                renaming = sure = false;
                rebuildWidgets();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (x < side()) {
            scroll -= scrollY * ROW / 2;
            return true;
        }
        return super.mouseScrolled(x, y, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (renaming && event.isConfirmation()) {
            rename();
            return true;
        }
        return super.keyPressed(event);
    }

    /** For the tests. */
    public static void choose(String id) {
        chosen = id;
    }

    @Override
    public void removed() {
        SceneInfos.stop();
    }
}
