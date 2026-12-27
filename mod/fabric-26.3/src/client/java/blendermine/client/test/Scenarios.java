package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;

import blendermine.client.render.SceneRenderer;
import blendermine.client.screen.BlenderScreen;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.minecraft.client.Minecraft;

/** The other scripted runs. */
final class Scenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    private Scenarios() {}

    static void run(String scenario) throws Exception {
        switch (scenario) {
            case "shades" -> SimpleScenarios.shades();
            case "held" -> SimpleScenarios.held();
            case "undo" -> SimpleScenarios.undo();
            case "versions" -> SimpleScenarios.versions();
            case "share" -> SimpleScenarios.share();
            case "host" -> host();
            case "guest" -> guest();
            case "project" -> project();
            case "blocks" -> blocks();
            case "scripts" -> ScriptScenarios.scripts();
            case "flicker" -> FlickerScenario.flicker();
            case "mclight" -> LightScenario.mcLight();
            case "contents" -> LightScenario.contents();
            case "cycles" -> LightScenario.cycles();
            case "water" -> WaterScenarios.look();
            case "water_physics" -> WaterScenarios.physics();
            case "water_boats" -> WaterScenarios.boats();
            case "water_tsunami" -> WaterScenarios.tsunami();
            case "water_flood" -> WaterScenarios.flood();
            case "water_tall" -> WaterScenarios.tall();
            case "deluge" -> DelugeScenarios.timeline();
            case "deluge_render" -> DelugeScenarios.render();
            case "deluge_host" -> DelugeScenarios.host();
            case "deluge_guest" -> DelugeScenarios.guest();
            case "deluge_cut" -> DelugeScenarios.cut();
            case "deluge_after" -> DelugeScenarios.after();
            case "deluge_car" -> DelugeScenarios.car();
            case "deluge_try" -> DelugeScenarios.attempt();
            case "deluge_world" -> DelugeScenarios.elsewhere();
            case "deluge_loops" -> DelugeScenarios.loops();
            case "deluge_ponds" -> DelugeScenarios.ponds();
            case "water_keys" -> WaterScenarios.keys();
            case "water_more" -> WaterScenarios.more();
            case "water_panel" -> WaterScenarios.panel();
            case "water_sea" -> WaterScenarios.sea();
            case "water_blender" -> WaterScenarios.blenderWater();
            case "mcrenderer" -> WorldScenarios.mcRenderer();
            case "tools" -> ToolScenarios.tools();
            case "materials" -> ToolScenarios.materials();
            case "replace" -> ToolScenarios.replace();
            case "pbr" -> NewScenarios.pbr();
            case "take" -> NewScenarios.take();
            case "powers" -> NewScenarios.powers();
            case "items" -> NewScenarios.items();
            case "media" -> NewScenarios.media();
            case "cargo" -> NewScenarios.cargo();
            case "looks" -> NewScenarios.looks();
            case "imports" -> NewScenarios.imports();
            case "b_lights" -> BigScenarios.colorLights();
            case "b_labpbr" -> BigScenarios.labPbr();
            case "b_views" -> BigScenarios.mirrors();
            case "b_mod" -> BigScenarios.mod();
            case "b_mod_after" -> BigScenarios.modAfter();
            case "b_bundle" -> BigScenarios.bundle();
            case "b_bundle_scripts" -> BigScenarios.bundleScripts();
            case "b_fetch" -> BigScenarios.fetch();
            case "b_together_host" -> TogetherScenarios.host();
            case "b_together_guest" -> TogetherScenarios.guest();
            case "b_physics" -> BigScenarios.physicsLive();
            case "b_blast" -> BigScenarios.blast();
            case "e_move" -> EasyScenarios.move();
            case "e_zones" -> EasyScenarios.zones();
            case "e_photo" -> EasyScenarios.photo();
            case "h_relief", "h_mirror", "h_portal", "h_nether", "h_lamps", "h_wreck", "h_lock", "h_vessel", "h_ground", "h_grow", "h_mod", "h_mod_after" -> LargeScenarios.run(scenario);
            case "g_looks" -> MediumScenarios.looks();
            case "g_drive" -> MediumScenarios.drive();
            case "g_arms" -> MediumScenarios.arms();
            case "g_boss" -> MediumScenarios.boss();
            case "g_talk" -> MediumScenarios.character();
            case "g_cloth" -> MediumScenarios.cloth();
            case "g_tune" -> MediumScenarios.tune();
            case "g_fog" -> MediumScenarios.fog();
            case "g_film" -> MediumScenarios.film();
            case "g_post" -> MediumScenarios.post();
            case "g_water" -> DelugeScenarios.medium();
            case "e_menu" -> EasyScenarios.menu();
            case "e_two_host" -> EasyScenarios.twoHost();
            case "e_two_guest" -> EasyScenarios.twoGuest();
            case "e_light" -> EasyScenarios.light();
            case "m_gallery" -> MaterialScenarios.gallery(true);
            case "m_look" -> MaterialScenarios.gallery(false);
            case "m_cost" -> MaterialScenarios.cost();
            case "m_live" -> MaterialScenarios.live();
            case "m_rigs" -> MaterialScenarios.rigs();
            case "m_file" -> MaterialScenarios.file();
            case "f_render" -> FeatureScenarios.render();
            case "f_world" -> FeatureScenarios.world();
            case "f_creatures" -> FeatureScenarios.creatures();
            case "f_play" -> FeatureScenarios.play();
            case "f_input" -> FeatureScenarios.input();
            case "f_library" -> FeatureScenarios.library();
            case "structure" -> NewScenarios.structure();
            case "logic" -> NewScenarios.logic();
            case "flipbook" -> NewScenarios.flipbook();
            case "solid" -> WorldScenarios.solid();
            case "viewport" -> WorldScenarios.viewport();
            case "game" -> WorldScenarios.game();
            case "still" -> WorldScenarios.still();
            case "try" -> DelugeScenarios.here();
            case "terrain" -> WorldScenarios.terrain();
            case "tune_terrain" -> WorldScenarios.tuneTerrain();
            case "mobs" -> WorldScenarios.mobs();
            case "save" -> WorldScenarios.save();
            case "tune" -> WorldScenarios.tune();
            case "leave" -> leave();
            case "crash" -> crash();
            case "resize" -> resize();
            case "variants" -> {
                openWorld();
                sleep(1500);
                client(() -> BlenderScreen.layout(BlenderScreen.Layout.SPLIT));
                key(InputConstants.KEY_F8);
                until(90, () -> studio().ready() && scene().live());
                sleep(2500);
                closeSplash();
                shot("variants_a_split_first");
                client(() -> BlenderScreen.layout(BlenderScreen.Layout.FULL));
                sleep(1500);
                shot("variants_b_then_full");
                client(() -> studio().session().kill());
                sleep(1500);
                key(InputConstants.KEY_F8);
                until(90, () -> studio().ready() && scene().live());
                sleep(2500);
                closeSplash();
                shot("variants_c_full_first");
                client(() -> mc.getWindow().setWindowed(1200, 700));
                sleep(1500);
                shot("variants_d_smaller");
                client(() -> mc.getWindow().setWindowed(1500, 820));
                sleep(1500);
                shot("variants_e_larger");
                leaveWorld();
            }
            case "windows" -> {
                newWorld();
                key(InputConstants.KEY_F8);
                check("Blender opens", until(90, () -> studio().ready() && scene().live()));
                sleep(7000); // addons.py, when it is there
                closeSplash();
                move(0.4, 0.5);
                shot("windows_1_panel");
                press(InputConstants.KEY_LCONTROL, true);
                key(InputConstants.KEY_M); // the comma of a French keyboard
                press(InputConstants.KEY_LCONTROL, false);
                check("preferences", until(10, () -> studio().session().state().windows().size() == 2));
                sleep(1500);
                shot("windows_2_preferences");
                key(InputConstants.KEY_ESCAPE);
                sleep(500);
                var state = studio().session().state();
                var window = state.windows().stream().filter(w -> !w.main()).findFirst().orElseThrow();
                move((window.x() + window.width() - state.titlebarHeight() / 2.0) / studio().session().width(), (window.y() - state.titlebarHeight() / 2.0) / studio().session().height());
                button(1);
                check("preferences closed", until(10, () -> studio().session().state().windows().size() == 1));
                move(0.4, 0.5);
                key(InputConstants.KEY_F12);
                check("render window", until(20, () -> studio().session().state().windows().size() == 2));
                sleep(15000);
                shot("windows_3_render");

                leaveWorld();
            }
            case "idle" -> {
                openWorld();
                sleep(90000);
            }
            default -> throw new IllegalArgumentException(scenario);
        }
    }

    private static void newScene(String name) {
        chatCommand("blendermine new " + name);
        check("scene opens", until(90, () -> studio() != null && studio().ready() && scene().live() && scene().entry().name().equals(name)));
        sleep(2500);
    }

    private static void backToGame() {
        int before = get(() -> scene().entry().revision());
        back();
        check("back in the game", until(20, () -> mc.gui.screen() == null));
        check("saved", until(60, () -> studio().settled() && scene().entry().revision() > before));
        sleep(800);
    }

    /** A classic Blender project: armature, shape keys, modifiers, nodes, textures; animated in the world, with and without Blender. */
    private static final int PORT = 25599;

    static Path mark(String name) {
        return Path.of(System.getProperty("blendermine.home"), "mod/core/build/probe/lan_" + name);
    }

    /** Another player, on this computer only, edits a scene of our world. No Blender here. */
    private static void host() throws Exception {
        for (String name : new String[] {"open", "moved", "refused", "end"}) {
            Files.deleteIfExists(mark(name));
        }
        newWorld();
        lan();
        Files.createFile(mark("open"));
        hosted();
    }

    /** Lets the other Minecraft of this computer in. */
    static void lan() throws Exception {
        mc.getSingleplayerServer().submit(() -> {
            mc.getSingleplayerServer().setUsesAuthentication(false); // the test players have no account
            try {
                mc.getSingleplayerServer().getConnection().startTcpServerListener(java.net.InetAddress.getLoopbackAddress(), PORT);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }).get();
    }

    private static void hosted() throws Exception {
        check("the guest's scene appears", until(240, () -> studio().scenes().size() == 1));
        ClientScene scene = get(() -> studio().scenes().iterator().next());
        check("seen while it is edited", until(60, () -> Files.exists(mark("moved")) && scene.model() != null && scene.model().mesh("Cube") != null));
        check("the edit is seen", until(20, () -> Math.abs(reach(scene, "Cube") - 3) < 1e-4));
        check("the water of the guest, as it is edited", until(10, () -> scene.model().water() != null
                && scene.model().water().value(blendermine.core.water.Water.Key.WAVE_HEIGHT) > 3));
        shot("host_1");
        Files.createFile(mark("refused"));
        check("saved in the world", until(60, () -> scene.entry().revision() > 0 && !scene.live()));
        check("the guest is done", until(180, () -> Files.exists(mark("end"))));
        sleep(1500);
        check("last version", Math.abs(reach(scene, "Cube") - 5) < 1e-4);
        check("the server moves what floats in it", WorldScenarios.server(level -> blendermine.water.Waters.at(level, scene.entry().x(), scene.entry().z()) != null));
        shot("host_2");
        key(InputConstants.KEY_F8);
        check("the host opens it", until(90, () -> studio().ready() && scene().live()) && Math.abs(reach("Cube") - 5) < 1e-4);
        leaveWorld();
    }

    private static void moveCube() {
        key(InputConstants.KEY_TAB);
        sleep(600);
        key(InputConstants.KEY_G);
        key(InputConstants.KEY_X);
        key(InputConstants.KEY_NUMPAD2);
        key(InputConstants.KEY_RETURN);
        sleep(300);
        key(InputConstants.KEY_TAB);
        sleep(700);
    }

    private static void guest() throws Exception {
        check("a host", until(240, () -> Files.exists(mark("open"))));
        joinHost();
        visit();
    }

    static void joinHost() {
        client(() -> net.minecraft.client.gui.screens.ConnectScreen.startConnecting(new net.minecraft.client.gui.screens.TitleScreen(), mc,
                new net.minecraft.client.multiplayer.resolver.ServerAddress("127.0.0.1", PORT),
                new net.minecraft.client.multiplayer.ServerData("test", "127.0.0.1:" + PORT, net.minecraft.client.multiplayer.ServerData.Type.OTHER), false, null));
        check("joined", until(60, () -> mc.player != null && mc.gui.screen() == null));
    }

    private static void visit() throws Exception {
        sleep(2000);
        key(InputConstants.KEY_F8);
        check("Blender opens", until(90, () -> studio().ready() && scene().live()));
        sleep(2500);
        closeSplash();
        moveCube();
        check("moved", Math.abs(reach("Cube") - 3) < 1e-4);
        WorldScenarios.blender("import bpy\nbpy.ops.blendermine.water_preset(preset='storm')");
        sleep(800);
        shot("guest_1");
        sleep(1500);
        Files.createFile(mark("moved"));
        check("the host tried", until(60, () -> Files.exists(mark("refused"))));
        backToGame();
        // without the Blender that still has it: the file comes back from the server
        client(() -> studio().session().kill());
        check("Blender gone", until(20, () -> studio().phase() == Studio.Phase.OFF));
        sleep(1000);
        key(InputConstants.KEY_F8);
        check("Blender opens again", until(90, () -> studio().ready() && scene().live()));
        sleep(2500);
        closeSplash();
        check("file of the server", Math.abs(reach("Cube") - 3) < 1e-4);
        moveCube();
        check("moved again", Math.abs(reach("Cube") - 5) < 1e-4);
        backToGame();
        // versions and shared files, from a computer that does not have the world
        String id = scene().entry().id();
        Path kept = Path.of("..", "run").resolve(world()).resolve("blendermine/scenes").resolve(id).resolve("versions");
        check("two versions: " + kept, until(20, () -> versions(kept).size() == 2));
        chatCommand("blendermine restore " + id + " " + versions(kept).getFirst());
        check("back to the first version", until(30, () -> scene() != null && scene().model() != null && Math.abs(reach("Cube") - 3) < 1e-4));
        sleep(3000);
        check("and it stays", Math.abs(reach("Cube") - 3) < 1e-4);
        chatCommand("blendermine restore " + id + " " + versions(kept).getLast());
        check("and to the last", until(30, () -> Math.abs(reach("Cube") - 5) < 1e-4));
        blendermine.core.client.Parcel.delete(blendermine.client.SharedScenes.folder());
        chatCommand("blendermine share " + id);
        check("in a file", until(60, () -> Files.exists(blendermine.client.SharedScenes.folder().resolve("Scene 1.blendermine"))));
        sleep(1000);
        chatCommand("blendermine receive Scene 1.blendermine");
        check("a second scene, through the network", until(30, () -> studio().scenes().size() == 2 && studio().scenes().stream().allMatch(
                s -> s.model() != null && s.model().mesh("Cube") != null && Math.abs(reach(s, "Cube") - 5) < 1e-4)));
        shot("guest_2");
        String copy = get(() -> studio().scenes().stream().map(s -> s.entry().id()).filter(one -> !one.equals(id)).findFirst().orElse(""));
        client(() -> studio().open(copy));
        check("its project opens", until(60, () -> studio().ready() && scene().live() && scene().entry().id().equals(copy) && Math.abs(reach("Cube") - 5) < 1e-4));
        sleep(2000);
        key(InputConstants.KEY_F8);
        sleep(1500);
        chatCommand("blendermine delete " + copy);
        check("taken away", until(10, () -> studio().scenes().size() == 1));
        leaveWorld();
        Files.createFile(mark("end"));
    }

    private static java.util.List<String> versions(Path folder) {
        try (var files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).filter(name -> !name.equals("part")).sorted().toList();
        } catch (java.io.IOException e) {
            return java.util.List.of();
        }
    }

    private static void project() throws Exception {
        Path home = Path.of(System.getProperty("blendermine.home"));
        Path file = home.resolve("mod/core/build/probe/Projet classique.blend");
        Path copy = Path.of("Projet animé.blend").toAbsolutePath();
        Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
        long size = Files.size(copy);
        newWorld();
        client(() -> mc.player.setXRot(5));
        newScene("Projet");
        closeSplash();
        client(() -> BlenderScreen.active().onFilesDrop(java.util.List.of(copy)));
        check("project loads", until(60, () -> scene().model() != null && scene().model().mesh("Arm") != null));
        sleep(2000);
        shot("project_01_blender");
        backToGame();
        check("linked to the project", scene().entry().linked().equals(copy.toString()) && !scene().entry().ahead());
        check("project file untouched", Files.size(copy) == size);
        check("animation baked", scene().model().animation() != null && scene().model().animation().frames == 40);
        check("animation plays", get(() -> studio().animates(scene())));
        command("execute as @p at @s run tp @s ~ ~2 ~-2 0 15");
        sleep(1500);
        for (int i = 0; i < 4; i++) {
            shot("project_02_playing_" + i);
        }
        chatCommand("blendermine stop Projet");
        check("animation stops", until(10, () -> !studio().animates(scene())));
        shot("project_03_stopped");
        chatCommand("blendermine scale Projet 0.5");
        chatCommand("blendermine rotate Projet 45");
        chatCommand("blendermine play Projet");
        sleep(1000);
        shot("project_04_half_rotated");
        String id = scene().entry().id();
        leaveWorld();
        openWorld();
        check("animated without Blender", until(30, () -> studio().scene(id) != null && studio().scene(id).model() != null && studio().animates(studio().scene(id)))
                && studio().phase() == Studio.Phase.OFF);
        sleep(3000);
        shot("project_05_without_blender");
        check("drawn", SceneRenderer.INSTANCE.draws > 5);
        log("draws " + SceneRenderer.INSTANCE.draws + ", " + studio().scene(id).model());
        leaveWorld();
    }

    /** Blocks of the world become an object of the scene. */
    private static void blocks() throws Exception {
        newWorld();
        command("execute as @p at @s run fill ~3 ~ ~3 ~6 ~3 ~6 minecraft:oak_planks hollow");
        command("execute as @p at @s run setblock ~4 ~4 ~4 minecraft:grass_block");
        command("execute as @p at @s run setblock ~5 ~4 ~4 minecraft:oak_stairs");
        command("execute as @p at @s run setblock ~5 ~4 ~5 minecraft:glass");
        command("execute as @p at @s run setblock ~4 ~5 ~4 minecraft:poppy");
        sleep(1500);
        client(() -> mc.player.setYRot(-45));
        shot("blocks_01_world");
        chatCommand("blendermine import ~3 ~ ~3 ~6 ~5 ~6");
        check("blocks in Blender", until(90, () -> scene() != null && scene().live() && scene().model().mesh("Minecraft") != null));
        sleep(2500);
        SceneModel.Mesh mesh = scene().model().mesh("Minecraft");
        log("corners " + mesh.corners() + " vertices " + mesh.vertices());
        check("shared corners", mesh.vertices() < mesh.corners() / 3);
        closeSplash();
        shot("blocks_02_blender");
        check("no default cube", scene().model().mesh("Cube") == null);
        backToGame();
        shot("blocks_04_world");
        leaveWorld();
    }

    /** Leaves the world with Blender open and changes that were never saved. */
    private static void leave() throws Exception {
        newWorld();
        key(InputConstants.KEY_F8);
        check("Blender opens", until(90, () -> studio().ready() && scene().live()));
        sleep(2500);
        closeSplash();
        String id = scene().entry().id();
        float before = reach("Cube");
        key(InputConstants.KEY_TAB);
        sleep(600);
        key(InputConstants.KEY_G);
        key(InputConstants.KEY_X);
        key(InputConstants.KEY_NUMPAD2);
        key(InputConstants.KEY_RETURN);
        sleep(800);
        float after = reach("Cube");
        log("reach " + before + " -> " + after);
        check("moved", after > before + 1);
        shot("leave_01");
        leaveWorld();
        openWorld();
        check("kept", until(30, () -> studio().scene(id) != null && studio().scene(id).model() != null) && Math.abs(reach(studio().scene(id), "Cube") - after) < 1e-4);
        key(InputConstants.KEY_F8);
        check("Blender opens again", until(90, () -> studio().ready() && scene().live()));
        sleep(2000);
        check("kept in the .blend", Math.abs(reach("Cube") - after) < 1e-4);
        leaveWorld();
    }

    /** Every layout, twice; the 3D view must be right after each. */
    private static void resize() throws Exception {
        openWorld();
        sleep(2000);
        key(InputConstants.KEY_F8);
        check("Blender opens", until(90, () -> studio().ready() && scene().live()));
        sleep(2500);
        closeSplash();
        for (int i = 0; i < 5; i++) {
            key(InputConstants.KEY_F7);
            sleep(1500);
            shot("resize_" + i + "_a");
            move(0.3, 0.6);
            press(InputConstants.KEY_LALT, true);
            press(InputConstants.KEY_LALT, false);
            sleep(400);
            shot("resize_" + i + "_b");
            key(InputConstants.KEY_PERIOD);
            key(InputConstants.KEY_NUMPADCOMMA);
            sleep(900);
            shot("resize_" + i + "_c");
        }
        leaveWorld();
    }

    /** Blender dies: Minecraft goes on with the last save. */
    private static void crash() throws Exception {
        openWorld(); // the one of leave
        sleep(2000);
        key(InputConstants.KEY_F8);
        check("Blender opens", until(90, () -> studio().ready() && scene().live()));
        sleep(2000);
        ClientScene scene = scene();
        float saved = reach("Cube");
        client(() -> studio().session().kill());
        check("back in the game", until(20, () -> mc.gui.screen() == null && studio().phase() == Studio.Phase.OFF));
        check("last save shown", until(20, () -> !scene.live() && scene.model() != null && scene.model().mesh("Cube") != null) && Math.abs(reach(scene, "Cube") - saved) < 1e-4);
        sleep(1000);
        shot("crash_01");
        key(InputConstants.KEY_F8);
        check("Blender starts again", until(90, () -> studio().ready() && scene.live()));
        sleep(2000);
        ProcessHandle process = ProcessHandle.current().children().filter(c -> c.info().command().orElse("").contains("blendermine-blender")).findFirst().orElseThrow();
        WorldScenarios.blender("import faulthandler\nfaulthandler.disable()\nfaulthandler._read_null()"); // a real crash: nothing waits for an answer in a window
        check("a crash of Blender itself: back in the game", until(20, () -> mc.gui.screen() == null && studio().phase() == Studio.Phase.OFF));
        check("nothing of it stays in memory", until(5, () -> !process.isAlive()));
        key(InputConstants.KEY_F8);
        check("Blender starts once more", until(90, () -> studio().ready() && scene.live()));
        leaveWorld();
    }
}
