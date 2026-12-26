package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;

import blendermine.client.bridge.WorldFeed;
import blendermine.client.render.GameView;
import blendermine.client.screen.BlenderScreen;
import blendermine.client.screen.SaveScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Collisions, the MC Viewport, the game rendered by Blender. With -PbmArgs="--python .../blender/tests/remote.py". */
final class WorldScenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    private WorldScenarios() {}

    /** Runs Python in Blender. */
    static void blender(String code) {
        JsonObject json = Message.json("exec");
        json.addProperty("code", code);
        client(() -> studio().post(Message.of(json)));
        sleep(700);
    }

    static void openBlender() {
        key(InputConstants.KEY_F8);
        check("Blender opens", until(90, () -> studio().ready() && scene().live()));
        sleep(2500);
        closeSplash();
    }

    static void closeBlender() {
        int before = get(() -> scene().entry().revision());
        back();
        check("back in the game", until(20, () -> mc.gui.screen() == null));
        check("saved", until(60, () -> studio().settled() && scene().entry().revision() > before));
        sleep(1000);
    }

    private static void question(Studio.Question question, String shot, Studio.Answer answer) {
        check("asks: " + question, until(10, () -> mc.gui.screen() instanceof SaveScreen screen && screen.question() == question));
        if (shot != null) {
            sleep(400);
            shot(shot);
        }
        answer(answer);
        sleep(600);
    }

    private static void cubeAt(double x) {
        blender("bpy.data.objects['Cube'].location.x = " + x);
    }

    private static double cube(ClientScene scene) {
        return get(() -> scene.model() == null ? -99 : (double) scene.model().instances().iterator().next().matrix()[3]);
    }

    static <T> T server(java.util.function.Function<net.minecraft.server.level.ServerLevel, T> task) throws Exception {
        var server = mc.getSingleplayerServer();
        return server.submit(() -> task.apply(server.overworld())).get();
    }

    private static Entity tagged(net.minecraft.server.level.ServerLevel level, String tag) {
        for (Entity entity : level.getAllEntities()) {
            if (entity.entityTags().contains(tag)) {
                return entity;
            }
        }
        return null;
    }

    private static Vec3 walkTo(String tag, Vec3 target) throws Exception {
        String path = server(level -> {
            var mob = (net.minecraft.world.entity.Mob) tagged(level, tag);
            var found = mob.getNavigation().createPath(BlockPos.containing(target), 0);
            if (found == null) {
                return "none";
            }
            StringBuilder out = new StringBuilder(found.canReach() ? "reaches" : "stops short");
            for (int i = 0; i < found.getNodeCount(); i++) {
                out.append(' ').append(found.getNode(i).asBlockPos().toShortString().replace(" ", ""));
            }
            return out.toString();
        });
        log(tag + " from " + server(level -> tagged(level, tag).position()) + " to " + target + ": " + path);
        check(tag + " finds a way", path.startsWith("reaches"));
        long end = System.currentTimeMillis() + 25000;
        Vec3 at = Vec3.ZERO;
        while (System.currentTimeMillis() < end) {
            at = server(level -> {
                var mob = (net.minecraft.world.entity.Mob) tagged(level, tag);
                if (mob.getNavigation().isDone()) {
                    mob.getNavigation().moveTo(target.x, target.y, target.z, 1.3);
                }
                return mob.position();
            });
            if (at.distanceTo(target) < 1.6 && Math.abs(at.y - target.y) < 0.6) {
                break;
            }
            sleep(100);
        }
        return at;
    }

    /** A real landscape: how long it takes, how fast it is, and leaving in the middle of it. */
    static void terrain() throws Exception {
        newWorld(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL);
        sleep(8000);
        command("spawnpoint @p");
        openBlender();
        shot("terrain_01");
        blender("area.ui_type = 'MC_VIEW_3D'");
        until(5, () -> WorldFeed.INSTANCE.reach() > 0);
        long start = System.currentTimeMillis();
        check("the world is in Blender", until(90, () -> WorldFeed.INSTANCE.complete()));
        log("world sent in " + (System.currentTimeMillis() - start) + " ms");
        blender("bpy.ops.blendermine.player_view()");
        blender("print('BM quads', sum(len(o.data.polygons) for o in bpy.data.collections['Minecraft World'].objects if o.type == 'MESH'))");
        sleep(4000);
        shot("terrain_02_viewport");
        blender("bpy.data.objects['Cube'].location.x = 1");
        back();
        check("saved", until(30, () -> studio().settled() && !studio().unsaved()));
        key(InputConstants.KEY_F9);
        check("Blender draws the game", until(90, () -> GameView.INSTANCE.active()));
        sleep(4000);
        shot("terrain_03_game");
        measure("landscape");
        command("execute as @p at @s run tp @s ~ ~30 ~ 45 35");
        sleep(5000);
        shot("terrain_04_above");
        // another place: the world follows
        command("execute as @p at @s run tp @s ~400 ~20 ~400");
        sleep(12000);
        shot("terrain_05_elsewhere");
        // where the numbers are large
        command("tp @p -29999900 120 16923180 45 35");
        check("far away too", until(60, () -> WorldFeed.INSTANCE.complete() && GameView.INSTANCE.active()));
        sleep(3000);
        shot("terrain_06_far_lands");
        key(InputConstants.KEY_F9);
        sleep(1500);
        shot("terrain_07_far_lands_minecraft");
        check("no false changes", !studio().unsaved());
        // leaves while Blender is busy with everything
        key(InputConstants.KEY_F8);
        until(20, () -> BlenderScreen.active() != null && studio().ready());
        blender("area.spaces.active.shading.type = 'RENDERED'\nbpy.data.objects['Cube'].location.x = 2");
        leaveWorld();
    }

    /** Arrows, looks and ways. */
    static void mobs() throws Exception {
        newWorld();
        turn(180, 10);
        openBlender();
        blender("""
                def box(name, location, size, angle=0):
                    import math
                    bpy.ops.mesh.primitive_cube_add(size=1, location=location, rotation=(math.radians(angle), 0, 0))
                    o = bpy.context.object
                    o.name, o.scale, o.blendermine_solid = name, size, True
                    return o
                bpy.data.objects.remove(bpy.data.objects['Cube'])
                box('Wall', (0.5, 0.15, 1.5), (9, 0.3, 3))
                box('Step', (12, 4, 0.5), (4, 4, 1))
                box('Deck', (-12, 10, 2.9), (5, 5, 0.2))
                import math
                # from the ground up to the deck: 3 high over 6
                box('Ramp', (-12, 4.55, 1.4), (3, math.hypot(6, 3), 0.2), math.degrees(math.atan2(3, 6)))
                """);
        closeBlender();
        double x = scene().entry().x(), y = scene().entry().y(), z = scene().entry().z();
        sleep(1000);
        shot("mobs_01_scene");
        command("gamerule mob_griefing false");
        // an arrow
        command(String.format(java.util.Locale.ROOT, "summon minecraft:arrow %.2f %.2f %.2f {Motion:[0.3,0.1,-2.0],Tags:[\"arrow\"]}", x, y + 1.5, z + 5));
        sleep(1500);
        Vec3 arrow = server(level -> tagged(level, "arrow").position());
        check("the arrow is in the wall: " + arrow.subtract(x, y, z), Math.abs(arrow.z - z) < 0.12);
        check("and stays there", server(level -> tagged(level, "arrow").getDeltaMovement().length() == 0));
        Entity seen = get(() -> {
            for (Entity entity : mc.level.entitiesForRendering()) {
                if (entity.getType().toShortString().equals("arrow")) {
                    return entity;
                }
            }
            return null;
        });
        check("for the player too", seen != null && Math.abs(seen.getZ() - z) < 0.12);
        // a snowball breaks
        command(String.format(java.util.Locale.ROOT, "summon minecraft:snowball %.2f %.2f %.2f {Motion:[0.0,0.1,-1.0],Tags:[\"snowball\"]}", x + 1, y + 1.5, z + 5));
        sleep(2000);
        check("the snowball broke " + server(level -> tagged(level, "snowball") == null ? "" : tagged(level, "snowball").position().subtract(x, y, z) + " " + tagged(level, "snowball").getDeltaMovement()),
                server(level -> tagged(level, "snowball") == null));
        // who sees whom
        command(String.format(java.util.Locale.ROOT, "summon minecraft:pig %.2f %.2f %.2f {NoAI:1b,Tags:[\"hidden\"]}", x + 0.5, y, z - 3));
        command(String.format(java.util.Locale.ROOT, "summon minecraft:pig %.2f %.2f %.2f {NoAI:1b,Tags:[\"visible\"]}", x + 0.5, y, z + 8));
        command(String.format(java.util.Locale.ROOT, "summon minecraft:pig %.2f %.2f %.2f {Tags:[\"walker\"]}", x + 0.5, y, z + 3));
        sleep(1000);
        server(level -> { // pigs do not look far: this one is cleverer
            var pig = (net.minecraft.world.entity.Mob) tagged(level, "walker");
            pig.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE).setBaseValue(48);
            pig.getNavigation().setMaxVisitedNodesMultiplier(4);
            return null;
        });
        check("no look through the wall", server(level -> !((net.minecraft.world.entity.LivingEntity) tagged(level, "walker")).hasLineOfSight(tagged(level, "hidden"))));
        check("a look beside it", server(level -> ((net.minecraft.world.entity.LivingEntity) tagged(level, "walker")).hasLineOfSight(tagged(level, "visible"))));
        // around the wall
        Vec3 behind = new Vec3(x + 0.5, y, z - 4.5);
        Vec3 end = walkTo("walker", behind);
        check("around the wall: " + end.subtract(x, y, z), end.distanceTo(behind) < 1.7);
        // up a step as high as a block
        Vec3 step = new Vec3(x + 12.5, y + 1, z - 4.5);
        end = walkTo("walker", step);
        check("on the step: " + end.subtract(x, y, z), end.distanceTo(step) < 1.7 && end.y > y + 0.9);
        // up the ramp to the deck
        Vec3 deck = new Vec3(x - 11.5, y + 3, z - 10.5);
        end = walkTo("walker", deck);
        check("on the deck: " + end.subtract(x, y, z), end.distanceTo(deck) < 1.7 && end.y > y + 2.9);
        teleport(x - 4, y + 6, z + 2, 160, 25);
        shot("mobs_02_deck");
        // under it
        Vec3 under = new Vec3(x - 11.5, y, z - 11.5);
        end = walkTo("walker", under);
        check("under the deck: " + end.subtract(x, y, z), end.distanceTo(under) < 1.7);
        // the wall leaves
        openBlender();
        blender("bpy.data.objects['Wall'].location.z = 20");
        closeBlender();
        sleep(2500);
        Vec3 fallen = server(level -> tagged(level, "arrow").position());
        check("the arrow fell: " + fallen.subtract(x, y, z), fallen.y < y + 0.5);
        leaveWorld();
    }

    /** One scene in Blender, the same in the world; nothing saved without the player. */
    static void save() throws Exception {
        newWorld();
        Vec3 home = at();
        openBlender();
        shot("save_01_bar");
        cubeAt(3);
        String id = scene().entry().id();
        key(InputConstants.KEY_F8);
        question(Studio.Question.CLOSE, "save_02_question", Studio.Answer.DISCARD);
        check("in the game", mc.gui.screen() == null);
        check("shown without being saved", scene().live() && cube(scene()) == 3 && scene().entry().revision() == 0 && studio().unsaved());
        shot("save_03_shown");
        // the bug: far from its origin, another scene was made
        teleport(home.x + 120, home.y, home.z, 0, 10);
        key(InputConstants.KEY_F8);
        check("same scene from afar", until(20, () -> BlenderScreen.active() != null && studio().ready()) && studio().scenes().size() == 1 && scene().entry().id().equals(id)
                && cube(scene()) == 3);
        sleep(600);
        shot("save_04_far");
        key(InputConstants.KEY_F8);
        question(Studio.Question.CLOSE, null, Studio.Answer.CANCEL);
        check("back in Blender", until(5, () -> BlenderScreen.active() != null));
        sleep(500);
        shot("save_05_cancelled");
        key(InputConstants.KEY_F8);
        check("asks again", until(5, () -> mc.gui.screen() instanceof SaveScreen));
        key(InputConstants.KEY_RETURN); // the button that has the focus
        check("saved with Enter", until(30, () -> mc.gui.screen() == null && scene().entry().revision() == 1 && !studio().unsaved()));
        sleep(1000);
        key(InputConstants.KEY_F8);
        until(20, () -> BlenderScreen.active() != null && studio().ready());
        sleep(1500);
        key(InputConstants.KEY_F8);
        sleep(500);
        check("nothing changed, no question", mc.gui.screen() == null);
        sleep(500);
        // Ctrl+S
        key(InputConstants.KEY_F8);
        until(20, () -> BlenderScreen.active() != null && studio().ready());
        sleep(500);
        cubeAt(4);
        check("unsaved", until(5, () -> studio().unsaved()));
        move(0.4, 0.5);
        press(InputConstants.KEY_LCONTROL, true);
        key(InputConstants.KEY_S);
        press(InputConstants.KEY_LCONTROL, false);
        check("Ctrl+S saves in the world", until(20, () -> !studio().unsaved() && scene().entry().revision() == 2));
        shot("save_06_ctrl_s");
        // another scene, from the menu
        cubeAt(5);
        blender("bpy.ops.blendermine.new_scene()");
        question(Studio.Question.SWITCH, "save_07_switch", Studio.Answer.DISCARD);
        check("another scene", until(60, () -> studio().ready() && scene().live() && !scene().entry().id().equals(id)) && studio().scenes().size() == 2);
        check("the first as it was saved", until(20, () -> !studio().scene(id).live() && cube(studio().scene(id)) == 4));
        String second = scene().entry().id();
        sleep(1000);
        blender("bpy.ops.blendermine.open_scene(scene='" + id + "')");
        question(Studio.Question.SWITCH, null, Studio.Answer.CANCEL);
        check("still the second", until(5, () -> BlenderScreen.active() != null && studio().ready()) && scene().entry().id().equals(second));
        cubeAt(7);
        // out of the world without saving
        key(InputConstants.KEY_F8);
        question(Studio.Question.CLOSE, null, Studio.Answer.DISCARD);
        client(() -> mc.gui.setScreen(new net.minecraft.client.gui.screens.PauseScreen(true)));
        client(() -> mc.disconnectFromWorld(net.minecraft.network.chat.Component.literal("test")));
        question(Studio.Question.QUIT, "save_08_quit", Studio.Answer.CANCEL);
        check("still here", mc.level != null && mc.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen);
        client(() -> mc.disconnectFromWorld(net.minecraft.network.chat.Component.literal("test")));
        question(Studio.Question.QUIT, null, Studio.Answer.DISCARD);
        check("left", until(30, () -> mc.level == null));
        sleep(2500);
        openWorld();
        check("only the saved scene", until(20, () -> studio().scenes().size() == 1 && studio().scene(id) != null && cube(studio().scene(id)) == 4));
        // Blender dies with changes
        openBlender();
        check("the saved file", scene().entry().id().equals(id) && cube(scene()) == 4);
        check("not unsaved", !studio().unsaved());
        cubeAt(6);
        client(() -> studio().post(Message.of(Message.json("autosave"))));
        sleep(1500);
        client(() -> studio().session().kill());
        check("the last save in the world", until(20, () -> studio().phase() == Studio.Phase.OFF && cube(studio().scene(id)) == 4));
        sleep(1000);
        key(InputConstants.KEY_F8);
        check("recovered", until(90, () -> studio().ready() && scene().live()) && cube(scene()) == 6 && until(5, () -> studio().unsaved()));
        sleep(2500);
        shot("save_09_recovered");
        back();
        check("saved", until(30, () -> !studio().unsaved() && scene().entry().revision() == 3));
        check("no recovery file any more", until(5, () -> !Files.exists(world().resolve("blendermine/scenes/" + id + "/scene.unsaved.blend"))));
        // the window closed with changes nobody was asked about: they are kept
        openBlender();
        cubeAt(8);
        leaveWorld();
        openWorld();
        check("kept", until(20, () -> studio().scene(id) != null && cube(studio().scene(id)) == 8));
        leaveWorld();
    }

    static void teleport(double x, double y, double z, float yaw, float pitch) {
        command(String.format(java.util.Locale.ROOT, "tp @p %.3f %.3f %.3f %.1f %.1f", x, y, z, yaw, pitch));
        sleep(700);
    }

    static Vec3 at() {
        return get(() -> mc.player.position());
    }

    static void walk(int milliseconds) {
        press(InputConstants.KEY_W, true);
        sleep(milliseconds);
        press(InputConstants.KEY_W, false);
        sleep(500);
    }

    /** Stand on it, do not walk through it. */
    static void solid() throws Exception {
        newWorld();
        openBlender();
        // the default cube is 2 wide around the origin: half of it is in the ground
        blender("bpy.data.objects['Cube'].location.z = 1");
        closeBlender();
        double x = scene().entry().x(), y = scene().entry().y(), z = scene().entry().z();
        command("gamemode survival @p");
        teleport(x, y + 4, z, 180, 0);
        check("not solid by default: " + at(), Math.abs(at().y - y) < 0.01);

        openBlender();
        blender("bpy.context.view_layer.objects.active = bpy.data.objects['Cube']\nbpy.ops.object.modifier_add(type='COLLISION')");
        check("solid in the model", until(5, () -> scene().model().instances().iterator().next().solid()));
        blender("area.spaces.active.region_3d.view_perspective = 'PERSP'\nwindow.screen.areas[0]\n"
                + "for a in window.screen.areas:\n    if a.type == 'PROPERTIES':\n        a.spaces.active.context = 'PHYSICS'");
        shot("solid_01_panel");
        closeBlender();

        teleport(x, y + 4, z, 180, 0);
        sleep(800);
        check("stands on the cube: " + at(), Math.abs(at().y - y - 2) < 0.01 && get(() -> mc.player.onGround()));
        shot("solid_02_on_top");
        sleep(5000);
        check("not thrown out for flying: " + at(), Math.abs(at().y - y - 2) < 0.01);
        press(InputConstants.KEY_SPACE, true);
        sleep(250);
        press(InputConstants.KEY_SPACE, false);
        check("jumps from it: " + at(), at().y > y + 2.3);
        sleep(900);
        press(InputConstants.KEY_LSHIFT, true);
        sleep(200);
        walk(2500);
        check("sneaking holds at the edge: " + at(), Math.abs(at().y - y - 2) < 0.01 && at().z < z - 1);
        press(InputConstants.KEY_LSHIFT, false);
        sleep(300);

        teleport(x, y, z + 4, 180, 0); // looks toward -z
        walk(2000);
        check("stopped by its side: " + at(), Math.abs(at().z - (z + 1.3)) < 0.01 && Math.abs(at().y - y) < 0.01);
        shot("solid_03_side");

        // a mob
        command(String.format(java.util.Locale.ROOT, "summon minecraft:pig %.2f %.2f %.2f {Tags:[\"t\"]}", x + 0.3, y + 4, z));
        java.util.concurrent.atomic.AtomicReference<String> pig = new java.util.concurrent.atomic.AtomicReference<>("none");
        boolean stands = until(3, () -> { // before it walks away
            for (Entity entity : mc.level.entitiesForRendering()) {
                if (entity.getType().toShortString().equals("pig")) {
                    pig.set(entity.position().subtract(x, y, z) + (entity.onGround() ? " on ground" : " in the air"));
                    return entity.onGround() && Math.abs(entity.getY() - y - 2) < 0.1;
                }
            }
            return false;
        });
        check("a pig stands on it: " + pig, stands);
        command("kill @e[type=pig]");

        // slopes: 30 degrees can be walked on, 60 cannot; an elevator
        openBlender();
        blender("""
                import math
                def box(name, location, size, angle):
                    bpy.ops.mesh.primitive_cube_add(size=1, location=location, rotation=(angle, 0, 0))
                    o = bpy.context.object
                    o.name, o.scale, o.blendermine_solid = name, size, True
                    return o
                # along Blender's y: -z in the game
                box('Slope', (6, 3 * math.cos(math.radians(30)), 1.5 - 0.1), (3, 6, 0.2), math.radians(30))
                box('Steep', (12, 3 * math.cos(math.radians(60)), 2.5 - 0.1), (3, 6, 0.2), math.radians(60))
                lift = box('Lift', (-6, 0, 0.5), (3, 3, 1), 0)
                lift.keyframe_insert('location', frame=1)
                lift.location = (-6, 12, 5.5)
                lift.keyframe_insert('location', frame=120)
                lift.location = (-6, 0, 0.5)
                lift.keyframe_insert('location', frame=240)
                bpy.context.scene.frame_end = 240
                """);
        closeBlender();
        check("baked", scene().model().animation() != null);
        teleport(x + 6, y, z + 2, 180, 0);
        press(InputConstants.KEY_W, true); // as far, not as long: a slow game went over the end
        until(6, () -> mc.player.getZ() < z - 3.5);
        press(InputConstants.KEY_W, false);
        sleep(300);
        Vec3 up = at();
        check("walks up 30 degrees: " + up, up.y > y + 1.5 && up.z < z - 2);
        shot("solid_04_slope");
        client(() -> mc.player.setYRot(0));
        press(InputConstants.KEY_W, true);
        int[] ground = new int[2];
        for (int i = 0; i < 12; i++) {
            sleep(50);
            ground[get(() -> mc.player.onGround()) ? 1 : 0]++;
        }
        press(InputConstants.KEY_W, false);
        check("walks down without hopping: on the ground " + ground[1] + " times of 12, " + at(), ground[1] >= 11 && at().y < up.y - 0.5);
        teleport(x + 12, y, z + 2, 180, 0);
        walk(2000);
        check("does not walk up 60 degrees: " + at(), at().y < y + 0.7 && at().z > z - 1);

        until(20, () -> liftFrame() < 8);
        teleport(x - 6, y + 2.5, z, 180, 0);
        double highest = 0, worst = 0;
        for (int i = 0; i < 50; i++) {
            sleep(150);
            Vec3 p = at();
            highest = Math.max(highest, p.y - y);
        }
        shot("solid_05_lift");
        check("taken up by the elevator: " + highest, highest > 4.5);
        check("and along with it: " + at(), at().y > y + 0.9);

        // without Blender, in another session of the world
        command("gamemode creative @p");
        String id = scene().entry().id();
        leaveWorld();
        openWorld();
        check("the scene is there", until(30, () -> studio().scene(id) != null && studio().scene(id).model() != null) && studio().phase() == Studio.Phase.OFF);
        command("gamemode survival @p");
        teleport(x, y + 4, z, 180, 0);
        sleep(800);
        check("still solid without Blender: " + at(), Math.abs(at().y - y - 2) < 0.01);
        leaveWorld();
    }

    private static float liftFrame() {
        var animation = scene().model().animation();
        return (float) (mc.level.getGameTime() / 20.0 * animation.fps % animation.frames);
    }

    /** Something to look at. */
    static void decorate() {
        command("execute as @p at @s run fill ~-6 ~ ~-9 ~-2 ~3 ~-6 minecraft:oak_planks hollow");
        command("execute as @p at @s run fill ~-5 ~1 ~-6 ~-3 ~2 ~-6 minecraft:glass");
        command("execute as @p at @s run setblock ~-4 ~1 ~-8 minecraft:glowstone");
        command("execute as @p at @s run fill ~3 ~-1 ~-9 ~8 ~-1 ~-5 minecraft:water");
        command("execute as @p at @s run setblock ~5 ~ ~-10 minecraft:oak_leaves");
        command("execute as @p at @s run setblock ~4 ~ ~-10 minecraft:poppy");
        command("execute as @p at @s run setblock ~3 ~ ~-10 minecraft:torch");
        sleep(1500);
    }

    private static String spaces() {
        return "sys.modules['blendermine_bridge.terrain']";
    }

    static void viewport() throws Exception {
        newWorld();
        decorate();
        command("execute as @p at @s run summon minecraft:pig ~2 ~ ~-6 {NoAI:1b}");
        command("execute as @p at @s run summon minecraft:pig ~-2 ~ ~-6 {NoAI:1b}");
        command("execute as @p at @s run summon minecraft:zombie ~ ~ ~-9 {NoAI:1b,PersistenceRequired:1b}");
        sleep(500);
        openBlender();
        blender("bpy.data.objects['Cube'].location.z = 1");
        shot("viewport_01_before");
        back();
        until(20, () -> !studio().unsaved() && scene().entry().revision() > 0);
        client(() -> BlenderScreen.layout(BlenderScreen.Layout.SPLIT));
        key(InputConstants.KEY_F8);
        until(20, () -> BlenderScreen.active() != null && studio().ready());
        sleep(2000);
        check("saved before", !studio().unsaved());
        blender("area.ui_type = 'MC_VIEW_3D'\nprint('BM ui_type', area.ui_type, area.type)");
        check("Blender asks for the world", until(5, () -> WorldFeed.INSTANCE.reach() > 0));
        long start = System.currentTimeMillis();
        check("the world is in Blender", until(60, () -> WorldFeed.INSTANCE.complete()));
        log("world sent in " + (System.currentTimeMillis() - start) + " ms");
        sleep(3000);
        shot("viewport_02_world");
        blender("r = area.spaces.active.region_3d\nkept = (r.view_location.copy(), r.view_distance, r.view_rotation.copy())\n"
                + "r.view_location = bpy.data.objects['Minecraft Creature Player'].matrix_world @ bpy.data.objects['Minecraft Creature Player'].data.vertices[0].co\n"
                + "r.view_distance = 9\nbpy.app.driver_namespace['kept'] = kept");
        sleep(1500);
        shot("viewport_02b_creatures");
        blender("r = area.spaces.active.region_3d\nr.view_location, r.view_distance, r.view_rotation = bpy.app.driver_namespace.pop('kept')");
        java.nio.file.Path creatures = java.nio.file.Path.of(System.getenv("TEMP"), "bm_creatures.txt");
        java.nio.file.Files.deleteIfExists(creatures);
        blender("""
                import os
                obj = bpy.data.objects.get('Minecraft Creature Mobs')
                with open(os.path.join(os.environ['TEMP'], 'bm_creatures.txt'), 'w') as f:
                    f.write('%d' % (len(obj.data.polygons) if obj and len(bpy.data.objects['Minecraft Creature Player'].data.polygons) > 20 else -1))
                """);
        check("mobs and the player are in the MC Viewport", until(10, () -> {
            try {
                return Integer.parseInt(java.nio.file.Files.readString(creatures).trim()) >= 24;
            } catch (Exception e) {
                return false;
            }
        }));
        check("the scene did not change", !studio().unsaved() && scene().model().instances().size() == 1);
        blender("bpy.ops.blendermine.player_view()");
        sleep(2500);
        shot("viewport_03_player");
        blender("bpy.context.view_layer.objects.active = bpy.data.objects['Cube']\nbpy.ops.transform.translate(value=(2, 0, 0))\nbpy.ops.ed.undo_push(message='m')");
        command("execute as @p at @s run fill ~-1 ~ ~-7 ~1 ~2 ~-7 minecraft:gold_block");
        sleep(2500);
        shot("viewport_04_changed");
        blender("bpy.ops.ed.undo()");
        sleep(2000);
        shot("viewport_05_undone");
        blender("print('BM undo', len(bpy.data.collections['Minecraft World'].objects), bpy.data.objects['Cube'].location)");
        blender("area.ui_type = 'VIEW_3D'");
        sleep(1500);
        shot("viewport_06_plain");
        blender("area.ui_type = 'MC_VIEW_3D'\narea.spaces.active.shading.type = 'RENDERED'");
        sleep(4000);
        shot("viewport_07_rendered");
        // a split screen: one of each kind
        blender("with bpy.context.temp_override(window=window, area=area):\n    bpy.ops.screen.area_split(direction='VERTICAL', factor=0.5)\narea.ui_type = 'VIEW_3D'");
        sleep(2500);
        shot("viewport_08_both");
        check("the world is not in the undo", studio().unsaved());
        client(() -> BlenderScreen.layout(BlenderScreen.Layout.FULL));
        closeBlender();
        long size = java.nio.file.Files.size(world().resolve("blendermine/scenes").resolve(scene().entry().id()).resolve("scene.blend"));
        log("scene.blend " + size);
        blender("""
                import os, shutil
                copy = os.path.join(bpy.app.tempdir, 'copy.blend')
                shutil.copy(bpy.data.filepath, copy)
                with bpy.data.libraries.load(copy) as (data, _):
                    print('BM saved', list(data.collections), len(data.objects), list(data.materials), list(data.images))
                print('BM after save', len(bpy.data.collections['Minecraft World'].objects), [w.screen.name for w in bpy.data.window_managers[0].windows])
                """);
        leaveWorld();
    }

    static void turn(float yaw, float pitch) {
        client(() -> {
            mc.player.setYRot(yaw);
            mc.player.setXRot(pitch);
        });
    }

    private static void measure(String what) {
        for (String way : new String[] {"turning", "walking"}) {
            sleep(1500);
            int images = GameView.INSTANCE.images;
            double ages = GameView.INSTANCE.ages;
            long start = System.currentTimeMillis();
            for (int i = 0; i < 90; i++) {
                if (way.equals("turning")) {
                    turn(180 + (float) Math.sin(i / 10.0) * 30, 8);
                } else if (i % 45 == 0) {
                    press(InputConstants.KEY_W, i == 0);
                    press(InputConstants.KEY_S, i != 0);
                }
                sleep(33);
                if (i == 22) {
                    shot("tune_" + way + "_" + what.replaceAll("[^a-z0-9]", ""));
                }
            }
            press(InputConstants.KEY_S, false);
            images = GameView.INSTANCE.images - images;
            log(String.format("%s, %s: %.1f images of Blender per second, %.0f ms old, fps %d", what, way, images * 1000.0 / (System.currentTimeMillis() - start),
                    (GameView.INSTANCE.ages - ages) / images * 1000, mc.getFps()));
        }
    }

    /** What makes a landscape slow, and whether it looks right. */
    static void tuneTerrain() throws Exception {
        newWorld(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL);
        sleep(6000);
        turn(180, 20);
        sleep(500);
        shot("tune_look_0_minecraft");
        openBlender();
        closeBlender();
        key(InputConstants.KEY_F9);
        check("Blender draws the game", until(90, () -> GameView.INSTANCE.active()));
        until(90, () -> WorldFeed.INSTANCE.complete());
        blender("""
                objects = [o for o in bpy.data.collections['Minecraft World'].objects if o.type == 'MESH']
                counts = [0] * 4
                for o in objects:
                    for k in range(4):
                        counts[k] += int(sum(1 for p in o.data.polygons if p.material_index == k))
                print('BM quads', len(objects), counts)
                """);
        sleep(6000);
        shot("tune_look_0_blender");
        measure("as it is");
        // what to try next: "== name", then Python
        java.nio.file.Path changes = mc.gameDirectory.toPath().resolve("tune.txt");
        for (String change : java.nio.file.Files.exists(changes) ? java.nio.file.Files.readString(changes).split("(?m)^== ") : new String[0]) {
            if (!change.isBlank()) {
                String name = change.lines().findFirst().orElseThrow().strip();
                String code = change.substring(change.indexOf('\n') + 1);
                for (String line : code.lines().filter(l -> l.startsWith("/")).toList()) {
                    command(line.substring(1));
                }
                blender(String.join("\n", code.lines().filter(l -> !l.startsWith("/")).toList()) + "\n0");
                sleep(code.startsWith("/") ? 12000 : 2500);
                shot("tune_look_" + name.replace(' ', '_') + "_blender");
                if (code.startsWith("/")) {
                    key(InputConstants.KEY_F9);
                    sleep(1500);
                    shot("tune_look_" + name.replace(' ', '_') + "_minecraft");
                    key(InputConstants.KEY_F9);
                    sleep(1500);
                } else {
                    measure(name);
                }
            }
        }
        leaveWorld();
    }

    /** How fast, and where the sky is. */
    static void tune() throws Exception {
        newWorld();
        decorate();
        turn(180, 8);
        openBlender();
        closeBlender();
        key(InputConstants.KEY_F9);
        check("Blender draws the game", until(90, () -> GameView.INSTANCE.active()));
        measure("as it is");
        blender("window.scene.blendermine_scale = 100");
        measure("100 %");
        blender("window.scene.blendermine_scale = 60\nwindow.scene.eevee.use_shadows = False");
        measure("no shadows");
        blender("window.scene.render.engine = 'CYCLES'");
        measure("cycles");
        leaveWorld();
    }

    /** The world by Minecraft, the objects by Blender; and a render of Blender that shows the world. */
    static void mcRenderer() throws Exception {
        newWorld();
        decorate();
        turn(180, 8);
        openBlender();
        blender("bpy.data.objects['Cube'].location = (0, 3, 1)\n"
                + "m = bpy.data.materials.new('Gold')\nn = m.node_tree.nodes['Principled BSDF']\nn.inputs['Metallic'].default_value = 1\n"
                + "n.inputs['Roughness'].default_value = 0.15\nn.inputs['Base Color'].default_value = (1, .6, .2, 1)\nbpy.data.objects['Cube'].data.materials.clear()\n"
                + "bpy.data.objects['Cube'].data.materials.append(m)\n"
                + "bpy.ops.mesh.primitive_monkey_add(location=(3, 3, 1.2))\nbpy.ops.object.shade_smooth()\nbpy.context.object.data.materials.append(m)\n"
                + "bpy.ops.mesh.primitive_uv_sphere_add(location=(-3, 3, 1.2))\nbpy.ops.object.shade_smooth()\np = bpy.data.materials.new('Plastic')\n"
                + "p.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (.8, .05, .05, 1)\n"
                + "p.node_tree.nodes['Principled BSDF'].inputs['Roughness'].default_value = 0.3\nbpy.context.object.data.materials.append(p)\n"
                + "window.scene.render.engine = 'BLENDERMINE_MC'\nprint('BM ENGINE', window.scene.render.engine)");
        shot("mcr_00_blender");
        closeBlender();
        turn(180, 8);
        command("execute as @p at @s run summon minecraft:cow ~-1.5 ~ ~-5 {NoAI:1b}");
        sleep(1000);
        shot("mcr_01_without");
        key(InputConstants.KEY_F9);
        check("the objects are Blender's", until(90, () -> GameView.INSTANCE.overlaid() != null));
        log("engine " + GameView.INSTANCE.engine());
        check("the world is Minecraft's", get(() -> !GameView.INSTANCE.active()));
        sleep(7000);
        shot("mcr_02_objects");
        for (int i = 0; i < 20; i++) {
            turn(180 + i, 8);
            sleep(33);
        }
        shot("mcr_03_turning");
        turn(180, 8);
        key(InputConstants.KEY_F9);
        sleep(500);
        check("off", get(() -> GameView.INSTANCE.overlaid() == null && !GameView.INSTANCE.wanted()));

        openBlender();
        blender("""
                import math, os
                scene = window.scene
                cube = bpy.data.objects['Cube']
                cube.keyframe_insert('location', frame=1)
                cube.location.z = 4
                cube.keyframe_insert('location', frame=10)
                scene.frame_set(1)
                camera = scene.camera
                camera.location = (8, -8, 5)
                camera.rotation_euler = (math.radians(70), 0, math.radians(40))
                scene.render.resolution_x, scene.render.resolution_y = 960, 540
                scene.view_settings.view_transform = 'Standard'
                scene.frame_end = 10
                scene.render.image_settings.file_format = 'PNG'
                for frame in (1, 10):
                    scene.frame_set(frame)
                    scene.render.filepath = os.path.join(os.environ.get('TEMP', '.'), 'bm_render_%d.png' % frame)
                    bpy.ops.render.render(write_still=True)
                    print('BM RENDER', frame, os.path.getsize(scene.render.filepath), flush=True)
                """);
        sleep(9000);
        java.nio.file.Path one = java.nio.file.Path.of(System.getenv("TEMP"), "bm_render_1.png"), ten = java.nio.file.Path.of(System.getenv("TEMP"), "bm_render_10.png");
        check("the renders are there", Files.exists(one) && Files.exists(ten) && Files.size(one) > 50000 && !java.util.Arrays.equals(Files.readAllBytes(one), Files.readAllBytes(ten)));
        shot("mcr_04_blender_after");
        blender("area.ui_type = 'VIEW_3D'\narea.spaces.active.shading.type = 'RENDERED'");
        sleep(2500);
        shot("mcr_04b_viewport");
        blender("area.spaces.active.region_3d.view_rotation.rotate(__import__('mathutils').Euler((0, 0, 1)))\nbpy.data.objects['Cube'].location.x = 1");
        sleep(2000);
        shot("mcr_04c_viewport_moved");
        closeBlender();
        shot("mcr_05_world_after");
        leaveWorld();
    }

    /** With F9, a player who does not move sees the world too: right after F9, and after another engine was chosen. */
    static void still() throws Exception {
        newWorld();
        decorate();
        turn(180, 8);
        openBlender();
        blender("bpy.data.objects['Cube'].location = (0, 3, 1)");
        closeBlender();
        turn(180, 8);
        sleep(1000);
        key(InputConstants.KEY_F9);
        check("Blender draws the game", until(90, () -> GameView.INSTANCE.active()));
        looksAtGrass("eevee");
        key(InputConstants.KEY_F9);
        sleep(1500);
        key(InputConstants.KEY_F9);
        check("again", until(90, () -> GameView.INSTANCE.active()));
        looksAtGrass("again");
        for (String engine : new String[] {"BLENDER_WORKBENCH", "CYCLES", "BLENDER_EEVEE"}) {
            blender("window.scene.render.engine = '" + engine + "'");
            looksAtGrass(engine.toLowerCase(java.util.Locale.ROOT));
            if (engine.equals("CYCLES")) { // F9 with Cycles from the start
                key(InputConstants.KEY_F9);
                sleep(1500);
                key(InputConstants.KEY_F9);
                check("Cycles draws the game", until(90, () -> GameView.INSTANCE.active()));
                double[] c = WaterScenarios.color(0.5, 0.75);
                check(String.format(java.util.Locale.ROOT, "its first image is not empty: %.0f %.0f %.0f", c[0], c[1], c[2]), c[1] > c[2] * 1.3);
            }
        }
        leaveWorld();
    }

    /** How bright one row of the picture is, to the right, where only the ground and the sky are; of a window 820 high. */
    private static double row(double y) {
        java.util.concurrent.CompletableFuture<Double> found = new java.util.concurrent.CompletableFuture<>();
        client(() -> net.minecraft.client.Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                double sum = 0;
                for (int i = 0; i < 40; i++) {
                    int argb = image.getPixel((int) (image.getWidth() * 0.85) + i, (int) (image.getHeight() * y / 820));
                    sum += (argb >> 16 & 255) + (argb >> 8 & 255) + (argb & 255);
                }
                found.complete(sum / 120);
            }
        }));
        return found.join();
    }

    private static void looksAtGrass(String name) {
        String where = "import mathutils\nn = sys.modules['blendermine_bridge.native']\nw = n.game_window()\ng = sys.modules['blendermine_bridge.game']\n"
                + "s = w.screen.areas[0].spaces.active if w else None\n"
                + "answer = 'none' if not w else ' '.join('%.2f' % v for row in s.region_3d.view_matrix for v in row) + ' lens %.1f %s world %s light %s n %s' % (s.lens, s.shading.type, s.shading.use_scene_world, s.shading.studio_light[-20:], g.state.number)";
        double[] first = null, soon = null;
        for (int i = 1; i <= 8; i++) {
            sleep(1000);
            double[] c = WaterScenarios.color(0.5, 0.75);
            log(String.format(java.util.Locale.ROOT, "%s after %d s: %.0f %.0f %.0f", name, i, c[0], c[1], c[2]));
            soon = soon == null ? c : soon;
            if (i == 6 && name.equals("cycles")) { // the creatures of the game made it start again for ever
                String text = FeatureScenarios.ask("n = sys.modules['blendermine_bridge.native']\nanswer = n.engine_text(n.game_window().screen.areas[0].spaces.active.region_3d)", 5);
                java.util.regex.Matcher sample = java.util.regex.Pattern.compile("Sample (\\d+)").matcher(text);
                check("Cycles goes on: " + text, text.contains("Done") || sample.find() && Integer.parseInt(sample.group(1)) > 4); // it stopped at 4, on any computer
            }
            if (i == 3) {
                shot("still_" + name);
                FeatureScenarios.ask(where, 5);
            }
            first = c;
        }
        if (name.equals("eevee") || name.equals("again")) {
            // the end of the world goes into the fog, not into the dark (with Sodium)
            double darkest = 255;
            for (int i = 0; i < 30; i++) {
                darkest = Math.min(darkest, row(325 + i));
            }
            check(name + ": no dark line at the horizon, " + Math.round(darkest), darkest > 45);
            check(name + ": never an empty image", soon[1] > soon[2] * 1.3);
        }
        turn(195, 8);
        sleep(700);
        turn(180, 8);
        sleep(name.equals("cycles") ? 8000 : 3000);
        double[] c = WaterScenarios.color(0.5, 0.75);
        shot("still_" + name + "_moved");
        FeatureScenarios.ask(where, 5);
        log(String.format(java.util.Locale.ROOT, "%s after a look aside: %.0f %.0f %.0f", name, c[0], c[1], c[2]));
        double off = Math.abs(c[0] - first[0]) + Math.abs(c[1] - first[1]) + Math.abs(c[2] - first[2]);
        check(name + ": the same without moving, " + Math.round(off), off < (name.equals("cycles") ? 70 : 40) && (name.contains("workbench") || c[1] > c[2] * 1.3 && first[1] > first[2] * 1.3));
    }

    static void game() throws Exception {
        newWorld();
        decorate();
        turn(180, 8);
        openBlender();
        blender("bpy.data.objects['Cube'].location = (0, 3, 1)\nbpy.data.objects['Cube'].blendermine_solid = True\n"
                + "m = bpy.data.materials.new('Gold')\nm.metallic = 1\nn = m.node_tree.nodes['Principled BSDF']\nn.inputs['Metallic'].default_value = 1\n"
                + "n.inputs['Roughness'].default_value = 0.15\nn.inputs['Base Color'].default_value = (1, .6, .2, 1)\nbpy.data.objects['Cube'].data.materials.clear()\n"
                + "bpy.data.objects['Cube'].data.materials.append(m)");
        closeBlender();
        turn(180, 8);
        Vec3 home = at();
        command("summon minecraft:cow ~ ~ ~-6");
        command("execute as @p at @s run summon minecraft:cow ~-1.5 ~ ~-5 {NoAI:1b}");
        sleep(1000);
        shot("game_01_minecraft");
        long start = System.currentTimeMillis();
        key(InputConstants.KEY_F9);
        check("Blender draws the game", until(90, () -> GameView.INSTANCE.active()));
        log("after " + (System.currentTimeMillis() - start) + " ms, " + GameView.INSTANCE.engine());
        sleep(2500);
        shot("game_02_eevee");
        int images = GameView.INSTANCE.images;
        start = System.currentTimeMillis();
        for (int i = 0; i < 60; i++) {
            int step = i;
            turn(180 + (float) Math.sin(step / 10.0) * 30, 8);
            sleep(33);
            if (i == 30) {
                shot("game_03_turning");
            }
        }
        log(String.format("images of Blender per second: %.1f, fps %d", (GameView.INSTANCE.images - images) * 1000.0 / (System.currentTimeMillis() - start), mc.getFps()));
        check("new images", GameView.INSTANCE.images > images + 5);
        turn(180, 8);
        press(InputConstants.KEY_W, true);
        sleep(600);
        shot("game_04_walking");
        press(InputConstants.KEY_W, false);
        sleep(1500);
        teleport(home.x, home.y, home.z, 180, 8);
        command("time set 12700");
        sleep(2500);
        turn(90, 5);
        sleep(2500);
        shot("game_05_sunset");
        command("time set 18000");
        turn(180, 8);
        sleep(3500);
        shot("game_06_night");
        command("time set noon");
        sleep(2500);
        blender("window.scene.render.engine = 'CYCLES'");
        sleep(500);
        turn(181, 8);
        sleep(12000);
        shot("game_07_cycles");
        check("Cycles", GameView.INSTANCE.engine().contains("Cycles"));
        blender("window.scene.render.engine = 'BLENDER_WORKBENCH'");
        turn(180, 8);
        sleep(2500);
        shot("game_08_workbench");
        blender("window.scene.render.engine = 'BLENDER_EEVEE'");
        sleep(1500);
        key(InputConstants.KEY_F8);
        check("the editor opens", until(20, () -> BlenderScreen.active() != null));
        sleep(2500);
        shot("game_09_editor");
        back(); // another engine: asks whether to save
        check("back in the game", until(20, () -> mc.gui.screen() == null));
        check("still drawn by Blender", until(10, () -> GameView.INSTANCE.active()));
        sleep(1500);
        shot("game_10_back");
        key(InputConstants.KEY_F9);
        check("Minecraft draws again", until(5, () -> !GameView.INSTANCE.active() && !GameView.INSTANCE.wanted()));
        sleep(1000);
        shot("game_11_minecraft");
        leaveWorld();

        // no Blender yet, and no scene around
        openWorld();
        command("time set noon");
        command("tp @p 3000 -60 3000 180 10");
        sleep(5000);
        key(InputConstants.KEY_F9);
        check("without a scene", until(120, () -> GameView.INSTANCE.active()));
        sleep(2500);
        shot("game_12_no_scene");
        leaveWorld();
        LocalPlayer gone = mc.player;
        check("left", gone == null);
    }
}
