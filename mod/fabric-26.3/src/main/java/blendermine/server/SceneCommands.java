package blendermine.server;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import blendermine.core.client.Bundle;
import blendermine.core.client.Edition;
import blendermine.core.client.Installation;
import blendermine.core.client.Machine;
import blendermine.core.link.Message;
import blendermine.core.scene.Voxels;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import java.nio.file.Path;
import java.util.Collection;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** {@code /blendermine}: everything that is not done in Blender itself. */
public final class SceneCommands {
    private static final DynamicCommandExceptionType UNKNOWN =
            new DynamicCommandExceptionType(name -> Component.translatable("blendermine.command.unknown", name));

    public static final String COMMAND = "blenmine";

    private SceneCommands() {}

    private interface SceneAction {
        void run(CommandContext<CommandSourceStack> context, SceneServer scenes, SceneEntry scene) throws CommandSyntaxException;
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> {
            dispatcher.register(tree(COMMAND));
            dispatcher.register(tree("blendermine")); // its first name, in the command blocks and functions of older worlds
        });
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> tree(String command) {
        return literal(command)
                .requires(SceneCommands::allowed)
                .then(literal("new")
                        .executes(context -> create(context, ""))
                        .then(argument("name", StringArgumentType.greedyString()).executes(context -> create(context, StringArgumentType.getString(context, "name")))))
                .then(literal("list").executes(SceneCommands::list))
                .then(literal("open").then(scene((context, scenes, scene) -> scenes.edit(WorldScenes.peer(context.getSource().getPlayerOrException()), scene.id()))))
                .then(literal("here").then(scene((context, scenes, scene) -> {
                    Vec3 at = placement(context.getSource().getPlayerOrException());
                    scenes.update(scene.at(dimension(context), at.x, at.y, at.z, scene.yaw()));
                    done(context, "moved", scene.name());
                })))
                .then(literal("play").then(scene((context, scenes, scene) -> {
                    scenes.update(scene.playing(true));
                    done(context, "playing", scene.name());
                })))
                .then(literal("stop").then(scene((context, scenes, scene) -> {
                    scenes.update(scene.playing(false));
                    done(context, "stopped", scene.name());
                })))
                .then(literal("delete").then(scene((context, scenes, scene) -> {
                    scenes.delete(scene.id());
                    done(context, "deleted", scene.name(), scene.id());
                })))
                .then(literal("hide").then(scene((context, scenes, scene) -> {
                    scenes.update(scene.hidden(true));
                    done(context, "hidden", scene.name());
                })))
                .then(literal("show").then(scene((context, scenes, scene) -> {
                    scenes.update(scene.hidden(false));
                    done(context, "shown", scene.name());
                })))
                .then(literal("replace").then(sceneArgument()
                        .then(literal("entity").then(argument("entity", EntityArgument.entity()).executes(context -> run(context, (c, scenes, scene) -> {
                            Entity entity = EntityArgument.getEntity(c, "entity");
                            scenes.update(scene.wornBy(entity.getUUID().toString()));
                            done(c, "worn", entity.getName(), scene.name());
                        }))))
                        .then(literal("type").then(argument("type", IdentifierArgument.id())
                                .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.ENTITY_TYPE.keySet(), builder))
                                .executes(context -> run(context, (c, scenes, scene) -> {
                                    String type = IdentifierArgument.getId(c, "type").toString();
                                    if (!BuiltInRegistries.ENTITY_TYPE.containsKey(IdentifierArgument.getId(c, "type"))) {
                                        c.getSource().sendFailure(Component.translatable("blendermine.command.worn_unknown", type));
                                        return;
                                    }
                                    scenes.update(scene.wornBy(type));
                                    done(c, "worn", type, scene.name());
                                }))))
                        .then(literal("item").then(argument("item", IdentifierArgument.id())
                                .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.ITEM.keySet(), builder))
                                .executes(context -> run(context, (c, scenes, scene) -> {
                                    var item = IdentifierArgument.getId(c, "item");
                                    if (!BuiltInRegistries.ITEM.containsKey(item)) {
                                        c.getSource().sendFailure(Component.translatable("blendermine.command.worn_unknown", item.toString()));
                                        return;
                                    }
                                    scenes.update(scene.wornBy("item:" + item));
                                    done(c, "worn", item.toString(), scene.name());
                                }))))
                        .then(literal("nothing").executes(context -> run(context, (c, scenes, scene) -> {
                            scenes.update(scene.wornBy(""));
                            done(c, "worn_nothing", scene.name());
                        })))))
                .then(literal("look").then(sceneArgument().then(argument("entities", EntityArgument.entities())
                        .executes(context -> run(context, (c, scenes, scene) -> {
                            int count = 0;
                            for (Entity entity : EntityArgument.getEntities(c, "entities")) {
                                if (!(entity instanceof net.minecraft.world.entity.player.Player)) {
                                    SceneLooks.give(entity, scene.id());
                                    count++;
                                }
                            }
                            if (scene.wearer().isEmpty()) {
                                scenes.update(scene.wornBy(SceneLooks.WEARER));
                            }
                            done(c, "looks_given", scene.name(), count);
                        })))))
                .then(literal("unlook").then(argument("entities", EntityArgument.entities()).executes(context -> {
                    int count = 0;
                    for (Entity entity : EntityArgument.getEntities(context, "entities")) {
                        SceneLooks.give(entity, "");
                        count++;
                    }
                    int given = count;
                    context.getSource().sendSuccess(() -> Component.translatable("blendermine.command.looks_taken", given), false);
                    return count;
                })))
                .then(literal("creature").then(sceneArgument().then(argument("type", IdentifierArgument.id())
                        .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.ENTITY_TYPE.keySet(), builder))
                        .executes(context -> run(context, (c, scenes, scene) -> {
                            var type = BuiltInRegistries.ENTITY_TYPE.getOptional(IdentifierArgument.getId(c, "type")).orElse(null);
                            Entity entity = type == null ? null : type.create(c.getSource().getLevel(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                            if (entity == null || entity instanceof net.minecraft.world.entity.player.Player
                                    || !(entity instanceof net.minecraft.world.entity.LivingEntity)) {
                                c.getSource().sendFailure(Component.translatable("blendermine.command.worn_unknown", IdentifierArgument.getId(c, "type").toString()));
                                return;
                            }
                            var at = c.getSource().getPosition();
                            entity.snapTo(at.x, at.y, at.z, c.getSource().getRotation().y, 0);
                            if (entity instanceof net.minecraft.world.entity.Mob mob) {
                                mob.finalizeSpawn(c.getSource().getLevel(), c.getSource().getLevel().getCurrentDifficultyAt(mob.blockPosition()),
                                        net.minecraft.world.entity.EntitySpawnReason.COMMAND, null);
                                mob.setPersistenceRequired();
                            }
                            entity.setCustomName(Component.literal(scene.name()));
                            SceneLooks.give(entity, scene.id());
                            c.getSource().getLevel().addFreshEntityWithPassengers(entity);
                            if (scene.wearer().isEmpty()) {
                                scenes.update(scene.wornBy(SceneLooks.WEARER));
                            }
                            done(c, "creature_made", scene.name());
                        })))))
                .then(literal("rotate").then(sceneThen(argument("degrees", FloatArgumentType.floatArg(-360, 360)), (context, scenes, scene) -> {
                    float yaw = FloatArgumentType.getFloat(context, "degrees");
                    scenes.update(scene.at(scene.dimension(), scene.x(), scene.y(), scene.z(), yaw));
                    done(context, "rotated", scene.name(), yaw);
                })))
                .then(literal("scale").then(sceneThen(argument("factor", FloatArgumentType.floatArg(0.001F, 1000)), (context, scenes, scene) -> {
                    float factor = FloatArgumentType.getFloat(context, "factor");
                    scenes.update(scene.scaled(factor));
                    done(context, "scaled", scene.name(), factor);
                })))
                .then(literal("rename").then(sceneThen(argument("name", StringArgumentType.greedyString()), (context, scenes, scene) -> {
                    String name = StringArgumentType.getString(context, "name").strip();
                    if (!name.isEmpty()) {
                        scenes.update(scene.named(name.substring(0, Math.min(name.length(), SceneServer.MAX_NAME))));
                        done(context, "renamed", scene.name(), name);
                    }
                })))
                .then(literal("physics")
                        .then(literal("reset").then(scene((context, scenes, scene) -> {
                            Tanks.reset(scene.id());
                            if (scenes.physics().reset(scene.id()) | Wreckers.mend(context.getSource().getServer(), scene.id(), 0) > 0) {
                                done(context, "physics_reset", scene.name());
                            } else {
                                context.getSource().sendFailure(Component.translatable("blendermine.command.physics_none", scene.name()));
                            }
                        })))
                        .then(literal("break").then(scene((context, scenes, scene) -> smash(context, scenes, scene, ""))
                                .then(argument("object", StringArgumentType.greedyString()).suggests((context, builder) -> {
                                    SceneEntry scene = find(StringArgumentType.getString(context, "scene"));
                                    var model = scene == null ? null : WorldScenes.get().shown(scene.id());
                                    return SharedSuggestionProvider.suggest(model == null || model.physical() == null ? java.util.Set.<String>of()
                                            : model.physical().breakables().keySet(), builder);
                                }).executes(context -> run(context, (c, scenes, scene) -> smash(c, scenes, scene, StringArgumentType.getString(c, "object"))))))))
                .then(literal("blocks")
                        .then(literal("undo").executes(context -> undo(context, 1))
                                .then(argument("steps", IntegerArgumentType.integer(1, 20)).executes(context -> undo(context, IntegerArgumentType.getInteger(context, "steps")))))
                        .then(scene((context, scenes, scene) -> build(context, scenes, scene, ""))
                                .then(argument("block", IdentifierArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.BLOCK.keySet(), builder))
                                        .executes(context -> run(context, (c, scenes, scene) -> build(c, scenes, scene, IdentifierArgument.getId(c, "block").toString()))))))
                .then(literal("item")
                        .then(scene((context, scenes, scene) -> give(context, scene, 1))
                                .then(argument("count", IntegerArgumentType.integer(1, 64))
                                        .executes(context -> run(context, (c, scenes, scene) -> give(c, scene, IntegerArgumentType.getInteger(c, "count")))))))
                .then(literal("weapon").then(scene((context, scenes, scene) -> {
                    var model = scenes.shown(scene.id());
                    var weapon = model == null ? null : model.extra("weapon");
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    if (weapon == null) {
                        context.getSource().sendFailure(net.minecraft.network.chat.Component.translatableWithFallback("blendermine.weapon.none", "%s is not a weapon: tick Weapon or Tool in the Scene tab", scene.name()));
                        return;
                    }
                    var stack = Weapons.stack(scene, weapon);
                    if (!player.getInventory().add(stack)) {
                        player.spawnAtLocation((net.minecraft.server.level.ServerLevel) player.level(), stack);
                    }
                    done(context, "weapon", scene.name());
                })))
                .then(literal("tune").then(scene((context, scenes, scene) -> {
                    var model = scenes.shown(scene.id());
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    if (model == null || model.extra("tune") == null) {
                        context.getSource().sendFailure(net.minecraft.network.chat.Component.translatableWithFallback("blendermine.tune.none", "%s has nothing to set: tick Sliders in the Game, in the Modifiers tab of an object", scene.name()));
                        return;
                    }
                    var json = blendermine.core.link.Message.json("scene_tune");
                    json.addProperty("id", scene.id());
                    WorldScenes.peer(player).send(blendermine.core.link.Message.of(json));
                })))
                .then(literal("boss").then(scene((context, scenes, scene) -> {
                    var level = context.getSource().getServer().getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                            net.minecraft.resources.Identifier.parse(scene.dimension())));
                    if (level == null || Bosses.summon(level, scene) == null) {
                        context.getSource().sendFailure(net.minecraft.network.chat.Component.translatableWithFallback("blendermine.boss.none", "%s has no boss: tick Boss in the Scene tab", scene.name()));
                        return;
                    }
                    done(context, "boss", scene.name());
                })))
                .then(literal("duplicate").then(scene((context, scenes, scene) -> {
                    Vec3 at = placement(context.getSource().getPlayerOrException());
                    SceneEntry copy = scenes.copy(scene.id(), dimension(context), at.x, at.y, at.z, scene.yaw());
                    if (copy != null) {
                        SceneEntry named = copy.named((scene.name() + " (2)").substring(0, Math.min(scene.name().length() + 4, SceneServer.MAX_NAME)));
                        scenes.update(named);
                        done(context, "duplicated", scene.name(), named.name());
                    }
                })))
                .then(literal("grapple").executes(context -> {
                    ServerPlayer player = context.getSource().getPlayerOrException();
                    var stack = Holding.grapple();
                    if (!player.getInventory().add(stack)) {
                        player.spawnAtLocation((net.minecraft.server.level.ServerLevel) player.level(), stack);
                    }
                    done(context, "grapple");
                    return 1;
                }))
                .then(literal("cutscene")
                        .then(scene((context, scenes, scene) -> cutscene(context, scenes, scene, java.util.List.of(context.getSource().getPlayerOrException())))
                                .then(argument("targets", EntityArgument.players())
                                        .executes(context -> run(context, (c, scenes, scene) -> cutscene(c, scenes, scene, EntityArgument.getPlayers(c, "targets")))))))
                .then(literal("generate").then(scene((context, scenes, scene) -> {
                    int[] at = WorldGen.now(context.getSource().getLevel(), scenes, scene, BlockPos.containing(context.getSource().getPosition()));
                    if (at == null) {
                        context.getSource().sendFailure(Component.translatable("blendermine.command.generate_no", scene.name()));
                    } else {
                        done(context, "generated", scene.name(), at[0], at[1], at[2]);
                    }
                })))
                .then(literal("locate").then(scene((context, scenes, scene) -> {
                    int[] at = WorldGen.nearest(context.getSource().getLevel(), scenes, scene, BlockPos.containing(context.getSource().getPosition()));
                    if (at == null) {
                        context.getSource().sendFailure(Component.translatable("blendermine.command.locate_no", scene.name()));
                    } else {
                        done(context, at[3] == 1 ? "located" : "locate_next", scene.name(), at[0], at[1], at[2]);
                    }
                })))
                .then(literal("export")
                        .then(scene((context, scenes, scene) -> export(context, scenes, scene, ""))
                                .then(argument("block", IdentifierArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.BLOCK.keySet(), builder))
                                        .executes(context -> run(context, (c, scenes, scene) -> export(c, scenes, scene, IdentifierArgument.getId(c, "block").toString()))))))
                .then(literal("mod").then(scene((context, scenes, scene) -> exportMod(context.getSource(), scenes, scene))))
                .then(literal("library")
                        .then(literal("save").then(scene((context, scenes, scene) -> {
                            var server = context.getSource().getServer();
                            if (!scenes.toLibrary(scene.id(), name -> server.execute(() -> done(context, "library_saved", name)))) {
                                done(context, "library_unsaved", scene.name());
                            }
                        })))
                        .then(literal("list").executes(context -> {
                            done(context, "library_list", String.join(", ", SceneServer.inLibrary()));
                            return 1;
                        }))
                        .then(literal("place").then(argument("name", StringArgumentType.greedyString())
                                .suggests((context, builder) -> SharedSuggestionProvider.suggest(SceneServer.inLibrary(), builder))
                                .executes(context -> {
                                    String name = StringArgumentType.getString(context, "name");
                                    Vec3 at = placement(context.getSource().getPlayerOrException());
                                    if (WorldScenes.get().fromLibrary(name, dimension(context), at.x, at.y, at.z) == null) {
                                        throw UNKNOWN.create(name);
                                    }
                                    done(context, "library_placed", name);
                                    return 1;
                                }))))
                .then(literal("versions").then(scene(SceneCommands::versions)))
                .then(literal("restore").then(sceneThen(argument("version", StringArgumentType.word()).suggests((context, builder) -> {
                    SceneEntry scene = find(StringArgumentType.getString(context, "scene"));
                    return SharedSuggestionProvider.suggest(scene == null ? java.util.List.<String>of() : WorldScenes.get().versions(scene.id()), builder);
                }), SceneCommands::restore)))
                .then(literal("share").then(scene((context, scenes, scene) -> {
                    JsonObject json = Message.json("share_ask");
                    json.addProperty("id", scene.id());
                    WorldScenes.peer(context.getSource().getPlayerOrException()).send(Message.of(json));
                })))
                .then(literal("receive").then(argument("file", StringArgumentType.greedyString()).suggests((context, builder) -> {
                    ServerPlayer player = context.getSource().getPlayer();
                    return SharedSuggestionProvider.suggest(player != null && WorldScenes.peer(player).local() ? WorldScenes.shared() : java.util.List.<String>of(), builder);
                }).executes(context -> {
                    JsonObject json = Message.json("receive_ask");
                    json.addProperty("name", StringArgumentType.getString(context, "file"));
                    WorldScenes.peer(context.getSource().getPlayerOrException()).send(Message.of(json));
                    return 1;
                })))
                .then(literal("install").requires(SceneCommands::owns).executes(SceneCommands::install)
                        .then(literal("confirm").executes(SceneCommands::installNow)))
                .then(literal("light").requires(SceneCommands::owns).executes(SceneCommands::light)
                        .then(argument("choice", StringArgumentType.word()).suggests((context, builder) -> {
                            for (Machine.Choice one : Machine.Choice.values()) {
                                builder.suggest(one.name().toLowerCase(java.util.Locale.ROOT));
                            }
                            return builder.buildFuture();
                        }).executes(context -> {
                            try {
                                Machine.choose(Machine.Choice.valueOf(StringArgumentType.getString(context, "choice").toUpperCase(java.util.Locale.ROOT)));
                            } catch (IllegalArgumentException | java.io.IOException e) {
                                context.getSource().sendFailure(Component.translatable("blendermine.command.light_failed"));
                                return 0;
                            }
                            return light(context);
                        })))
                .then(literal("scripts").requires(SceneCommands::owns).then(literal("allow").then(scene((context, scenes, scene) -> {
                    if (scenes.scripts().allow(scene.id())) {
                        done(context, "scripts_allowed", scene.name());
                    } else {
                        done(context, "scripts_none", scene.name());
                    }
                }))))
                .then(literal("import").then(argument("from", BlockPosArgument.blockPos()).then(argument("to", BlockPosArgument.blockPos())
                        .executes(SceneCommands::importBlocks))));
    }

    /** Whether the images and the shadows are lighter on this computer, and why. */
    private static int light(CommandContext<CommandSourceStack> context) {
        done(context, Machine.light() ? "light_on" : "light_off", Machine.choice().name().toLowerCase(java.util.Locale.ROOT), Math.round(Machine.memory() / 1e9));
        return Machine.light() ? 1 : 0;
    }

    /** Where Blender is on the computer of the world, or where it would go: nothing is written. */
    private static int install(CommandContext<CommandSourceStack> context) {
        Path game = FabricLoader.getInstance().getGameDir().toAbsolutePath();
        Path place = Installation.place(game);
        if (place != null) {
            done(context, "installed", place.toString());
        } else if (Bundle.busy()) {
            done(context, "installing", Math.round(Bundle.progress() * 100));
        } else if (Bundle.available()) {
            context.getSource().sendSuccess(() -> Component.translatable("blendermine.command.install_ask", Bundle.megabytes(), Bundle.folder().toString()).append(" ")
                    .append(Component.translatable("blendermine.install.yes.link").withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
                            .withClickEvent(new ClickEvent.RunCommand("/blenmine install confirm")))), false);
        } else if (Edition.asks()) {
            Component page = Edition.page().isEmpty() ? Component.translatable("blendermine.fetch.page")
                    : Component.literal(Edition.page()).withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true).withClickEvent(new ClickEvent.OpenUrl(java.net.URI.create(Edition.page()))));
            context.getSource().sendSuccess(() -> Component.translatable("blendermine.command.fetch", Edition.file(), Edition.megabytes(), page, Installation.runtimes().toString()), false);
        } else {
            context.getSource().sendFailure(Component.translatable("blendermine.no_runtime"));
            return 0;
        }
        return 1;
    }

    private static int installNow(CommandContext<CommandSourceStack> context) {
        if (!Bundle.waits() || Installation.place(FabricLoader.getInstance().getGameDir().toAbsolutePath()) != null) {
            return install(context);
        }
        CommandSourceStack source = context.getSource();
        done(context, "install_started", Bundle.folder().toString());
        Bundle.unpack(() -> source.getServer().execute(() -> {
            if (Bundle.ready()) {
                source.sendSuccess(() -> Component.translatable("blendermine.command.installed", Bundle.folder().toString()), true);
            } else {
                blendermine.BlenderMine.LOG.warn("The Blender of the mod cannot be unpacked: {}", Bundle.failure());
                source.sendFailure(Component.translatable("blendermine.command.install_failed", Bundle.folder().toString(), Bundle.failure()));
            }
        }));
        return 1;
    }

    private static boolean allowed(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        return player != null ? WorldScenes.peer(player).canEdit() : source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    /** Scripts can do anything on the computer of the world: only its owner lets them in. */
    private static boolean owns(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        return player != null && WorldScenes.peer(player).local() || source.permissions().hasPermission(Permissions.COMMANDS_OWNER);
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> sceneArgument() {
        return argument("scene", StringArgumentType.string()).suggests((context, builder) -> SharedSuggestionProvider.suggest(
                scenes().stream().map(scene -> StringArgumentType.escapeIfRequired(scene.name())), builder));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> scene(SceneAction action) {
        return sceneArgument().executes(context -> run(context, action));
    }

    private static <T> RequiredArgumentBuilder<CommandSourceStack, String> sceneThen(RequiredArgumentBuilder<CommandSourceStack, T> argument, SceneAction action) {
        return sceneArgument().then(argument.executes(context -> run(context, action)));
    }

    private static int run(CommandContext<CommandSourceStack> context, SceneAction action) throws CommandSyntaxException {
        String name = StringArgumentType.getString(context, "scene");
        SceneEntry found = find(name);
        if (found == null) {
            throw UNKNOWN.create(name);
        }
        action.run(context, WorldScenes.get(), found);
        return 1;
    }

    private static SceneEntry find(String name) {
        SceneEntry found = null;
        for (SceneEntry scene : WorldScenes.get() == null ? java.util.List.<SceneEntry>of() : WorldScenes.get().scenes()) {
            if (scene.id().equals(name) || scene.name().equals(name) && (found == null || found.generated())) {
                found = scene;
            }
        }
        return found;
    }

    /** A click on one writes the command that goes back to it. */
    private static void versions(CommandContext<CommandSourceStack> context, SceneServer scenes, SceneEntry scene) {
        java.util.List<String> versions = scenes.versions(scene.id());
        if (versions.isEmpty()) {
            done(context, "versions_none", scene.name());
        }
        for (String version : versions) {
            String command = "/blenmine restore " + scene.id() + " " + version;
            context.getSource().sendSuccess(() -> Component.translatable("blendermine.command.version" + (version.endsWith("u") ? "_unsaved" : ""),
                    blendermine.core.client.Studio.versionDate(version)).withStyle(style -> style.withUnderlined(true)
                    .withClickEvent(new net.minecraft.network.chat.ClickEvent.SuggestCommand(command))), false);
        }
    }

    private static void restore(CommandContext<CommandSourceStack> context, SceneServer scenes, SceneEntry scene) {
        String version = StringArgumentType.getString(context, "version");
        ServerPlayer player = context.getSource().getPlayer();
        if (!scenes.versions(scene.id()).contains(version)) {
            context.getSource().sendFailure(Component.translatable("blendermine.unknown_version"));
        } else if (player != null && WorldScenes.hasMod(player)) { // their Blender may have something to save first
            JsonObject json = Message.json("restore_ask");
            json.addProperty("id", scene.id());
            json.addProperty("version", version);
            WorldScenes.peer(player).send(Message.of(json));
        } else if (!scenes.restore(null, scene.id(), version)) {
            context.getSource().sendFailure(Component.translatable("blendermine.already_edited"));
        }
    }

    /** Breaks an object of a scene, or all that can be. */
    private static void smash(CommandContext<CommandSourceStack> context, SceneServer scenes, SceneEntry scene, String object) {
        var model = scenes.shown(scene.id());
        int count = 0;
        for (String name : model == null || model.physical() == null ? java.util.Set.<String>of() : model.physical().breakables().keySet()) {
            count += (object.isEmpty() || object.equals(name)) && scenes.physics().smash(scene.id(), name, null) ? 1 : 0;
        }
        if (count == 0) {
            context.getSource().sendFailure(Component.translatable("blendermine.command.physics_none", scene.name()));
        } else {
            done(context, "physics_broken", scene.name(), count);
        }
    }

    private static Collection<SceneEntry> scenes() {
        SceneServer scenes = WorldScenes.get();
        return scenes == null ? java.util.List.of() : scenes.scenes().stream().filter(scene -> !scene.generated()).toList();
    }

    /** The scene as an item of survival, in the hand of who asks. */
    private static void give(CommandContext<CommandSourceStack> context, SceneEntry scene, int count) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        var stack = SurvivalItems.stack(scene, count);
        if (!player.getInventory().add(stack)) {
            player.spawnAtLocation((net.minecraft.server.level.ServerLevel) player.level(), stack);
        }
        done(context, "item_given", scene.name(), count);
    }

    private static void cutscene(CommandContext<CommandSourceStack> context, SceneServer scenes, SceneEntry scene, Collection<ServerPlayer> players) {
        var model = scenes.shown(scene.id());
        Message cutscene = model == null ? null : model.extra("cutscene");
        if (cutscene == null) {
            context.getSource().sendFailure(Component.translatable("blendermine.command.cutscene_none", scene.name()));
            return;
        }
        int count = 0;
        for (ServerPlayer player : players) {
            count += SceneCutscenes.play(player, scene, cutscene) ? 1 : 0;
        }
        done(context, "cutscene_played", scene.name(), count);
    }

    private static void done(CommandContext<CommandSourceStack> context, String key, Object... args) {
        context.getSource().sendSuccess(() -> Component.translatable("blendermine.command." + key, args), false);
    }

    private static String dimension(CommandContext<CommandSourceStack> context) {
        return context.getSource().getLevel().dimension().identifier().toString();
    }

    /** In front of the player, on the corner of a block: the grid of Blender and the one of Minecraft coincide. */
    public static Vec3 placement(Entity player) {
        Vec3 look = Vec3.directionFromRotation(0, player.getYRot());
        return new Vec3(Math.round(player.getX() + look.x * 5), Math.floor(player.getY() + 0.01), Math.round(player.getZ() + look.z * 5));
    }

    /** The saved meshes become blocks, where they are. */
    private static void build(CommandContext<CommandSourceStack> context, SceneServer scenes, SceneEntry scene, String block) {
        var source = context.getSource();
        var level = source.getLevel();
        scenes.model(scene.id(), model -> {
            String problem = "";
            java.util.List<Voxels.Voxel> voxels = java.util.List.of();
            try {
                voxels = model == null ? voxels : Voxels.of(model, scene);
            } catch (IllegalStateException e) {
                problem = "blocks_too_many";
            }
            var found = voxels;
            var dug = model == null ? java.util.List.<int[]>of() : Voxels.dug(model, scene);
            String key = problem.isEmpty() && found.isEmpty() && dug.isEmpty() ? "blocks_none" : problem;
            source.getServer().execute(() -> {
                if (!key.isEmpty()) {
                    source.sendFailure(Component.translatable("blendermine.command." + key, scene.name(), Voxels.MAX));
                    return;
                }
                try {
                    int count = WorldScenes.blocks().build(level, scene, found, dug, block);
                    SceneEntry now = scenes.get(scene.id());
                    if (now != null) {
                        scenes.update(now.hidden(true)); // the blocks take its place
                    }
                    done(context, "blocks_built", scene.name(), count);
                } catch (IllegalArgumentException e) {
                    source.sendFailure(Component.translatable("blendermine.command.blocks_unknown", e.getMessage()));
                } catch (java.io.IOException e) { // without a way back, nothing is replaced
                    source.sendFailure(Component.translatable("blendermine.command.blocks_unsafe", String.valueOf(e.getMessage())));
                }
            });
        });
    }

    /** Takes back the last conversions into blocks, the last one first. */
    private static int undo(CommandContext<CommandSourceStack> context, int steps) {
        int done = 0;
        for (; done < steps; done++) {
            try {
                Object[] undone = WorldScenes.blocks().undo(WorldScenes.get());
                if (undone == null) {
                    break;
                }
                done(context, "blocks_undone", undone[1], undone[0], WorldScenes.blocks().steps().size());
            } catch (java.io.IOException | RuntimeException e) {
                blendermine.BlenderMine.LOG.warn("A conversion cannot be taken back", e);
                context.getSource().sendFailure(Component.translatable("blendermine.command.undo_failed", String.valueOf(e.getMessage())));
                return done;
            }
        }
        if (done == 0) {
            context.getSource().sendFailure(Component.translatable("blendermine.command.undo_nothing"));
        }
        return done;
    }

    /** The meshes as a structure file, without touching the world. */
    private static void export(CommandContext<CommandSourceStack> context, SceneServer scenes, SceneEntry scene, String block) {
        var source = context.getSource();
        scenes.model(scene.id(), model -> {
            java.util.List<Voxels.Voxel> voxels;
            try {
                voxels = model == null ? java.util.List.of() : Voxels.of(model, scene);
            } catch (IllegalStateException e) {
                source.getServer().execute(() -> source.sendFailure(Component.translatable("blendermine.command.blocks_too_many", scene.name(), Voxels.MAX)));
                return;
            }
            var found = voxels;
            source.getServer().execute(() -> {
                try {
                    Object[] done = WorldScenes.blocks().export(scene.name(), found, block);
                    if ((int) done[1] == 0) {
                        source.sendFailure(Component.translatable("blendermine.command.blocks_none", scene.name()));
                    } else {
                        done(context, "exported", scene.name(), done[1], done[0]);
                    }
                } catch (IllegalArgumentException e) {
                    source.sendFailure(Component.translatable("blendermine.command.blocks_unknown", e.getMessage()));
                } catch (java.io.IOException e) {
                    source.sendFailure(Component.translatable("blendermine.command.export_failed", String.valueOf(e.getMessage())));
                }
            });
        });
    }

    /** The saved scene as a mod of its own, that needs neither Blender nor its project. */
    static void exportMod(CommandSourceStack source, SceneServer scenes, SceneEntry scene) {
        if (scene == null || !allowed(source)) {
            return;
        }
        if (Edition.bare()) {
            source.sendFailure(Component.translatable("blendermine.command.mod_not_here"));
            return;
        }
        source.sendSuccess(() -> Component.translatable("blendermine.command.mod_started", scene.name()), false);
        scenes.model(scene.id(), model -> {
            Component said;
            boolean done = false;
            try {
                if (model == null || model.empty()) {
                    said = Component.translatable("blendermine.command.mod_empty", scene.name());
                } else {
                    java.nio.file.Path file = ModExport.write(scenes.get(scene.id()), model);
                    said = Component.translatable("blendermine.command.mod_done", scene.name(), file.getFileName().toString(), file.getParent().toString())
                            .withStyle(style -> style.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenFile(file.getParent())));
                    done = true;
                    if (model.scripts() != null && !model.scripts().empty()) {
                        Component scripts = Component.translatable("blendermine.command.mod_scripts");
                        source.getServer().execute(() -> source.sendSuccess(() -> scripts, false));
                    }
                }
            } catch (java.io.IOException | RuntimeException e) {
                blendermine.BlenderMine.LOG.warn("The scene cannot become a mod", e);
                said = Component.translatable("blendermine.command.export_failed", String.valueOf(e.getMessage()));
            }
            Component text = said;
            boolean good = done;
            source.getServer().execute(() -> {
                if (good) {
                    source.sendSuccess(() -> text, false);
                } else {
                    source.sendFailure(text);
                }
            });
        });
    }

    private static int create(CommandContext<CommandSourceStack> context, String name) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Vec3 at = placement(player);
        SceneEntry scene = WorldScenes.get().create(name, dimension(context), at.x, at.y, at.z, 0);
        WorldScenes.get().edit(WorldScenes.peer(player), scene.id());
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> context) {
        if (scenes().isEmpty()) {
            done(context, "none");
        }
        for (SceneEntry scene : scenes()) {
            done(context, "entry", scene.name(), scene.id(), (int) scene.x(), (int) scene.y(), (int) scene.z(), scene.dimension());
        }
        return scenes().size();
    }

    /** The blocks are read by the client, which has their models. */
    private static int importBlocks(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        BlockPos from = BlockPosArgument.getLoadedBlockPos(context, "from"), to = BlockPosArgument.getLoadedBlockPos(context, "to");
        JsonObject json = Message.json("import");
        int[] box = {Math.min(from.getX(), to.getX()), Math.min(from.getY(), to.getY()), Math.min(from.getZ(), to.getZ()), Math.max(from.getX(), to.getX()),
                Math.max(from.getY(), to.getY()), Math.max(from.getZ(), to.getZ())};
        String[] names = {"x0", "y0", "z0", "x1", "y1", "z1"};
        for (int i = 0; i < 6; i++) {
            json.addProperty(names[i], box[i]);
        }
        WorldScenes.peer(player).send(Message.of(json));
        return 1;
    }
}
