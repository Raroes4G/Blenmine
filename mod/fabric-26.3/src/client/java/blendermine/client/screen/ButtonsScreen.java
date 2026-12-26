package blendermine.client.screen;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Buttons a script shows: an elevator asks which floor, a shop what to buy. Escape closes without choosing. */
public final class ButtonsScreen extends Screen {
    private final List<String> labels;
    private final Consumer<String> chosen;
    private final LinearLayout layout = LinearLayout.vertical().spacing(6);

    public ButtonsScreen(String title, List<String> labels, Consumer<String> chosen) {
        super(Component.literal(title));
        this.labels = labels;
        this.chosen = chosen;
    }

    @Override
    protected void init() {
        layout.defaultCellSetting().alignHorizontallyCenter();
        if (!getTitle().getString().isEmpty()) {
            layout.addChild(new StringWidget(getTitle(), font));
        }
        for (String label : labels) {
            layout.addChild(Button.builder(Component.literal(label), button -> {
                onClose();
                chosen.accept(label);
            }).width(200).build());
        }
        layout.visitWidgets(this::addRenderableWidget);
        repositionElements();
    }

    @Override
    protected void repositionElements() {
        layout.arrangeElements();
        FrameLayout.centerInRectangle(layout, getRectangle());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
