package blendermine.client.screen;

import blendermine.core.client.Studio.Answer;
import blendermine.core.client.Studio.Question;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** The scene of Blender is not saved in the world: save it, leave it so, or go back. Escape goes back. */
public final class SaveScreen extends ConfirmScreen {
    private final Question question;
    private final Consumer<Answer> answer;

    public SaveScreen(Question question, String scene, Consumer<Answer> answer) {
        super(yes -> answer.accept(yes ? Answer.SAVE : Answer.DISCARD), Component.translatable("blendermine.ask.title", scene),
                Component.translatable("blendermine.ask." + question.name().toLowerCase(java.util.Locale.ROOT)));
        this.question = question;
        this.answer = answer;
    }

    @Override
    protected void addButtons(LinearLayout buttons) {
        String name = question == Question.QUIT ? "quit" : "save";
        yesButton = buttons.addChild(Button.builder(Component.translatable("blendermine.ask." + name + ".yes"), button -> callback.accept(true)).width(150).build());
        noButton = buttons.addChild(Button.builder(Component.translatable("blendermine.ask." + name + ".no"), button -> callback.accept(false)).width(150).build());
        buttons.addChild(Button.builder(CommonComponents.GUI_CANCEL, button -> answer.accept(Answer.CANCEL)).width(80).build());
    }

    public Question question() {
        return question;
    }

    public void choose(Answer choice) {
        answer.accept(choice);
    }

    /** Enter saves. */
    @Override
    protected void setInitialFocus() {
        setInitialFocus(yesButton);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.isEscape()) {
            answer.accept(Answer.CANCEL);
            return true;
        }
        return super.keyPressed(event);
    }
}
