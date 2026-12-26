package blendermine.client.screen;

import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

/** The mod carries a Blender, a program: it is written on this computer only after a yes, in the folder said here. Escape is a no. */
public final class InstallScreen extends ConfirmScreen {
    public InstallScreen(Path folder, long megabytes, Consumer<Boolean> answer) {
        super(answer::accept, Component.translatable("blendermine.install.title"),
                Component.translatable("blendermine.install.text", megabytes, Component.literal(folder.toString()).withStyle(net.minecraft.ChatFormatting.AQUA)));
    }

    @Override
    protected void addButtons(LinearLayout buttons) {
        yesButton = buttons.addChild(Button.builder(Component.translatable("blendermine.install.yes"), button -> callback.accept(true)).width(150).build());
        noButton = buttons.addChild(Button.builder(Component.translatable("blendermine.install.no"), button -> callback.accept(false)).width(150).build());
    }

    public void choose(boolean yes) {
        callback.accept(yes);
    }

    @Override
    protected void setInitialFocus() {
        setInitialFocus(noButton); // Enter, pressed without reading, installs nothing
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.isEscape()) {
            callback.accept(false);
            return true;
        }
        return super.keyPressed(event);
    }
}
