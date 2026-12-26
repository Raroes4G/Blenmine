package blendermine.client.mixin;

import blendermine.client.BlenderMineClient;
import blendermine.client.PlaceTool;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Shadow
    public LocalPlayer player;
    @Shadow
    private int rightClickDelay;
    @Shadow
    protected int missTime;

    /** This click is one of a button that stays down. */
    @Unique private boolean blendermine$repeats;
    /** The last press was for an object of a scene. */
    @Unique private boolean blendermine$taken;

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void blendermine$tool(CallbackInfoReturnable<Boolean> ci) {
        if (PlaceTool.INSTANCE.leftClick()) {
            missTime = 10;
            ci.setReturnValue(true);
        } else if (BlenderMineClient.hit()) {
            ci.setReturnValue(false);
        }
    }

    /** The button is still down: the game clicks again every 4 ticks. */
    @Inject(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;startUseItem()V", ordinal = 1))
    private void blendermine$again(CallbackInfo ci) {
        blendermine$repeats = true;
    }

    /** Doors, vehicles: what their script says. Once per press: an elevator would come back down at once. */
    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void blendermine$click(CallbackInfo ci) {
        boolean again = blendermine$repeats;
        blendermine$repeats = false;
        if (!again) {
            blendermine$taken = PlaceTool.INSTANCE.rightClick() || !player.isHandsBusy() && BlenderMineClient.click();
        }
        if (blendermine$taken) {
            rightClickDelay = 4;
            ci.cancel();
        }
    }

    /** "Save and quit to title", or "Disconnect". */
    @Inject(method = "disconnectFromWorld", at = @At("HEAD"), cancellable = true)
    private void blendermine$ask(Component message, CallbackInfo ci) {
        if (BlenderMineClient.askBeforeLeaving(message)) {
            ci.cancel();
        }
    }

    /** Before the connection closes: the scene being edited is saved with the world. */
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
    private void blendermine$leave(Screen screen, boolean keepPacks, boolean stopSound, CallbackInfo ci) {
        BlenderMineClient.leaveWorld();
    }
}
