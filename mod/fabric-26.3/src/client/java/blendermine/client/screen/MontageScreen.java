package blendermine.client.screen;

import blendermine.client.Montage;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** The table where a take is cut: see {@link Montage}. The world above shows it, with the camera of each moment. */
public final class MontageScreen extends Screen {
    private static final int TALL = 96, BAR = 14;
    private static final int[] COLORS = {0xFF3D7DE8, 0xFFE8A33D, 0xFF4CB86B, 0xFFC75BC4, 0xFFD9584F, 0xFF49B8C4};
    private Montage montage;
    private double at;
    private boolean plays, drags;
    private long last;

    public MontageScreen() {
        super(text("title"));
        montage = Montage.open(null, 0);
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("blendermine.montage." + key, args);
    }

    public Montage montage() {
        return montage;
    }

    public void go(double seconds) {
        at = Math.clamp(seconds, 0, montage == null ? 0 : montage.length());
        rebuildWidgets();
    }

    private Montage.Cut cut() {
        return montage.cuts.get(montage.at(at));
    }

    private int top() {
        return height - TALL;
    }

    private Button add(int x, int y, int w, Component name, Button.OnPress press) {
        return addRenderableWidget(Button.builder(name, press).bounds(x, y, w, 18).build());
    }

    private Component camera(String kind) {
        String[] parts = kind.split(":");
        return parts.length > 1 ? text(parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[1]) + 1) : text(kind);
    }

    @Override
    protected void init() {
        if (montage == null) {
            return;
        }
        int y = top() + 34, x = 6, each = (width - 12 - 5 * 4) / 6;
        List<String> kinds = montage.kinds();
        Montage.Cut cut = cut();
        add(x, y, each, text(plays ? "pause" : "play"), button -> {
            plays = !plays;
            at = plays && at >= montage.length() - 0.05 ? 0 : at;
            rebuildWidgets();
        });
        add(x + (each + 4), y, each, text("cut"), button -> {
            montage.cut(at);
            rebuildWidgets();
        });
        add(x + 2 * (each + 4), y, each, text("join"), button -> {
            montage.join(montage.at(at));
            rebuildWidgets();
        }).active = montage.at(at) > 0;
        add(x + 3 * (each + 4), y, each, text("camera", camera(cut.camera)), button -> {
            cut.camera = kinds.get((kinds.indexOf(cut.camera) + 1) % kinds.size());
            rebuildWidgets();
        });
        add(x + 4 * (each + 4), y, each, text(cut.aim ? "aims" : "still"), button -> {
            cut.aim = !cut.aim;
            rebuildWidgets();
        }).active = cut.camera.contains(":");
        add(x + 5 * (each + 4), y, each, text("speed", String.format(Locale.ROOT, "%.2f", cut.speed)), button -> {
            int i = 0;
            while (i < Montage.SPEEDS.length - 1 && Montage.SPEEDS[i] < cut.speed + 1e-6) {
                i++;
            }
            cut.speed = cut.speed >= Montage.SPEEDS[Montage.SPEEDS.length - 1] - 1e-6 ? Montage.SPEEDS[0] : Montage.SPEEDS[i];
            rebuildWidgets();
        });
        y += 22;
        add(x, y, each, text("other"), button -> {
            montage.keep();
            montage = Montage.open(montage.take, 1);
            at = 0;
            rebuildWidgets();
        });
        add(x + (each + 4), y, each, text("remove"), button -> { // the one that is seen from, or the nearest
            Montage.place(minecraft, true);
            montage.cuts.stream().filter(one -> !montage.kinds().contains(one.camera)).forEach(one -> one.camera = "film");
            rebuildWidgets();
        }).active = montage.kinds().stream().anyMatch(kind -> kind.startsWith("cam:"));
        int[] size = Montage.SIZES[montage.size];
        add(x + 2 * (each + 4), y, each, Component.literal(size[0] + " x " + size[1]), button -> {
            montage.size = (montage.size + 1) % Montage.SIZES.length;
            rebuildWidgets();
        });
        add(x + 3 * (each + 4), y, each, text("rate", Montage.RATES[montage.rate]), button -> {
            montage.rate = (montage.rate + 1) % Montage.RATES.length;
            rebuildWidgets();
        });
        add(x + 4 * (each + 4), y, each, text("export"), button -> {
            montage.keep();
            montage.film();
            onClose();
        }).active = montage.here() && !Montage.filming();
        add(x + 5 * (each + 4), y, each, text("close"), button -> onClose());
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partial) {
        long now = System.nanoTime();
        if (plays && montage != null) {
            at += (now - last) / 1e9 * cut().speed;
            if (at >= montage.length()) {
                at = montage.length();
                plays = false;
                rebuildWidgets();
            }
        }
        last = now;
        graphics.fill(0, top(), width, height, 0xD0101014);
        if (montage == null) {
            graphics.centeredText(font, text("none"), width / 2, top() + 40, 0xFFFFFFFF);
            return;
        }
        Montage.show(montage.here() ? montage : null, at);
        graphics.text(font, text("take", montage.take, String.format(Locale.ROOT, "%.1f", at), String.format(Locale.ROOT, "%.1f", montage.length()),
                String.format(Locale.ROOT, "%.1f", montage.lasts())), 8, top() + 5, montage.here() ? 0xFFFFC163 : 0xFFFF6060);
        int left = 8, wide = width - 16, y = top() + 17;
        for (int i = 0; i < montage.cuts.size(); i++) {
            Montage.Cut cut = montage.cuts.get(i);
            int a = left + (int) (cut.from / montage.length() * wide), b = left + (int) (montage.end(i) / montage.length() * wide);
            graphics.fill(a, y, Math.max(a + 1, b - 1), y + BAR, COLORS[i % COLORS.length]);
            Component name = Component.literal("").append(camera(cut.camera)).append(cut.speed == 1 ? "" : String.format(Locale.ROOT, " x%.2f", cut.speed));
            if (font.width(name) < b - a - 6) {
                graphics.text(font, name, a + 4, y + 3, 0xFFFFFFFF);
            }
        }
        int head = left + (int) (at / montage.length() * wide);
        graphics.fill(head - 1, y - 3, head + 1, y + BAR + 3, 0xFFFFFFFF);
    }

    private boolean drag(double x, double y) {
        if (montage == null || y < top() + 12 || y > top() + 34) {
            return false;
        }
        go((x - 8) / (width - 16) * montage.length());
        return true;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean twice) {
        drags = drag(event.x(), event.y());
        return drags || super.mouseClicked(event, twice);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (drags && montage != null) {
            go((event.x() - 8) / (width - 16) * montage.length());
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        drags = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (montage != null && event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_SPACE) {
            plays = !plays;
            rebuildWidgets();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void removed() {
        Montage.show(null, 0);
        if (montage != null) {
            montage.keep();
        }
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
