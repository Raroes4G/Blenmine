package blendermine.client;

import blendermine.core.client.Studio;
import blendermine.core.link.Message;

/** What Blender asks of the game beyond scenes: textures, camera paths, recordings... */
final class Extras {
    private Extras() {}

    static boolean receive(Studio studio, Message message) {
        switch (message.type()) {
            case "flood_broken" -> blendermine.client.render.ClientWrecks.INSTANCE.receive(message);
            case "scene_looks" -> blendermine.client.render.Worn.looks(message.json.getAsJsonObject("items"));
            case "scene_tune" -> blendermine.client.screen.TuneScreen.open(message.string("id"));
            case "scene_shot", "scene_shot_end" -> blendermine.client.render.ClientShots.receive(message);
            case "scene_clip" -> blendermine.client.render.Worn.plays(message.string("entity"), message.string("clip"));
            case "mc_photo_state" -> PhotoMode.receive(studio, message);
            case "scene_hooks" -> Ropes.hooks(message);
            case "scene_package" -> SharedScenes.pack(message);
            case "scene_received" -> BlenderMineClient.tell(false, "share_received", message.string("name"));
            case "receive_ask" -> SharedScenes.receive(SharedScenes.folder().resolve(java.nio.file.Path.of(message.string("name")).getFileName()));
            case "mc_recording_get" -> Recorder.send(studio, message);
            case "cutscene_play" -> Cutscenes.play(studio, message.string("id"));
            case "mc_library_get" -> blendermine.client.bridge.Library.send(net.minecraft.client.Minecraft.getInstance(), message.integer("request"), studio::post);
            case "mc_rig_get" -> {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                net.minecraft.world.entity.Entity target = blendermine.client.bridge.Rigs.target(mc, message.string("which"));
                Message rig = target == null ? null : blendermine.client.bridge.Rigs.rig(mc, target, "import");
                if (rig == null) {
                    com.google.gson.JsonObject json = Message.json("mc_rig");
                    json.addProperty("purpose", "import");
                    json.addProperty("found", false);
                    rig = Message.of(json);
                }
                studio.post(rig);
            }
            case "script_buttons" -> {
                java.util.List<String> labels = new java.util.ArrayList<>();
                message.json.getAsJsonArray("labels").forEach(label -> labels.add(label.getAsString()));
                String scene = message.string("scene"), object = message.string("object");
                java.util.function.Consumer<String> chosen = label -> {
                    com.google.gson.JsonObject json = Message.json("scene_button");
                    json.addProperty("id", scene);
                    json.addProperty("object", object);
                    json.addProperty("label", label);
                    if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(blendermine.net.ScenePayload.TYPE)) {
                        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(new blendermine.net.ScenePayload(Message.of(json)));
                    }
                };
                java.util.List<String> shown = labels.subList(0, Math.min(labels.size(), 8));
                net.minecraft.client.Minecraft.getInstance().gui.setScreen(message.json.has("text")
                        ? new blendermine.client.screen.DialogueScreen(message.string("title"), message.string("text"), shown, chosen)
                        : new blendermine.client.screen.ButtonsScreen(message.string("title"), shown, chosen));
            }
            case "ground_get", "ground_place", "ground_edit" -> blendermine.client.bridge.GroundFeed.receive(studio, message);
            case "scene_ground_done" -> blendermine.client.bridge.GroundFeed.done(message);
            case "scene_water" -> blendermine.client.render.Fills.receive(message);
            case "portals", "portal_moved", "realm", "realm_chunk", "realm_entities" -> blendermine.client.render.Portals.INSTANCE.receive(message);
            default -> {
                return TexturePack.receive(studio, message);
            }
        }
        return true;
    }
}
