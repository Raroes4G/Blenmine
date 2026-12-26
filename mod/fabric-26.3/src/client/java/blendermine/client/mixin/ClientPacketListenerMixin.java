package blendermine.client.mixin;

import blendermine.client.render.Portals;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Who goes through a portal of Blender waits before no screen: the other side is there already. */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Shadow
    private LevelLoadTracker levelLoadTracker;

    @Shadow
    private void notifyPlayerLoaded() {
        throw new AssertionError();
    }

    @Unique
    private boolean blendermine$through;

    @Inject(method = "startWaitingForNewLevel", at = @At("HEAD"), cancellable = true)
    private void blendermine$noScreen(LocalPlayer player, ClientLevel level, LevelLoadingScreen.Reason reason, CallbackInfo ci) {
        if (Portals.INSTANCE.arrives(level.dimension().identifier().toString())) {
            levelLoadTracker = null;
            blendermine$through = true;
            ci.cancel();
        }
    }

    @Inject(method = "handleRespawn", at = @At("TAIL"))
    private void blendermine$loaded(ClientboundRespawnPacket packet, CallbackInfo ci) {
        if (blendermine$through) {
            notifyPlayerLoaded();
        }
    }

    /** Now it is known where they are. */
    @Inject(method = "handleMovePlayer", at = @At("TAIL"))
    private void blendermine$there(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        if (blendermine$through) {
            blendermine$through = false;
            Portals.INSTANCE.arrived(Minecraft.getInstance());
        }
    }
}
