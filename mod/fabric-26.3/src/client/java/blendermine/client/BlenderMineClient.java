package blendermine.client;

import com.mojang.blaze3d.platform.InputConstants;
import blendermine.BlenderMine;
import blendermine.client.bridge.BlockExport;
import blendermine.client.bridge.WorldFeed;
import blendermine.client.render.GameView;
import blendermine.client.render.Picture;
import blendermine.client.render.SceneRenderer;
import blendermine.client.render.WaterRenderer;
import blendermine.client.screen.BlenderScreen;
import blendermine.client.screen.FetchScreen;
import blendermine.client.screen.InstallScreen;
import blendermine.client.screen.SaveScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import blendermine.core.script.ScriptTrust;
import blendermine.core.solid.SolidWorld;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import blendermine.net.ScenePayload;
import blendermine.server.SceneCommands;
import blendermine.server.WorldScenes;
import blendermine.solid.Solids;
import blendermine.water.Waters;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/** Links {@link Studio} to Minecraft's client. */
public final class BlenderMineClient implements ClientModInitializer {
    private static final double OPEN_RANGE = 48;
    private static Studio studio;
    private static boolean leaving;
    private static Message pendingImport;

    /** Null until the first world. */
    public static Studio studio() {
        return studio;
    }

    @Override
    public void onInitializeClient() {
        ClientKeys.init();
        Cutscenes.register();
        blendermine.client.render.SceneRenderer.linkShaders();
        Solids.client = () -> studio;
        Waters.client = () -> studio;
        blendermine.client.render.ClientWrecks.link();
        ClientPlayNetworking.registerGlobalReceiver(ScenePayload.TYPE, (payload, context) -> {
            try {
                host().receive(payload.message());
            } catch (RuntimeException e) {
                BlenderMine.LOG.warn("Bad message from the server", e);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(BlenderMineClient::tick);
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            if (studio != null && mc.level != null && !mc.isPaused()) {
                studio.advance();
            }
        });
        if (System.getProperty("blendermine.test") != null) {
            try {
                Class.forName("blendermine.client.test.TestRunner").getMethod("start").invoke(null);
            } catch (ReflectiveOperationException e) {
                BlenderMine.LOG.warn("No test runner in this jar");
            }
        }
    }

    private static Studio host() {
        if (studio == null) {
            studio = new Studio(new MinecraftHost());
        }
        return studio;
    }

    /** The Blender that is installed here. */
    static blendermine.core.client.Installation installation() throws java.io.IOException {
        return blendermine.core.client.Installation.find(Minecraft.getInstance().gameDirectory.toPath());
    }

    public static Path logFile() {
        return Path.of("logs", "blendermine-blender.log");
    }

    private static void tick(Minecraft mc) {
        while (ClientKeys.RECORD.consumeClick()) {
            boolean control = InputConstants.isKeyDown(InputConstants.KEY_LCONTROL) || InputConstants.isKeyDown(InputConstants.KEY_RCONTROL);
            if (mc.level != null && mc.player != null && (control || mc.options.keyShift.isDown())) {
                if (control) {
                    mc.gui.setScreen(new blendermine.client.screen.MontageScreen());
                } else {
                    Montage.place(mc, false);
                }
                continue;
            }
            Recorder.toggle(mc, studio);
        }
        Recorder.tick(mc, studio);
        Replay.tick();
        Montage.tick(mc);
        WaterRenderer.INSTANCE.tick(mc);
        if (mc.level == null || mc.player == null || studio == null) {
            while (ClientKeys.OPEN.consumeClick() || ClientKeys.RENDER.consumeClick() || ClientKeys.TOOL.consumeClick()) {
                if (mc.player != null) {
                    tell(true, "no_server");
                }
            }
            return;
        }
        studio.tick(dimension(mc), mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.options.getEffectiveRenderDistance() * 16 + 64);
        blendermine.client.render.Portals.INSTANCE.tick(mc, studio);
        blendermine.client.render.Fills.tick();
        while (ClientKeys.OPEN.consumeClick()) {
            if (mc.options.keyShift.isDown()) {
                mc.gui.setScreen(new blendermine.client.screen.ScenesScreen());
            } else {
                open(mc);
            }
        }
        while (ClientKeys.RENDER.consumeClick()) {
            GameView.INSTANCE.toggle();
        }
        while (ClientKeys.TOOL.consumeClick()) {
            PlaceTool.INSTANCE.toggle(mc, studio);
        }
        PlaceTool.INSTANCE.tick(mc, studio);
        while (ClientKeys.PHOTO.consumeClick()) {
            PhotoMode.toggle(mc);
        }
        PhotoMode.tick(mc, studio);
        blendermine.client.render.SceneSounds.tick(mc);
        blendermine.client.render.Worn.sizes(mc);
        Cutscenes.tick(mc);
        Ropes.tick(mc);
        blendermine.client.render.SceneParticles.tick(mc);
        Picture.tick();
        if (studio.phase() == Studio.Phase.OFF) {
            WorldFeed.INSTANCE.stop();
        }
        WorldFeed.INSTANCE.tick(mc);
        GameView.INSTANCE.tick(mc);
        if (pendingImport != null && studio.ready()) {
            Message box = pendingImport;
            pendingImport = null;
            importBlocks(box, true);
        }
    }

    private static String dimension(Minecraft mc) {
        return mc.level.dimension().identifier().toString();
    }

    /** The nearest scene within reach, or null. */
    public static ClientScene nearest(Minecraft mc) {
        ClientScene nearest = null;
        double best = OPEN_RANGE;
        for (ClientScene scene : studio.scenes()) {
            double distance = scene.entry().distanceTo(mc.player.getX(), mc.player.getY(), mc.player.getZ());
            if (scene.entry().shownIn(dimension(mc)) && !scene.entry().generated() && distance < best) {
                best = distance;
                nearest = scene;
            }
        }
        return nearest;
    }

    /**
     * The scene that is in Blender, wherever the player has gone; otherwise the nearest, or the last one they worked on.
     * A new one only if there is none: the others are made on purpose, from the menu of Blender or with the command.
     */
    public static void open(Minecraft mc) {
        ClientScene scene = scene(mc);
        if (scene == null) {
            create(mc);
            return;
        }
        studio.open(scene.entry().id());
        double distance = scene.entry().distanceTo(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        if (!scene.entry().dimension().equals(dimension(mc))) {
            tell(false, "scene_elsewhere", scene.entry().name());
        } else if (distance > OPEN_RANGE) {
            tell(false, "scene_far", scene.entry().name(), Math.round(distance));
        }
    }

    private static ClientScene scene(Minecraft mc) {
        ClientScene scene = studio.held();
        if (scene == null) {
            scene = nearest(mc);
        }
        return scene != null ? scene : studio.last();
    }

    public static void create(Minecraft mc) {
        Vec3 at = SceneCommands.placement(mc.player);
        studio.create("", dimension(mc), at.x, at.y, at.z, 0);
    }

    /** A right click on an object that has a script. True if it was one, rather than on a block or a creature before it. */
    public static boolean click() {
        Minecraft mc = Minecraft.getInstance();
        if (studio == null || mc.player == null || mc.level == null || mc.player.isSpectator()) {
            return false;
        }
        if (Ropes.click(mc, studio)) {
            return true;
        }
        Vec3 from = mc.player.getEyePosition(), to = from.add(mc.player.getViewVector(1).scale(mc.player.blockInteractionRange()));
        if (mc.hitResult != null && mc.hitResult.getType() != HitResult.Type.MISS) {
            to = mc.hitResult.getLocation();
        }
        SolidWorld.Pick pick = Solids.pick(mc.level, from, to);
        if (pick == null) {
            return false;
        }
        studio.click(pick);
        mc.player.swing(InteractionHand.MAIN_HAND, mc.player.getMainHandItem().getAttackAnimation(), true);
        return true;
    }

    /** A left click on an object that breaks. True if it was one, rather than a block or a creature before it. */
    public static boolean hit() {
        Minecraft mc = Minecraft.getInstance();
        if (studio == null || mc.player == null || mc.level == null || mc.player.isSpectator()) {
            return false;
        }
        Vec3 from = mc.player.getEyePosition(), to = from.add(mc.player.getViewVector(1).scale(mc.player.blockInteractionRange()));
        if (mc.hitResult != null && mc.hitResult.getType() != HitResult.Type.MISS) {
            to = mc.hitResult.getLocation().add(mc.player.getViewVector(1).scale(0.01)); // a solid one stops the look itself
        }
        SolidWorld.Pick pick = studio.breakable(dimension(mc), new double[] {from.x, from.y, from.z}, new double[] {to.x, to.y, to.z}, mc.level.getGameTime() + 1);
        if (pick == null) {
            return false;
        }
        Vec3 at = from.lerp(to, pick.along());
        JsonObject json = Message.json("scene_hit");
        json.addProperty("id", pick.scene().placement().id());
        json.addProperty("object", pick.object());
        json.addProperty("x", at.x);
        json.addProperty("y", at.y);
        json.addProperty("z", at.z);
        if (ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
            ClientPlayNetworking.send(new ScenePayload(Message.of(json)));
        }
        mc.player.swing(InteractionHand.MAIN_HAND, mc.player.getMainHandItem().getAttackAnimation(), true);
        return true;
    }

    /** True if the player must first say what to do with changes that are not saved; they leave the world right after. */
    public static boolean askBeforeLeaving(Component message) {
        Minecraft mc = Minecraft.getInstance();
        if (studio == null || leaving || !studio.unsaved() || mc.gui.screen() instanceof SaveScreen) {
            return false;
        }
        Screen before = mc.gui.screen();
        mc.gui.setScreen(new SaveScreen(Studio.Question.QUIT, studio.current().entry().name(), answer -> {
            if (answer == Studio.Answer.CANCEL) {
                mc.gui.setScreen(before);
                return;
            }
            if (answer == Studio.Answer.DISCARD) {
                studio.decline();
            } else {
                studio.accept();
            }
            mc.disconnectFromWorld(message);
        }));
        return true;
    }

    /** Every frame, before anything is drawn. */
    /** After every frame, for the tests. */
    public static Runnable drawn;

    public static void frame() {
        Montage.frame();
        if (studio != null) {
            studio.update();
        }
    }

    public static void leaveWorld() {
        if (studio != null && Minecraft.getInstance().level != null) {
            leaving = true;
            GameView.INSTANCE.off();
            PlaceTool.INSTANCE.cancel(studio);
            WorldFeed.INSTANCE.stop();
            try {
                studio.leave();
            } finally {
                leaving = false;
                pendingImport = null;
                SceneRenderer.INSTANCE.clear();
                blendermine.client.render.Portals.INSTANCE.clear();
                blendermine.client.render.Fills.clear();
                WaterRenderer.INSTANCE.clear();
                blendermine.client.render.Ambiance.INSTANCE.clear();
                blendermine.client.render.Zones.clear();
                blendermine.client.render.ColorLights.INSTANCE.clear();
                blendermine.client.render.LampShadows.INSTANCE.clear();
                blendermine.client.render.ClientWrecks.INSTANCE.clear();
                blendermine.client.render.Debris.INSTANCE.clear();
                Replay.clear();
                blendermine.client.render.SceneItems.clear();
                blendermine.client.render.SceneSounds.clear();
                blendermine.client.render.Worn.clear();
                blendermine.client.render.ClientShots.clear();
                Montage.clear();
                blendermine.client.render.Cloths.clear();
                blendermine.client.render.Volumes.clear();
                Ropes.clear();
                PhotoMode.clear();
                SceneInfos.clear();
            }
        }
    }

    /** A word above the hotbar. */
    public static void overlay(String key, Object... args) {
        Minecraft mc = Minecraft.getInstance();
        Component text = Component.translatable("blendermine." + key, args);
        if (BlenderScreen.active() != null) {
            BlenderScreen.notice(text, false);
        } else if (mc.player != null) {
            mc.player.sendOverlayMessage(text);
        }
    }

    public static void tell(boolean warning, String key, Object... args) {
        Component text = Component.translatable("blendermine." + key, args);
        BlenderMine.LOG.info("{}", text.getString());
        BlenderScreen.notice(text, warning);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && BlenderScreen.active() == null) {
            mc.player.sendSystemMessage(text.copy().withStyle(warning ? ChatFormatting.GOLD : ChatFormatting.GRAY));
        }
    }

    private static void importBlocks(Message box, boolean alone) {
        BlockPos from = new BlockPos(box.integer("x0"), box.integer("y0"), box.integer("z0"));
        BlockPos to = new BlockPos(box.integer("x1"), box.integer("y1"), box.integer("z1"));
        if (BlockExport.volume(from, to) > BlockExport.MAX_BLOCKS) {
            tell(true, "import_too_big", BlockExport.MAX_BLOCKS);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!studio.ready()) {
            pendingImport = box; // into a new scene, whose origin is the corner of the box
            studio.create("", dimension(mc), from.getX(), from.getY(), from.getZ(), 0);
            return;
        }
        Message message = BlockExport.blocks(mc.level, studio.current().entry(), from, to, alone);
        if (message == null) {
            tell(true, "import_empty");
        } else if (studio.toBlender(message)) {
            studio.open(studio.current().entry().id());
        }
    }

    /** Blender asks for the world around, or for what the player sees of it. */
    private static void viewport(Message message) {
        switch (message.type()) {
            case "want_world" -> {
                GameView.INSTANCE.settings(Math.clamp(message.integer("scale"), 20, 100), message.flag("sky"));
                WorldFeed.INSTANCE.want(studio, Math.clamp(message.integer("radius"), 0, 16), message.flag("fresh"));
            }
            case "want_picture" -> Minecraft.getInstance().schedule(() -> Picture.take(message)); // not in the middle of a frame
            case "mc_ack" -> WorldFeed.INSTANCE.acknowledged();
            case "want_view" -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null && WorldFeed.INSTANCE.reach() > 0) {
                    Matrix4f rotation = new Matrix4f().rotation(mc.gameRenderer.mainCamera().rotation().conjugate(new Quaternionf()));
                    JsonObject json = Message.json("mc_view");
                    json.add("matrix", WorldFeed.rows(GameView.view(rotation, mc.player.getEyePosition())));
                    studio.post(Message.of(json));
                }
            }
            default -> GameView.INSTANCE.receive(message);
        }
    }

    private static final class MinecraftHost implements Studio.Host {
        private final Minecraft mc = Minecraft.getInstance();

        @Override
        public Path gameDirectory() {
            return mc.gameDirectory.toPath().toAbsolutePath().normalize();
        }

        @Override
        public void send(Message message) {
            SceneServer scenes = WorldScenes.get();
            if (leaving && mc.hasSingleplayerServer() && scenes != null) {
                // the connection closes now: straight to the world, which has not closed yet
                if (message.type().equals("scene_display")) {
                    scenes.saveDisplay(message.string("id"), message.string("linked"), message.flag("ahead"), message.bytes());
                    scenes.keepVersion(message.string("id"));
                }
            } else if (mc.getConnection() != null && ClientPlayNetworking.canSend(ScenePayload.TYPE)) {
                ClientPlayNetworking.send(new ScenePayload(message));
            }
        }

        @Override
        public void tell(boolean warning, String key, Object... args) {
            BlenderMineClient.tell(warning, key, args);
        }

        @Override
        public void ask(Studio.Question question, String scene, Consumer<Studio.Answer> answer) {
            Screen before = mc.gui.screen();
            mc.gui.setScreen(new SaveScreen(question, scene, choice -> {
                mc.gui.setScreen(null);
                if (choice == Studio.Answer.CANCEL && question == Studio.Question.SWITCH && before instanceof BlenderScreen) {
                    studio.reopen();
                }
                answer.accept(choice);
            }));
        }

        @Override
        public void askInstall(Path folder, long megabytes, Consumer<Boolean> answer) {
            mc.gui.setScreen(new InstallScreen(folder, megabytes, answered(answer)));
        }

        @Override
        public void askFetch(Path folder, Consumer<Boolean> answer) {
            mc.gui.setScreen(new FetchScreen(folder, false, answered(answer)));
        }

        /** What a yes and a no do to the rest of the game. */
        private Consumer<Boolean> answered(Consumer<Boolean> answer) {
            return yes -> {
                mc.gui.setScreen(null);
                if (!yes) {
                    if (GameView.INSTANCE.wanted()) {
                        GameView.INSTANCE.off();
                        overlay("render.minecraft"); // instead of the word that Blender is coming
                    }
                    PhotoMode.refused();
                    pendingImport = null;
                    if (mc.player != null) { // in the chat only: a notice would stay over the installation, after a change of mind
                        mc.player.sendSystemMessage(Component.translatable("blendermine.install.refused").withStyle(ChatFormatting.GRAY));
                    }
                }
                answer.accept(yes);
            };
        }

        @Override
        public void installed(Path folder) {
            BlenderMine.LOG.info("Blender is installed in {}", folder);
            BlenderScreen.notice(Component.translatable("blendermine.install.done", folder.toString()), false);
            if (mc.player != null) { // stays in the chat, with a link to the folder
                mc.player.sendSystemMessage(Component.translatable("blendermine.install.done", Component.literal(folder.toString())
                        .withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true).withClickEvent(new ClickEvent.OpenFile(folder)))));
            }
        }

        @Override
        public void newScene() {
            create(mc);
        }

        @Override
        public void showUi() {
            if (!(mc.gui.screen() instanceof BlenderScreen)) {
                mc.gui.setScreen(new BlenderScreen(studio));
            }
        }

        @Override
        public boolean ownsWorld() {
            return mc.hasSingleplayerServer();
        }

        @Override
        public void hideUi() {
            if (mc.gui.screen() instanceof BlenderScreen) {
                mc.gui.setScreen(null);
            }
        }

        @Override
        public int[] desktop() {
            return BlenderScreen.desktop();
        }

        @Override
        public void execute(Runnable task) {
            mc.execute(task);
        }

        @Override
        public void viewport(Message message) {
            BlenderMineClient.viewport(message);
        }

        @Override
        public void importBlocks(Message box) {
            BlenderMineClient.importBlocks(box, false);
        }

        @Override
        public void trustScripts(List<String> digests) {
            try {
                ScriptTrust.trust(digests);
            } catch (IOException e) {
                BlenderMine.LOG.warn("The scripts are not remembered", e);
            }
        }

        @Override
        public void log(String text, Throwable error) {
            BlenderMine.LOG.warn(text, error);
        }

        @Override
        public boolean extra(Message message) {
            return Extras.receive(studio, message);
        }
    }
}
