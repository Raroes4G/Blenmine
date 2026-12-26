package blendermine.client.mixin;

import blendermine.client.PlaceTool;
import blendermine.client.SharedScenes;
import blendermine.client.screen.BlenderScreen;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While Blender is open the mouse is Blender's, every event of it: painting and sculpting need them all. */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {
    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void blendermine$button(long window, MouseButtonInfo button, int action, CallbackInfo ci) {
        BlenderScreen screen = BlenderScreen.active();
        if (screen != null && screen.button(button.button(), action == 1)) {
            ci.cancel();
        }
    }

    @Inject(method = "onMove", at = @At("HEAD"), cancellable = true)
    private void blendermine$move(long window, double x, double y, double dx, double dy, CallbackInfo ci) {
        BlenderScreen screen = BlenderScreen.active();
        if (screen != null && screen.move(x, y, dx, dy)) {
            ci.cancel();
        }
    }

    /** A scene that someone shared, dropped on the game. */
    @Inject(method = "onDrop", at = @At("HEAD"), cancellable = true)
    private void blendermine$drop(long window, List<String> paths, CallbackInfo ci) {
        if (SharedScenes.drop(paths)) {
            ci.cancel();
        }
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void blendermine$scroll(long window, double x, double y, CallbackInfo ci) {
        BlenderScreen screen = BlenderScreen.active();
        if (screen != null ? screen.scroll(x, y) : Minecraft.getInstance().gui.screen() == null && PlaceTool.INSTANCE.scroll(y)) {
            ci.cancel();
        }
    }
}
