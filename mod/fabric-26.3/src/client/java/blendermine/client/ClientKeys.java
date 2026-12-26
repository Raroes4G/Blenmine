package blendermine.client;

import blendermine.BlenderMine;
import blendermine.Creations;
import blendermine.core.client.Installation;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;

/** F7 and F8 mean nothing to Blender. F9 does: it only counts in the game. */
public final class ClientKeys {
    /** Blenmine came inside a creation, and there is no Blender: its keys are not even in the options. */
    private static final boolean HIDDEN = Creations.alone() && !Installation.present(FabricLoader.getInstance().getGameDir());
    private static final KeyMapping.Category CATEGORY = HIDDEN ? KeyMapping.Category.MISC : new KeyMapping.Category(BlenderMine.id("main"));

    private static KeyMapping key(String name, int code) {
        KeyMapping key = new KeyMapping("key.blendermine." + name, HIDDEN ? InputConstants.UNKNOWN.getValue() : code, CATEGORY);
        return HIDDEN ? key : KeyMappingHelper.registerKeyMapping(key);
    }

    public static final KeyMapping OPEN = key("open", InputConstants.KEY_F8);
    public static final KeyMapping LAYOUT = key("layout", InputConstants.KEY_F7);

    public static final KeyMapping RENDER = key("render", InputConstants.KEY_F9);

    public static final KeyMapping TOOL = key("tool", InputConstants.KEY_F10);

    public static final KeyMapping RECORD = key("record", InputConstants.KEY_F4);

    public static final KeyMapping PHOTO = key("photo", InputConstants.KEY_F12);

    private ClientKeys() {}

    static void init() {}
}
