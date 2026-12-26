package blendermine.client.screen;

import blendermine.client.PhotoMode;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** The panel of the photo mode, on the left; the rest of the screen is the picture: drag to turn, click to focus. */
public final class PhotoScreen extends Screen {
    private static final int WIDTH = 150, ROW = 22;
    private boolean hidden, dragged;
    private double pressX, pressY;
    private boolean pressed;
    private Slider focus;
    /** Where the buttons end. */
    private int below;
    private boolean ahead, back, left, right, up, down, fast;

    public PhotoScreen() {
        super(Component.translatable("blendermine.photo.title"));
    }

    /** From a value to the slider, and back. */
    private static final class Slider extends AbstractSliderButton {
        private final DoubleFunction<Component> text;
        private final DoubleConsumer apply;
        private final double low, high;
        private final boolean curved;

        Slider(int x, int y, double low, double high, boolean curved, double now, DoubleFunction<Component> text, DoubleConsumer apply) {
            super(x, y, WIDTH - 8, 20, Component.empty(), 0);
            this.low = low;
            this.high = high;
            this.curved = curved;
            this.text = text;
            this.apply = apply;
            show(now);
        }

        void show(double now) {
            value = Math.clamp(curved ? Math.log(now / low) / Math.log(high / low) : (now - low) / (high - low), 0, 1);
            updateMessage();
        }

        private double now() {
            return curved ? low * Math.pow(high / low, value) : low + (high - low) * value;
        }

        @Override
        protected void updateMessage() {
            setMessage(text.apply(now()));
        }

        @Override
        protected void applyValue() {
            apply.accept(now());
        }
    }

    private static Component text(String key, Object value) {
        return Component.translatable("blendermine.photo." + key, value);
    }

    private static String number(double v, int digits) {
        return String.format(java.util.Locale.getDefault(), "%." + digits + "f", v);
    }

    /** Of a sensor 24 mm high. */
    private static double length(double fov) {
        return 12 / Math.tan(Math.toRadians(fov) / 2);
    }

