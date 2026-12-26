package blendermine.client.screen;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** A character of a scene speaks: who, what, letter after letter, and what may be answered. */
public final class DialogueScreen extends Screen {
    private static final int LETTERS = 45, LINE = 11, ROW = 22, MAX_WIDTH = 420;
    private final String text;
    private final List<String> labels;
    private final Consumer<String> chosen;
    private final long since = System.nanoTime();
    private boolean whole;
    private int left, top, wide, high;
    private List<FormattedCharSequence> lines = List.of();

    public DialogueScreen(String speaker, String text, List<String> labels, Consumer<String> chosen) {
        super(Component.literal(speaker));
        this.text = text;
        this.labels = labels;
        this.chosen = chosen;
    }

    @Override
    protected void init() {
        wide = Math.min(MAX_WIDTH, width - 20);
        lines = font.split(Component.literal(text), wide - 24);
        int columns = labels.size() > 2 ? 2 : Math.max(1, labels.size()), rows = (labels.size() + columns - 1) / columns;
        high = 30 + lines.size() * LINE + rows * ROW + 6;
        left = (width - wide) / 2;
        top = Math.max(4, height - high - 34);
        int each = (wide - 24 - (columns - 1) * 4) / columns;
        for (int i = 0; i < labels.size(); i++) {
            String label = labels.get(i);
            addRenderableWidget(Button.builder(Component.literal(label), button -> choose(label))
                    .bounds(left + 12 + i % columns * (each + 4), top + 28 + lines.size() * LINE + i / columns * ROW, each, 20).build());
        }
    }

    private void choose(String label) {
        onClose();
        chosen.accept(label);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int number = event.key() - com.mojang.blaze3d.platform.InputConstants.KEY_1;
        if (number >= 0 && number < labels.size()) {
            choose(labels.get(number));
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean twice) {
        if (super.mouseClicked(event, twice)) {
            return true;
        }
        whole = true; // who reads fast does not wait
        return true;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partial) {
        graphics.fill(left, top, left + wide, top + high, 0xD0101014);
        graphics.fill(left, top, left + wide, top + 1, 0xFFE8A33D);
        graphics.text(font, getTitle(), left + 12, top + 9, 0xFFFFC163);
        int may = whole ? Integer.MAX_VALUE : (int) ((System.nanoTime() - since) / 1e9 * LETTERS);
        for (int i = 0; i < lines.size() && may > 0; i++) {
            int[] room = {may};
            FormattedCharSequence line = lines.get(i), shown = sink -> {
                int[] count = {0};
                return line.accept((at, style, letter) -> count[0]++ >= room[0] || sink.accept(at, style, letter));
            };
            graphics.text(font, shown, left + 12, top + 24 + i * LINE, 0xFFFFFFFF);
            int[] size = {0};
            line.accept((at, style, letter) -> {
                size[0]++;
                return true;
            });
            may -= size[0];
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
