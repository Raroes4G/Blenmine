package blendermine.client.mixin;

import blendermine.client.screen.BlenderScreen;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While Blender is open the keyboard is Blender's: no shortcut of Minecraft may take a key before it. */
@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void blendermine$key(long window, int action, KeyEvent event, CallbackInfo ci) {
        if (action == 1 && event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE && blendermine.client.Cutscenes.skip()) {
            ci.cancel();
            return;
        }
        BlenderScreen screen = BlenderScreen.active();
        if (screen != null && screen.key(event, action)) {
            ci.cancel();
        }
    }
}