    @Override
    protected void init() {
        if (hidden) {
            return;
        }
        int y = 20;
        addRenderableWidget(new Slider(4, y, 10, 300, true, length(PhotoMode.fov), v -> text("length", Math.round(v)),
                v -> PhotoMode.fov = Math.toDegrees(2 * Math.atan(12 / v))));
        addRenderableWidget(new Slider(4, y += ROW, 0, 1, false, PhotoMode.aperture <= 0 ? 0 : 1 - Math.log(PhotoMode.aperture / 0.1) / Math.log(220) * 0.98,
                v -> v < 0.01 ? Component.translatable("blendermine.photo.sharp") : text("aperture", number(aperture(v), aperture(v) < 1 ? 2 : 1)),
                v -> PhotoMode.aperture = v < 0.01 ? 0 : aperture(v)));
        focus = addRenderableWidget(new Slider(4, y += ROW, 0.2, 500, true, PhotoMode.focus, v -> text("focus", number(v, v < 10 ? 1 : 0)), v -> PhotoMode.focus = v));
        addRenderableWidget(new Slider(4, y += ROW, -45, 45, false, PhotoMode.roll(), v -> text("roll", Math.round(v)), v -> PhotoMode.roll(Math.abs(v) < 1 ? 0 : v)));
        addRenderableWidget(new Slider(4, y += ROW, -3, 3, false, PhotoMode.exposure, v -> text("exposure", number(Math.abs(v) < 0.05 ? 0 : v, 1)),
                v -> PhotoMode.exposure = Math.abs(v) < 0.05 ? 0 : v));
        addRenderableWidget(Button.builder(Component.translatable("blendermine.photo.take"), button -> PhotoMode.take()).bounds(4, y += ROW + 4, WIDTH - 8, 20).build());
        Button render = addRenderableWidget(Button.builder(Component.translatable("blendermine.photo.render"), button -> PhotoMode.render()).bounds(4, y += ROW, WIDTH - 8, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("blendermine.photo.render.about"))).build());
        render.active = !PhotoMode.busy();
        addRenderableWidget(Button.builder(Component.translatable("blendermine.photo.hide"), button -> hide()).bounds(4, y += ROW, (WIDTH - 12) / 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("blendermine.photo.close"), button -> onClose()).bounds(8 + (WIDTH - 12) / 2, y, (WIDTH - 12) / 2, 20).build());
        below = y + 20;
    }

    /** f/22 on the left, f/0.1 on the right. */
    private static double aperture(double v) {
        return 0.1 * Math.pow(220, (1 - v) / 0.98);
    }

    private void hide() {
        hidden = !hidden;
        rebuildWidgets();
    }

    @Override
    public void tick() {
        if (!hidden && focus != null && !focus.isFocused()) {
            focus.show(PhotoMode.focus);
        }
        if (!hidden && children().size() > 6 && children().get(6) instanceof Button render) {
            render.active = !PhotoMode.busy();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return true; // the world stands still
    }

    /** Nothing dark over the picture. */
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        if (!hidden) {
            graphics.fill(0, 0, WIDTH, height, 0x90101014);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
        if (hidden) {
            return;
        }
        graphics.text(font, getTitle(), 6, 7, 0xFFFFFFFF, false);
        // under the buttons: what happens first, then the help, as long as there is room
        int y = below + 6;
        for (Component text : new Component[] {PhotoMode.status(), Component.translatable("blendermine.photo.help.mouse"), Component.translatable("blendermine.photo.help.keys")}) {
            var lines = font.split(text, WIDTH - 10);
            boolean first = text == PhotoMode.status();
            if (text.getString().isEmpty() || !first && y + lines.size() * 9 > height) {
                continue;
            }
            for (var line : lines) {
                graphics.text(font, line, 5, y, first ? 0xFFFFE0A0 : 0xFFB0B0B0, false);
                y += 9;
            }
            y += 4;
        }
    }

    private boolean picture(double x) {
        return hidden || x > WIDTH;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (picture(event.x())) {
            pressed = true;
            dragged = false;
            pressX = event.x();
            pressY = event.y();
            setFocused(null);
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (pressed) {
            dragged |= Math.hypot(event.x() - pressX, event.y() - pressY) > 2;
            if (dragged) {
                double scale = minecraft.getWindow().getGuiScale();
                PhotoMode.turn(-dx * scale, -dy * scale); // the picture follows the hand
            }
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (pressed) {
            pressed = false;
            if (!dragged) {
                PhotoMode.focusAt(event.x() / width, event.y() / height);
            }
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (picture(x) && scrollY != 0) {
            double length = Math.clamp(length(PhotoMode.fov) * (scrollY > 0 ? 1.1 : 1 / 1.1), 10, 300);
            PhotoMode.fov = Math.toDegrees(2 * Math.atan(12 / length));
            rebuildWidgets();
            return true;
        }
        return super.mouseScrolled(x, y, scrollX, scrollY);
    }

    private boolean steer(KeyEvent event, boolean on) {
        Options o = minecraft.options;
        if (is(o.keyUp, event)) {
            ahead = on;
        } else if (is(o.keyDown, event)) {
            back = on;
        } else if (is(o.keyLeft, event)) {
            left = on;
        } else if (is(o.keyRight, event)) {
            right = on;
        } else if (is(o.keyJump, event)) {
            up = on;
        } else if (is(o.keyShift, event)) {
            down = on;
        } else if (is(o.keySprint, event)) {
            fast = on;
        } else {
            return false;
        }
        PhotoMode.move((ahead ? 1 : 0) - (back ? 1 : 0), (right ? 1 : 0) - (left ? 1 : 0), (up ? 1 : 0) - (down ? 1 : 0), fast);
        return true;
    }

    private static boolean is(KeyMapping key, KeyEvent event) {
        return key.matches(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (blendermine.client.ClientKeys.PHOTO.matches(event)) {
            onClose();
            return true;
        }
        if (event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_H || minecraft.options.keyToggleGui.matches(event)) {
            hide();
            return true;
        }
        if (event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN) {
            PhotoMode.take();
            return true;
        }
        return steer(event, true) || super.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        return steer(event, false) || super.keyReleased(event);
    }

    @Override
    public void removed() {
        PhotoMode.move(0, 0, 0, false);
    }

    @Override
    public void onClose() {
        PhotoMode.close();
    }
}
