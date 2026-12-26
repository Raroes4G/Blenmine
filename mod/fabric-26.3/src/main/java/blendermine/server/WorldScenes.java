package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.world.SceneServer;
import blendermine.net.ScenePayload;
import blendermine.water.Wrecks;
import java.nio.file.Path;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.storage.LevelResource;

/** The scenes of the running world: links {@link SceneServer} to Minecraft's server. */
public final class WorldScenes {
    private static volatile SceneServer scenes;
    private static ScriptWorld scripts;
    private static net.minecraft.server.MinecraftServer world;
    private static SceneBlocks blocks;
    private static Nature nature;

    private WorldScenes() {}

    /** Null when no world runs here. */
    public static SceneServer get() {
        return scenes;
    }

    /** The game that runs here, or null. */
    static net.minecraft.server.MinecraftServer server() {
        return world;
    }

    static ScriptWorld scripted() {
        return scripts;
    }

    static Nature nature() {
        return nature;
    }

    static SceneBlocks blocks() {
        return blocks;
    }

    private record Player(ServerPlayer player) implements SceneServer.Peer {
        @Override
        public String id() {
            return player.getUUID().toString();
        }

        @Override
        public String name() {
            return player.getScoreboardName();
        }

        @Override
        public void send(Message message) {
            if (ServerPlayNetworking.canSend(player, ScenePayload.TYPE)) {
                ServerPlayNetworking.send(player, new ScenePayload(message));
            }
        }

        @Override
        public boolean canEdit() {
            return local() || player.isCreative() || player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        }

        @Override
        public boolean local() {
            return player.level().getServer().isSingleplayerOwner(player.nameAndId());
        }
    }

    public static SceneServer.Peer peer(ServerPlayer player) {
        return new Player(player);
    }

    static boolean hasMod(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, ScenePayload.TYPE);
    }

    /** The shared scenes of this computer, for who plays on it. */
    static java.util.List<String> shared() {
        Path folder = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("blendermine").resolve("shared");
        if (!java.nio.file.Files.isDirectory(folder)) {
            return java.util.List.of();
        }
        try (var files = java.nio.file.Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith(".blendermine")).sorted().toList();
        } catch (java.io.IOException e) {
            return java.util.List.of();
        }
    }

    public static void register() {
        SurvivalItems.register();
        Weapons.register();
        Bosses.register();
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            Path folder = server.getWorldPath(LevelResource.ROOT).resolve("blendermine").normalize();
            blocks = new SceneBlocks(server, folder);
            world = server;
            scripts = new ScriptWorld(server, blocks);
            nature = new Nature(server);
            scenes = new SceneServer(folder, scripts, nature, BlenderMine.LOG::warn);
            SceneServer mine = scenes;
            mine.creations(name -> {
                blendermine.Creations.Creation creation = blendermine.Creations.of(name);
                return creation == null ? new byte[0] : creation.display();
            });
            Wrecks.start(server, folder, message -> mine.broadcast(message));
            SurvivalItems.start(server, folder);
            SceneCutscenes.start(folder);
            Bosses.start(folder);
            Wreckers.start(folder);
            Tanks.start(folder);
            WorldGen.start(server, folder);
        });
        // before the entities: they move with what the scripts have just moved
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_GENERATE.register(WorldGen::fresh);
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            if (scenes != null && server.tickRateManager().runsNormally()) {
                scenes.tick(server.overworld().getGameTime());
                scenes.scripts().tick(server.overworld().getGameTime());
                Wreckers.tick(server, scenes); // first: it says how many blocks may break in this tick
                scenes.physics().tick(server.overworld().getGameTime());
                scripts.tickSeats(scenes);
                ScriptCargo.tick(scenes);
                SceneLooks.tick(scenes);
                SceneLooks.sizes(server);
                SceneSun.tick(server, scenes);
                SurvivalItems.tick(server, scenes);
                Weapons.tick(server, scenes);
                Bosses.tick(server, scenes);
                Shots.tick();
                SceneCutscenes.tick(server, scenes);
                Holding.tick(server);
                WaveBreaks.tick(server, scenes);
                Portals.tick(server, scenes);
                WorldGen.tick(server, scenes);
                Tanks.tick(server, scenes);
                Wrecks.tick();
                if (server.getTickCount() % 10 == 0) {
                    blocks.light(scenes);
                }
            }
        });
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (scripts != null) {
                scripts.loaded(entity);
            }
            SceneLooks.loaded(entity);
            Bosses.loaded(entity);
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            SceneLooks.unloaded(entity);
            Bosses.unloaded(entity);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            Wrecks.stop();
            Wreckers.store();
            Tanks.store();
            WorldGen.store();
            ScriptMore.release();
            ScriptCargo.release();
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            SceneLooks.clear();
            Holding.clear();
            Bosses.clear();
            Shots.clear();
            world = null;
            WaveBreaks.clear();
            Portals.clear();
            Wreckers.clear();
            Tanks.clear();
            WorldGen.clear();
            if (scenes != null) {
                scenes.close();
                scenes = null;
            }
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (scenes != null && ServerPlayNetworking.canSend(handler, ScenePayload.TYPE)) {
                scenes.join(peer(handler.player));
                peer(handler.player).send(SceneLooks.message());
                Wrecks.all().forEach(peer(handler.player)::send);
                Holding.tell();
                peer(handler.player).send(Portals.all());
                peer(handler.player).send(Tanks.all());
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            if (scenes != null) {
                scenes.leave(handler.player.getUUID().toString());
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(ScenePayload.TYPE, (payload, context) -> {
            if (scenes != null) {
                try {
                    if (payload.message().type().equals("scene_hit")) {
                        Nature.hit(context.player(), scenes, payload.message());
                    } else if (payload.message().type().equals("portal_pass")) {
                        Portals.passed(context.player(), payload.message());
                    } else if (payload.message().type().equals("scene_ground")) {
                        Grounds.receive(context.player(), scenes, payload.message());
                    } else if (payload.message().type().equals("realm_want")) {
                        Portals.wanted(context.player(), payload.message());
                    } else if (payload.message().type().equals("scene_hold")) {
                        Holding.receive(context.player(), payload.message());
                    } else if (payload.message().type().equals("scene_mod")) {
                        SceneCommands.exportMod(context.player().createCommandSourceStack(), scenes, scenes.get(payload.message().string("id")));
                    } else {
                        scenes.receive(peer(context.player()), payload.message());
                    }
                } catch (RuntimeException e) {
                    BlenderMine.LOG.warn("Bad message from {}", context.player().getScoreboardName(), e);
                }
            }
        });
    }
}
