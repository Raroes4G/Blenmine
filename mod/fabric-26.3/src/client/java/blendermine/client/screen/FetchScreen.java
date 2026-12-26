package blendermine.client.screen;

import blendermine.core.client.Edition;
import blendermine.core.client.Installation;
import com.mojang.blaze3d.Blaze3D;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

/**
 * The jar for CurseForge has no Blender and downloads nothing: what it needs, why, where to get it and where to put it. The player does
 * the rest; the game goes on by itself once all is there. Escape is a no.
 */
public final class FetchScreen extends ConfirmScreen {
    private final Path folder;
    private final Consumer<Boolean> answer;
    private int ticks;

    /** @param missing the player said that it is there, and it is not */
    public FetchScreen(Path folder, boolean missing, Consumer<Boolean> answer) {
        super(answer::accept, Component.translatable("blendermine.fetch.title"), text(folder, missing));
        this.folder = folder;
        this.answer = answer;
    }

    private static Component text(Path folder, boolean missing) {
        Component steps = Component.translatable("blendermine.fetch.text", Component.literal(Edition.file()).withStyle(ChatFormatting.YELLOW), Edition.megabytes(),
                Component.literal(folder.toString()).withStyle(ChatFormatting.AQUA));
        return missing ? Component.empty().append(steps).append("\n\n").append(Component.translatable("blendermine.fetch.missing").withStyle(ChatFormatting.GOLD)) : steps;
    }

    @Override
    protected void addButtons(LinearLayout buttons) {
        LinearLayout rows = buttons.addChild(LinearLayout.vertical().spacing(4));
        LinearLayout above = rows.addChild(LinearLayout.horizontal().spacing(4)), below = rows.addChild(LinearLayout.horizontal().spacing(4));
        Button page = above.addChild(Button.builder(Component.translatable("blendermine.fetch.download"), button -> ConfirmLinkScreen.confirmLinkNow(this, URI.create(Edition.link()), true)).width(150).build());
        page.active = !Edition.link().isEmpty();
        above.addChild(Button.builder(Component.translatable("blendermine.fetch.folder"), button -> openFolder()).width(150).build());
        yesButton = below.addChild(Button.builder(Component.translatable("blendermine.fetch.there"), button -> look()).width(150).build());
        noButton = below.addChild(Button.builder(Component.translatable("blendermine.install.no"), button -> answer.accept(false)).width(150).build());
    }

    private void openFolder() {
        try {
            Files.createDirectories(folder);
            Blaze3D.openPath(folder);
        } catch (IOException e) {
            blendermine.BlenderMine.LOG.warn("The folder {} cannot be made", folder, e);
        }
    }

    /** Goes on if Blender is there now, else says that it is not. */
    public void look() {
        if (Installation.arrived(minecraft.gameDirectory.toPath())) {
            answer.accept(true);
        } else {
            minecraft.gui.setScreen(new FetchScreen(folder, true, answer));
        }
    }

    /** Every two seconds. */
    @Override
    public void tick() {
        super.tick();
        if (++ticks % 40 == 0 && Installation.arrived(minecraft.gameDirectory.toPath())) {
            answer.accept(true);
        }
    }

    @Override
    protected void setInitialFocus() {
        setInitialFocus(noButton);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.isEscape()) {
            answer.accept(false);
            return true;
        }
        return super.keyPressed(event);
    }
}
