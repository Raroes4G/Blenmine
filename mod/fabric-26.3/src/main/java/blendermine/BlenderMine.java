package blendermine;

import blendermine.net.ScenePayload;
import blendermine.server.SceneCommands;
import blendermine.server.WorldScenes;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BlenderMine implements ModInitializer {
    public static final String ID = "blendermine";
    public static final Logger LOG = LoggerFactory.getLogger("Blenmine");

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(ID, path);
    }

    @Override
    public void onInitialize() {
        // Split over several packets when it is large: scenes are.
        PayloadTypeRegistry.clientboundPlay().registerLarge(ScenePayload.TYPE, ScenePayload.CODEC, ScenePayload.MAX_SIZE);
        PayloadTypeRegistry.serverboundPlay().registerLarge(ScenePayload.TYPE, ScenePayload.CODEC, ScenePayload.MAX_SIZE);
        Creations.register();
        WorldScenes.register();
        SceneCommands.register();
    }
}
