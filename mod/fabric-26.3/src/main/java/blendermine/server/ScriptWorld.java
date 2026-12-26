package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.client.Bundle;
import blendermine.core.client.Edition;
import blendermine.core.client.Installation;
import blendermine.core.link.Message;
import blendermine.core.script.Motion;
import blendermine.core.script.SceneScripts;
import blendermine.core.script.ScriptServer;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** What the scripts of Blender objects see of Minecraft, and do in it. */
final class ScriptWorld implements ScriptServer.World {
    private static final String SEAT = "blendermine_seat";
    private static final double NEAR = 128;
    private static final int PRINTS = 5;

    /** An invisible entity that a player rides; the client puts the player where the object is. */
    private record Seat(Display.ItemDisplay entity, String scene, String object, int index) {}

    private final MinecraftServer server;
    private final SceneBlocks blocks;
    private final List<Seat> seats = new ArrayList<>();
    private int prints;
    private long printsSince;
    /** The players know that Blender has to be installed. */
    private boolean asked;

    ScriptWorld(MinecraftServer server, SceneBlocks blocks) {
        this.server = server;
        this.blocks = blocks;
    }

    @Override
    public List<String> python() throws IOException {
        Path game = FabricLoader.getInstance().getGameDir().toAbsolutePath();
        if (Bundle.busy()) {
            return List.of();
        }
        Path python = Installation.python(game);
        python = python == null ? blendermine.Creations.python() : python;
        if (python == null && Bundle.waits()) {
            if (!asked) { // nothing is installed without a yes
                asked = true;
                tell("scripts_need_install");
            }
            return List.of();
        }
        if (python == null) {
            List<String> system = blendermine.core.script.PocketPython.system();
            if (system != null) {
                List<String> command = new ArrayList<>(system);
                command.addAll(List.of("-I", "-X", "utf8", "-u", Installation.scriptRunner(game).toString()));
                return command;
            }
            if (Edition.asks()) { // the player installs it; the scripts wait
                if (!asked) {
                    asked = true;
                    tell("scripts_need_install");
                }
                return List.of();
            }
        }
        // -I: nothing from the folder it starts in, nor from the variables of the user
        return python == null ? null : List.of(python.toString(), "-I", "-X", "utf8", "-u", Installation.scriptRunner(game).toString());
    }

    private ServerLevel level(SceneEntry entry) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().identifier().toString().equals(entry.dimension())) {
                return level;
            }
        }
        return null;
    }

    private static Vec3 vec(double[] p) {
        return new Vec3(p[0], p[1], p[2]);
    }

    private static double[] numbers(JsonObject json, String name) {
        JsonArray array = json.getAsJsonArray(name);
        double[] out = new double[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsDouble();
            if (!Double.isFinite(out[i])) {
                throw new IllegalArgumentException("a place that is not a number");
            }
        }
        return out;
    }

    private static JsonArray array(double... values) {
        JsonArray array = new JsonArray();
        for (double value : values) {
            array.add(value);
        }
        return array;
    }

    /** Where the objects with a script are now. */
    private static List<Vec3> places(SceneEntry entry, Motion motion) {
        List<Vec3> places = new ArrayList<>();
        for (SceneScripts.Item item : motion.scripts().items()) {
            if (!item.script().isEmpty()) {
                places.add(vec(motion.middle(entry, item)));
            }
        }
        return places;
    }

    @Override
    public boolean awake(SceneEntry entry) {
        ServerLevel level = level(entry);
        SceneServer scenes = WorldScenes.get();
        Motion motion = scenes == null ? null : scenes.scripts().motion(entry.id());
        return level != null && motion != null && places(entry, motion).stream().anyMatch(place -> level.isPositionEntityTicking(BlockPos.containing(place)));
    }

    @Override
    public JsonObject situation(SceneEntry entry, Motion motion) {
        ServerLevel level = level(entry);
        List<Vec3> places = places(entry, motion);
        JsonArray players = new JsonArray();
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator() || places.stream().noneMatch(place -> place.distanceToSqr(player.position()) < NEAR * NEAR)) {
                continue;
            }
            JsonObject json = new JsonObject();
            json.addProperty("id", player.getUUID().toString());
            json.addProperty("name", player.getScoreboardName());
            json.add("at", array(player.getX(), player.getY(), player.getZ()));
            Input input = player.getLastClientInput();
            JsonArray keys = new JsonArray();
            for (boolean key : new boolean[] {input.forward(), input.backward(), input.left(), input.right(), input.jump(), input.shift(), input.sprint()}) {
                keys.add(key ? 1 : 0);
            }
            json.add("keys", keys);
            players.add(json);
        }
        JsonObject power = new JsonObject();
        for (SceneScripts.Item item : motion.scripts().items()) {
            int signal = item.script().isEmpty() ? 0 : signal(level, entry, item);
            if (signal > 0) {
                power.addProperty(item.name(), signal);
            }
        }
        JsonObject out = new JsonObject();
        out.add("players", players);
        out.add("power", power);
        out.add("riders", riders(entry.id()));
        out.addProperty("day", level.getDefaultClockTime() % 24000);
        out.addProperty("rain", level.isRaining());
        return out;
    }

    private JsonObject riders(String scene) {
        JsonObject riders = new JsonObject();
        seats.stream().filter(seat -> seat.scene.equals(scene)).sorted(Comparator.comparingInt(Seat::index)).forEach(seat -> {
            for (Entity rider : seat.entity.getPassengers()) {
                if (!riders.has(seat.object)) {
                    riders.add(seat.object, new JsonArray());
                }
                riders.getAsJsonArray(seat.object).add(rider.getUUID().toString());
            }
        });
        return riders;
    }

    /** The redstone around the place an object has in Blender, below it included. */
    private static int signal(ServerLevel level, SceneEntry entry, SceneScripts.Item item) {
        double[] b = item.bounds();
        double[] p = Motion.world(entry, new double[] {b[0], b[1], b[2]}), q = Motion.world(entry, new double[] {b[3], b[4], b[5]});
        int x = Mth(p[0], q[0]), z = Mth(p[2], q[2]), bottom = (int) Math.floor(Math.min(p[1], q[1]) + 0.01);
        int rx = reach(p[0], q[0]), rz = reach(p[2], q[2]), best = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = -rx; dx <= rx; dx++) {
            for (int dz = -rz; dz <= rz; dz++) {
                for (int y = bottom - 1; y <= bottom; y++) {
                    pos.set(x + dx, y, z + dz);
                    if (level.isLoaded(pos)) {
                        best = Math.max(best, level.getBestNeighborSignal(pos));
                    }
                }
            }
        }
        return best;
    }

    private static int Mth(double a, double b) {
        return (int) Math.floor((a + b) / 2);
    }

    private static int reach(double a, double b) {
        return Math.min(2, (int) (Math.abs(a - b) / 2 + 0.49));
    }

    // ---------------------------------------------------------------- what scripts ask

    private ServerPlayer player(JsonObject question) {
        ServerPlayer player = server.getPlayerList().getPlayer(UUID.fromString(question.get("player").getAsString()));
        if (player == null) {
            throw new IllegalArgumentException("this player is gone");
        }
        return player;
    }

    @Override
    public JsonElement answer(SceneEntry entry, Motion motion, JsonObject question) {
        ServerLevel level = level(entry);
        switch (question.get("q").getAsString()) {
            case "move" -> {
                return move(level, entry, motion, question);
            }
            case "block" -> {
                BlockPos pos = BlockPos.containing(vec(numbers(question, "at")));
                return new JsonPrimitive(level.isLoaded(pos) ? BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString() : "minecraft:air");
            }
            case "carry" -> {
                return new JsonPrimitive(ScriptCargo.carry(level, entry, motion, question.get("object").getAsString(), numbers(question, "matrix"),
                        question.get("above").getAsDouble()));
            }
            case "drop" -> {
                return new JsonPrimitive(ScriptCargo.drop(entry.id(), question.get("object").getAsString()));
            }
            case "power" -> {
                return new JsonPrimitive(level.getBestNeighborSignal(BlockPos.containing(vec(numbers(question, "at")))));
            }
            case "set_block" -> {
                BlockPos pos = BlockPos.containing(vec(numbers(question, "at")));
                try {
                    var state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, question.get("block").getAsString(), false).blockState();
                    if (level.isLoaded(pos) && level.getBlockState(pos) != state) {
                        level.setBlockAndUpdate(pos, state);
                    }
                } catch (CommandSyntaxException e) {
                    throw new IllegalArgumentException(e.getMessage());
                }
            }
            case "sound" -> {
                Vec3 at = vec(numbers(question, "at"));
                Identifier sound = Identifier.tryParse(question.get("sound").getAsString());
                if (sound == null) {
                    throw new IllegalArgumentException("not the name of a sound: " + question.get("sound").getAsString());
                }
                level.playSeededSound(null, at.x, at.y, at.z, Holder.direct(SoundEvent.createVariableRangeEvent(sound)), SoundSource.BLOCKS,
                        question.get("volume").getAsFloat(), question.get("pitch").getAsFloat(), level.getRandom().nextLong());
            }
            case "explode" -> {
                Vec3 at = vec(numbers(question, "at"));
                level.explode(null, at.x, at.y, at.z, Math.min(question.get("power").getAsFloat(), 20), Level.ExplosionInteraction.BLOCK);
            }
            case "command" -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withLevel(level)
                    .withPosition(new Vec3(entry.x(), entry.y(), entry.z())).withSuppressedOutput(), question.get("text").getAsString());
            case "message" -> {
                Component text = Component.literal(question.get("text").getAsString());
                if (question.get("chat").getAsBoolean()) {
                    player(question).sendSystemMessage(text);
                } else {
                    player(question).sendOverlayMessage(text);
                }
            }
            case "teleport" -> {
                Vec3 at = vec(numbers(question, "at"));
                player(question).teleportTo(at.x, at.y, at.z);
            }
            case "push" -> {
                ServerPlayer player = player(question);
                player.push(vec(numbers(question, "by")));
                player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(player));
            }
            case "dismount" -> {
                ServerPlayer player = player(question);
                if (player.getVehicle() != null && player.getVehicle().entityTags().contains(SEAT)) {
                    player.stopRiding();
                }
            }
            case "mount" -> {
                return new JsonPrimitive(mount(level, entry, motion, question.get("object").getAsString(), player(question)));
            }
            case "print" -> {
                long now = level.getGameTime() / 20;
                prints = now == printsSince ? prints + 1 : 0;
                printsSince = now;
                BlenderMine.LOG.info("[{}] {}", question.get("object").getAsString(), question.get("text").getAsString());
                if (prints < PRINTS) { // one that prints every tick must not fill the chat
                    tell("script_print", question.get("object").getAsString(), question.get("text").getAsString());
                }
            }
            default -> {
                JsonElement more = ScriptMore.answer(level, entry, question, this::player);
                if (more == null) {
                    throw new IllegalArgumentException("Minecraft does not know how to " + question.get("q").getAsString());
                }
                return more;
            }
        }
        return JsonNull.INSTANCE;
    }

    /** Over the blocks: climbs a step, falls, stops at a wall. Returns the movement, and whether it stands on something. */
    private static JsonElement move(ServerLevel level, SceneEntry entry, Motion motion, JsonObject question) {
        SceneScripts.Item item = motion.scripts().item(question.get("object").getAsString());
        double[] b = item.bounds(), m = numbers(question, "matrix");
        Vec3 by = vec(Motion.turnToWorld(entry, numbers(question, "by")));
        if (by.length() > 16) {
            throw new IllegalArgumentException("too fast: " + Math.round(by.length() * 20) + " blocks per second");
        }
        double x = (b[0] + b[3]) / 2, y = (b[1] + b[4]) / 2, z = (b[2] + b[5]) / 2;
        Vec3 middle = vec(Motion.world(entry, new double[] {m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7],
                m[8] * x + m[9] * y + m[10] * z + m[11]}));
        // the same whichever way it turns
        double side = Math.min(b[3] - b[0], b[4] - b[1]) / 2 * entry.scale(), height = Math.max(0.1, (b[5] - b[2]) * entry.scale());
        AABB box = new AABB(middle.x - side, middle.y - height / 2, middle.z - side, middle.x + side, middle.y + height / 2, middle.z + side);
        double lift = lift(level, box, height / 2 + 0.6);
        box = box.move(0, lift, 0);
        Vec3 moved = collide(level, by, box);
        boolean ground = by.y < 0 && moved.y > by.y + 1e-7;
        double step = question.get("step").getAsDouble();
        if (step > 0 && ground && (Math.abs(moved.x - by.x) > 1e-7 || Math.abs(moved.z - by.z) > 1e-7)) {
            Vec3 up = collide(level, new Vec3(0, step, 0), box);
            Vec3 across = collide(level, new Vec3(by.x, 0, by.z), box.move(up));
            if (across.horizontalDistanceSqr() > moved.horizontalDistanceSqr() + 1e-9) {
                Vec3 down = collide(level, new Vec3(0, -step - 0.1, 0), box.move(up).move(across));
                moved = up.add(across).add(down);
            }
        }
        JsonArray out = new JsonArray();
        out.add(array(Motion.turnToScene(entry, new double[] {moved.x, moved.y + lift, moved.z})));
        out.add(ground);
        return out;
    }

    private static Vec3 collide(ServerLevel level, Vec3 by, AABB box) {
        return Entity.collideBoundingBox(CollisionContext.empty(), by, box, level, List.of());
    }

    /** An object that is drawn partly in the ground stands on it. */
    private static double lift(ServerLevel level, AABB box, double most) {
        double up = 0;
        for (int i = 0; i < 4; i++) {
            AABB now = box.move(0, up, 0).deflate(1e-4);
            double top = now.minY;
            for (VoxelShape shape : level.getBlockCollisions(null, now)) {
                for (AABB part : shape.toAabbs()) {
                    if (part.intersects(now)) {
                        top = Math.max(top, part.maxY);
                    }
                }
            }
            if (top <= now.minY) {
                return up;
            }
            up = top - box.minY;
            if (up > most) {
                return 0; // in a wall, rather
            }
        }
        return 0;
    }

    // ---------------------------------------------------------------- seats

    private boolean mount(ServerLevel level, SceneEntry entry, Motion motion, String object, ServerPlayer player) {
        int places = motion.places(object);
        if (places == 0) {
            throw new IllegalArgumentException("only an object with a script can be ridden");
        }
        boolean[] taken = new boolean[places];
        for (Seat seat : seats) {
            if (seat.scene.equals(entry.id()) && seat.object.equals(object)) {
                if (seat.entity.hasPassenger(player)) {
                    return true;
                }
                taken[seat.index] = true;
            }
        }
        int free = 0;
        while (free < taken.length && taken[free]) {
            free++;
        }
        if (free == taken.length) {
            return false;
        }
        Display.ItemDisplay entity = new Display.ItemDisplay(EntityTypes.ITEM_DISPLAY, level);
        entity.addTag(SEAT);
        seats.add(new Seat(entity, entry.id(), object, free));
        tellSeats(entry.id(), motion);
        entity.setPos(vec(motion.seat(entry, entity.getId())));
        level.addFreshEntity(entity);
        return player.startRiding(entity, true, true);
    }

    /** A right click on a vehicle: one sits down in it. */
    @Override
    public void clicked(SceneEntry entry, Motion motion, String object, String player) {
        ServerPlayer who = server.getPlayerList().getPlayer(UUID.fromString(player));
        var physical = motion.physical();
        if (who == null || physical == null || !physical.rides().containsKey(physical.number(object)) || who.isPassenger() || who.isSpectator()
                || !entry.shownIn(who.level().dimension().identifier().toString())) {
            return;
        }
        if (mount(who.level(), entry, motion, object, who)) {
            who.sendOverlayMessage(Component.translatable("blendermine." + (physical.rides().get(physical.number(object)).settings().plane() ? "ride_plane" : "ride_car")));
        }
    }

    /** What the first who sits in it does. */
    void drive(String scene, String object, blendermine.core.physics.Vehicle.Driver into) {
        for (Seat seat : seats) {
            if (seat.index == 0 && seat.scene.equals(scene) && seat.object.equals(object) && !seat.entity.getPassengers().isEmpty()
                    && seat.entity.getPassengers().getFirst() instanceof ServerPlayer player) {
                Input input = player.getLastClientInput();
                into.there = true;
                into.ahead = (input.forward() ? 1 : 0) - (input.backward() ? 1 : 0);
                into.side = (input.right() ? 1 : 0) - (input.left() ? 1 : 0);
                into.brake = input.jump();
                into.boost = input.sprint();
                into.yaw = Math.toRadians(player.getYRot());
                into.pitch = Math.toRadians(player.getXRot());
                return;
            }
        }
    }

    private void tellSeats(String scene, Motion motion) {
        Map<Integer, Motion.Seat> now = new HashMap<>();
        JsonArray array = new JsonArray();
        for (Seat seat : seats) {
            if (seat.scene.equals(scene)) {
                now.put(seat.entity.getId(), new Motion.Seat(seat.object, seat.index));
                JsonArray item = new JsonArray();
                item.add(seat.entity.getId());
                item.add(seat.object);
                item.add(seat.index);
                array.add(item);
            }
        }
        if (motion != null) {
            motion.seats(now);
        }
        JsonObject json = Message.json("scene_seats");
        json.addProperty("id", scene);
        json.add("seats", array);
        WorldScenes.get().broadcast(Message.of(json));
    }

    /** The seats follow their objects; those that nobody uses go. */
    void tickSeats(SceneServer scenes) {
        for (Seat seat : List.copyOf(seats)) {
            SceneEntry entry = scenes.get(seat.scene);
            Motion motion = scenes.scripts().motion(seat.scene);
            double[] at = entry == null || motion == null ? null : motion.seat(entry, seat.entity.getId());
            if (seat.entity.getPassengers().isEmpty() || seat.entity.isRemoved() || at == null) {
                seats.remove(seat);
                seat.entity.discard();
                tellSeats(seat.scene, motion);
            } else {
                seat.entity.setPos(at[0], at[1], at[2]);
            }
        }
    }

    /** One that was saved with a player who left while riding. */
    void loaded(Entity entity) {
        ScriptCargo.loaded(entity);
        if (entity instanceof Display && entity.entityTags().contains(SEAT) && seats.stream().noneMatch(seat -> seat.entity == entity)) {
            entity.discard();
        }
    }

    @Override
    public void lamps(String scene, JsonArray lamps) {
        var read = SceneBlocks.read(lamps);
        server.execute(() -> blocks.lamps(scene, read));
    }

    @Override
    public void stopped(String scene) {
        ScriptCargo.stopped(scene);
        for (Seat seat : List.copyOf(seats)) {
            if (seat.scene.equals(scene)) {
                seats.remove(seat);
                seat.entity.ejectPassengers();
                seat.entity.discard();
            }
        }
    }

    @Override
    public void moved(String scene, JsonArray items, boolean full) {
        WorldScenes.get().broadcast(SceneServer.moved(scene, items, full));
    }

    @Override
    public void tell(String key, Object... arguments) {
        MutableComponent text = Component.translatable("blendermine." + key, arguments);
        BlenderMine.LOG.info("{}", text.getString());
        boolean print = key.equals("script_print");
        text.withStyle(print ? ChatFormatting.GRAY : ChatFormatting.GOLD);
        if (key.equals("scripts_blocked")) {
            text.append(" ").append(Component.translatable("blendermine.scripts_allow").withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
                    .withClickEvent(new ClickEvent.SuggestCommand("/blenmine scripts allow \"" + arguments[0] + "\""))));
        }
        if (key.equals("scripts_need_install")) {
            text.append(" ").append(Component.translatable("blendermine.install.link").withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
                    .withClickEvent(new ClickEvent.RunCommand("/blenmine install"))));
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (server.isSingleplayerOwner(player.nameAndId()) || player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
                player.sendSystemMessage(text);
            }
        }
    }
}
