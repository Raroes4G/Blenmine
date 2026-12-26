package blendermine.client.test;

import static blendermine.client.test.FeatureScenarios.ask;
import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WaterScenarios.color;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.client.render.LampShadows;
import blendermine.client.render.Portals;
import blendermine.server.Tanks;
import blendermine.server.WorldGen;
import blendermine.server.Wreckers;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;

/** What came with 0.12.0: the nine large ones. With -PbmArgs="--python .../blender/tests/remote.py". */
final class LargeScenarios {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final String TOOLS = MediumScenarios.TOOLS;

    private LargeScenarios() {}

    static boolean run(String scenario) throws Exception {
        switch (scenario) {
            case "h_relief" -> relief();
            case "h_mirror" -> mirror();
            case "h_portal" -> portal();
            case "h_nether" -> nether();
            case "h_lamps" -> lamps();
            case "h_wreck" -> wreck();
            case "h_lock" -> lock();
            case "h_vessel" -> vessel();
            case "h_ground" -> ground();
            case "h_grow" -> grow();
            case "h_mod" -> mod();
            case "h_mod_after" -> modAfter();
            default -> {
                return false;
            }
        }
        return true;
    }

    private static double light(double[] c) {
        return (c[0] + c[1] + c[2]) / 3;
    }

    private static <T> T there(java.util.function.Function<net.minecraft.server.level.ServerLevel, T> task) {
        try {
            return server(task);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static net.minecraft.server.level.ServerLevel level() {
        return mc.getSingleplayerServer().overworld();
    }

    private static boolean is(BlockPos pos, net.minecraft.world.level.block.Block block) {
        return there(level -> level.getBlockState(pos).is(block));
    }

    private static BlockPos base() {
        var e = scene().entry();
        return BlockPos.containing(e.x(), e.y(), e.z());
    }

    /** The scene at the corner of a block. */
    private static void place(BlockPos o) {
        var scenes = blendermine.server.WorldScenes.get();
        String id = scene().entry().id();
        mc.getSingleplayerServer().executeIfPossible(() -> scenes.update(scenes.get(id).at("minecraft:overworld", o.getX(), o.getY(), o.getZ(), 0)));
        check("placed", until(5, () -> scene().entry().x() == o.getX() && scene().entry().z() == o.getZ()));
    }

    private static void fill(BlockPos o, int x0, int y0, int z0, int x1, int y1, int z1, String block) {
        command("fill " + (o.getX() + x0) + " " + (o.getY() + y0) + " " + (o.getZ() + z0) + " " + (o.getX() + x1) + " " + (o.getY() + y1) + " " + (o.getZ() + z1) + " " + block);
    }

    // ---------------------------------------------------------------- displacement

    static void relief() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                m = material('Roche', (0.45, 0.38, 0.3), 0.0, 0.8); t = m.node_tree
                n = t.nodes.new('ShaderNodeTexVoronoi'); n.inputs['Scale'].default_value = 2.2
                d = t.nodes.new('ShaderNodeDisplacement'); d.name = 'Relief'; d.inputs['Scale'].default_value = 0.7; d.inputs['Midlevel'].default_value = 0.3
                c = t.nodes.new('ShaderNodeTexCoord'); t.links.new(c.outputs['Object'], n.inputs['Vector'])
                t.links.new(n.outputs['Distance'], d.inputs['Height']); t.links.new(d.outputs[0], t.nodes['Material Output'].inputs['Displacement'])
                m.displacement_method = 'DISPLACEMENT'
                a = ball('Rocher', (0, 0, 2), m, 1.6); a.blendermine_solid = True
                p = material('Dalle', (0.3, 0.5, 0.35), 0.0, 0.6); t = p.node_tree
                w = t.nodes.new('ShaderNodeTexWave'); w.inputs['Scale'].default_value = 1.0; d = t.nodes.new('ShaderNodeDisplacement'); d.inputs['Scale'].default_value = 0.35
                t.links.new(w.outputs['Color'], d.inputs['Height']); t.links.new(d.outputs[0], t.nodes['Material Output'].inputs['Displacement']); p.displacement_method = 'BOTH'
                bpy.ops.mesh.primitive_plane_add(size=4, location=(5, 0, 0.2)); o = bpy.context.object; o.name = 'Dalle'; o.data.materials.append(p)
                """);
        check("the ball has a relief", until(30, () -> scene().model().mesh("Rocher") != null && scene().model().mesh("Rocher").corners() > 90_000));
        check("the plane too", until(30, () -> scene().model().mesh("Dalle") != null && scene().model().mesh("Dalle").corners() > 60_000));
        float high = reach("Rocher");
        blender("bpy.data.materials['Roche'].node_tree.nodes['Relief'].inputs['Scale'].default_value = 0.0");
        check("its scale is live", until(5, () -> Math.abs(reach("Rocher") - 1.6F) < 0.03F));
        log("reach " + high + " then " + reach("Rocher"));
        check("it moved the surface", Math.abs(high - 1.6F) > 0.04F);
        blender("""
                bpy.data.materials['Roche'].node_tree.nodes['Relief'].inputs['Scale'].default_value = 0.7
                o = bpy.data.objects['Dalle']; o.keyframe_insert('location', frame=1); o.location.z = 1.2; o.keyframe_insert('location', frame=20); o.location.z = 0.2; o.keyframe_insert('location', frame=40); bpy.context.scene.frame_end = 40
                s = bpy.data.objects['Rocher'].modifiers.new('S', 'SIMPLE_DEFORM'); s.deform_method = 'STRETCH'; s.factor = 0; s.keyframe_insert('factor', frame=1); s.factor = 0.5; s.keyframe_insert('factor', frame=20); s.factor = 0; s.keyframe_insert('factor', frame=40)
                """);
        sleep(2500);
        closeBlender();
        check("its animation has the relief", get(() -> scene().model().animation() != null && scene().model().animation().meshes.get("Rocher") != null
                && scene().model().animation().meshes.get("Rocher").vertices() == scene().model().mesh("Rocher").vertices()));
        var e = scene().entry();
        teleport(e.x() + 2, e.y(), e.z() + 6, 180, 5);
        sleep(1500);
        shot("relief_01_side");
        teleport(e.x() + 2.4, e.y() + 0.5, e.z() + 2.2, 135, 0);
        sleep(1200);
        shot("relief_02_near");
        leaveWorld();
    }

    // ---------------------------------------------------------------- mirrors

    static void mirror() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                m = material('Miroir', (1, 1, 1)); m.blendermine_view = 'MIRROR'; m.blendermine_view_bounces = 3; m.blendermine_view_rate = 60
                red, blue, gold = material('Rouge', (0.9, 0.05, 0.05)), material('Bleu', (0.05, 0.15, 0.9)), material('Or', (1, 0.7, 0.1), 1.0, 0.2)
                def pane(name, at, turn):
                    bpy.ops.mesh.primitive_plane_add(size=1, location=at, rotation=(math.radians(90), 0, turn)); o = bpy.context.object; o.name = name; o.scale = (3.4, 2.6, 1); o.data.materials.append(m)
                pane('Nord', (0, 3, 1.5), 0); pane('Sud', (0, -3, 1.5), math.pi)
                box('Rouge', (-1.2, 1, 0.4), (0.6, 0.6, 0.8), red); box('Bleu', (1.2, -0.6, 0.3), (0.5, 0.5, 0.6), blue)
                b = ball('Boule', (6, 0, 1.4), m, 1.1); box('Rouge2', (4.2, -1.2, 0.6), (0.5, 0.5, 1.2), red); box('Bleu2', (7.6, -1.4, 0.5), (0.5, 0.5, 1.0), blue)
                bpy.ops.mesh.primitive_cylinder_add(radius=0.8, depth=2.4, location=(9.5, 0, 1.2), vertices=64); o = bpy.context.object; o.name = 'Colonne'; bpy.ops.object.shade_smooth(); o.data.materials.append(m)
                """);
        closeBlender();
        var e = scene().entry();
        command("execute at @p run summon minecraft:pig " + (e.x() + 5) + " " + e.y() + " " + (e.z() + 2.5) + " {NoAI:1b}");
        teleport(e.x() + 0.2, e.y(), e.z() + 0.6, 176, 4);
        sleep(3000);
        shot("mirror_01_in_mirror");
        int made = get(() -> blendermine.client.render.Views.INSTANCE.made);
        sleep(2000);
        log("pictures in 2 s: " + (get(() -> blendermine.client.render.Views.INSTANCE.made) - made) + ", fps " + mc.getFps());
        // red is on the left in front, in the first mirror on the left; it is seen again in the second one
        teleport(e.x() + 0.2, e.y(), e.z() - 0.6, 20, 4);
        sleep(1500);
        shot("mirror_02_other_side");
        teleport(e.x() + 6, e.y(), e.z() + 4.2, 180, 2);
        sleep(3500);
        double[] ball = color(0.5, 0.55);
        shot("mirror_03_ball");
        log("ball " + Arrays.toString(ball));
        teleport(e.x() + 6, e.y(), e.z() + 2.6, 180, 0);
        sleep(2500);
        shot("mirror_04_ball_near");
        teleport(e.x() + 9.3, e.y(), e.z() + 3, 180, 4);
        sleep(2500);
        shot("mirror_05_column");
        leaveWorld();
    }

    // ---------------------------------------------------------------- portals

    private static final String PORTAL = """
            frame = material('Cadre', (0.12, 0.1, 0.2), 0.6, 0.3); red, blue = material('Rouge', (0.9, 0.05, 0.05)), material('Bleu', (0.05, 0.15, 0.9))
            def gate(name, at, turn, link):
                mesh = bpy.data.meshes.new(name); mesh.from_pydata([(-1, 0, 0), (1, 0, 0), (1, 0, 3), (-1, 0, 3)], [], [(0, 1, 2, 3)])
                o = bpy.data.objects.new(name, mesh); bpy.context.collection.objects.link(o); o.location = at; o.rotation_euler.z = turn
                o.blendermine_portal.link = link; o.blendermine_portal.on = True
                for x in (-1.1, 1.1):
                    p = box(name + 'P', (0, 0, 0), (0.2, 0.2, 3.2), frame); p.parent = o; p.location = (x, 0, 1.6)
                p = box(name + 'T', (0, 0, 0), (2.4, 0.2, 0.2), frame); p.parent = o; p.location = (0, 0, 3.1)
                return o
            """;

    static void portal() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + PORTAL + """
                gate('Un', (0, 0, 0), 0, 'A'); gate('Deux', (14, 10, 0), math.radians(90), 'A')
                box('RougeB', (17, 11.2, 0.6), (0.8, 0.8, 1.2), red); box('BleuB', (17, 8.8, 0.4), (0.8, 0.8, 0.8), blue)
                """);
        closeBlender();
        var e = scene().entry();
        check("the game knows them", until(10, () -> Portals.INSTANCE.state()[0] == 2));
        // the front of the first looks at -Y in Blender: at +z here
        teleport(e.x(), e.y(), e.z() + 5, 180, 0);
        sleep(2500);
        shot("portal_01_seen");
        log("seen " + Arrays.toString(color(0.45, 0.6)) + " " + Arrays.toString(color(0.55, 0.6)));
        var before = at();
        walk(1900);
        var after = at();
        log("walked from " + before + " to " + after + ", passes " + Portals.INSTANCE.passes);
        check("one goes through", Portals.INSTANCE.passes == 1);
        check("and comes out of the other", after.distanceTo(new Vec3(e.x() + 14, after.y, e.z() - 10)) < 6);
        sleep(700);
        var server = there(level -> level.players().getFirst().position());
        check("the server agrees", server.distanceTo(at()) < 0.6);
        shot("portal_02_other_side");
        // back, and a creature
        teleport(e.x() + 0.5, e.y(), e.z() + 7, 180, 0);
        command("summon minecraft:pig " + e.x() + " " + e.y() + " " + (e.z() + 2) + " {Tags:[\"through\"]}");
        sleep(500);
        command("execute as @e[tag=through] run data merge entity @s {Motion:[0.0,0.25,-0.9]}");
        check("a creature goes through", until(6, () -> there(level -> {
            for (var one : level.getAllEntities()) {
                if (one.entityTags().contains("through")) {
                    return one.position().distanceTo(new Vec3(e.x() + 14, e.y(), e.z() - 10)) < 7;
                }
            }
            return false;
        })));
        sleep(400);
        shot("portal_03_pig");
        check("and is seen there, not on the way", until(1, () -> {
            for (var one : mc.level.entitiesForRendering()) {
                if (one.getType().toShortString().equals("pig")) {
                    return one.position().distanceTo(new Vec3(e.x() + 14, e.y(), e.z() - 10)) < 7;
                }
            }
            return false;
        }));
        // on a wall
        fill(BlockPos.containing(e.x(), e.y(), e.z()), -4, 0, -3, 4, 4, -1, "minecraft:stone_bricks");
        sleep(1500);
        teleport(e.x(), e.y(), e.z() + 4, 180, 0);
        sleep(1500);
        shot("portal_04_wall");
        int passes = Portals.INSTANCE.passes;
        walk(1700);
        check("through the wall it hangs on", Portals.INSTANCE.passes == passes + 1 && at().distanceTo(new Vec3(e.x() + 14, at().y, e.z() - 10)) < 6);
        leaveWorld();
    }

    /** To another dimension, and far away: parts of the world that the game does not have. */
    static void nether() throws Exception {
        newWorld();
        command("execute in minecraft:the_nether run forceload add 0 0 15 15");
        sleep(4000);
        command("execute in minecraft:the_nether run fill -12 70 -12 12 78 12 minecraft:air");
        command("execute in minecraft:the_nether run fill -12 69 -12 12 69 12 minecraft:crimson_nylium");
        command("execute in minecraft:the_nether run fill -6 70 6 -6 73 6 minecraft:glowstone");
        command("execute in minecraft:the_nether run fill 6 70 6 6 73 6 minecraft:gold_block");
        command("execute in minecraft:the_nether run summon minecraft:strider 2 70 5 {NoAI:1b}");
        command("execute in minecraft:the_nether run forceload remove 0 0 15 15");
        openBlender();
        blender(TOOLS + PORTAL + """
                n = gate('Nether', (0, 0, 0), 0, ''); n.blendermine_portal.kind = 'PLACE'; n.blendermine_portal.dimension = 'minecraft:the_nether'; n.blendermine_portal.place = (0.5, 70, 0.5); n.blendermine_portal.yaw = 0
                f = gate('Loin', (6, 0, 0), 0, ''); f.blendermine_portal.kind = 'PLACE'; f.blendermine_portal.place = (3000.5, -60, 3000.5); f.blendermine_portal.yaw = 0
                """);
        closeBlender();
        var e = scene().entry();
        teleport(e.x(), e.y(), e.z() + 5, 180, 0);
        check("the other side comes", until(40, () -> Portals.INSTANCE.state()[1] >= 1 && Portals.INSTANCE.state()[2] > 100));
        sleep(net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris") ? 14000 : 4000); // a shader pack is first made for the other dimension
        log("state " + Arrays.toString(Portals.INSTANCE.state()) + " fps " + mc.getFps());
        log("drawn " + get(() -> Portals.INSTANCE.drawn()));
        check("its creatures too", Portals.INSTANCE.state()[3] >= 1);
        shot("nether_01_seen");
        walk(1700);
        check("one goes through", Portals.INSTANCE.passes == 1);
        for (int i = 0; i < 6; i++) {
            shot("nether_02_through_" + i);
        }
        check("in the other dimension", until(10, () -> mc.level.dimension() == net.minecraft.world.level.Level.NETHER));
        check("without any screen", mc.gui.screen() == null);
        check("nothing covers it any more", until(10, () -> !covering()));
        sleep(1500);
        shot("nether_03_there");
        command("execute as @p in minecraft:the_nether run tp @s 0.5 70 -4.5 0 0"); // what the portal has shown
        sleep(1500);
        shot("nether_03_same");
        command("execute as @p in minecraft:the_nether run tp @s 0.5 70 2.34 0 0");
        sleep(500);
        log("at " + at());
        check("at the right place", at().distanceTo(new Vec3(0.5, 70, 3)) < 7);
        command("execute as @p in minecraft:overworld run tp @s " + (e.x() + 6) + " " + e.y() + " " + (e.z() + 5) + " 180 0");
        check("back", until(20, () -> mc.level.dimension() == net.minecraft.world.level.Level.OVERWORLD && mc.gui.screen() == null));
        sleep(6000);
        log("state " + Arrays.toString(Portals.INSTANCE.state()));
        shot("nether_04_far_seen");
        walk(1700);
        shot("nether_05_far_through");
        check("far away at once", until(5, () -> Portals.INSTANCE.passes == 2 && at().x > 2900));
        double[] now = color(0.5, 0.75);
        log("ground there " + Arrays.toString(now));
        sleep(3000);
        shot("nether_06_far_there");
        var server = there(level -> level.players().getFirst().position());
        check("the server agrees", server.distanceTo(at()) < 1);
        leaveWorld();
    }

    private static boolean covering() {
        int before = Portals.INSTANCE.covered;
        return blendermine.client.render.Views.INSTANCE.covered() != null || Portals.INSTANCE.covered != before;
    }

    // ---------------------------------------------------------------- shadows of lamps

    static void lamps() throws Exception {
        newWorld();
        command("time set midnight");
        BlockPos o = get(() -> mc.player.blockPosition()).offset(0, 0, -8);
        fill(o, -9, 0, -9, 9, 6, 9, "minecraft:stone");
        fill(o, -8, 0, -8, 8, 5, 8, "minecraft:air");
        fill(o, -8, -1, -8, 8, -1, 8, "minecraft:smooth_quartz");
        fill(o, -1, 0, -3, -1, 2, -3, "minecraft:oak_log");
        fill(o, 3, 0, -4, 5, 0, -4, "minecraft:oak_fence");
        sleep(500);
        teleport(o.getX() + 0.5, o.getY(), o.getZ() + 0.5, 180, 0);
        openBlender();
        blender(TOOLS + """
                for o in list(bpy.data.objects):
                    if o.type == 'LIGHT': bpy.data.objects.remove(o)
                def lamp(name, kind, at, energy, color=(1, 1, 1)):
                    d = bpy.data.lights.new(name, kind); d.energy = energy; d.color = color; o = bpy.data.objects.new(name, d); o.location = at; bpy.context.collection.objects.link(o); return o
                l = lamp('Lampe', 'POINT', (0, 0, 2.6), 1000); l.data.shadow_soft_size = 0.12
                box('Table', (2.2, 1.2, 1.0), (1.4, 1.0, 0.12), material('Bois', (0.4, 0.2, 0.08)))
                """);
        closeBlender();
        var e = scene().entry();
        command("summon minecraft:iron_golem " + (e.x() - 3) + " " + e.y() + " " + (e.z() + 2.5) + " {NoAI:1b}");
        check("the lamp casts shadows", until(20, () -> LampShadows.INSTANCE.frames > 10));
        teleport(e.x() + 0.5, e.y(), e.z() + 7, 180, 18);
        sleep(2500);
        shot("lamps_01_room");
        int looks = get(() -> LampShadows.INSTANCE.looks);
        sleep(1500);
        log("fps " + mc.getFps() + ", looks in 1.5 s " + (get(() -> LampShadows.INSTANCE.looks) - looks));
        check("nothing moves, next to nothing is drawn again", get(() -> LampShadows.INSTANCE.looks) <= looks + 3);
        // under the table, and beside it
        teleport(e.x() + 2.2, e.y() + 2.6, e.z() + 2.5, 180, 55);
        sleep(1200);
        shot("lamps_02_table");
        client(() -> LampShadows.off = true);
        sleep(700);
        double[] without = color(0.5, 0.75);
        shot("lamps_03_without");
        client(() -> LampShadows.off = false);
        sleep(700);
        double[] with = color(0.5, 0.75);
        log("with " + Arrays.toString(with) + " without " + Arrays.toString(without));
        openBlender();
        blender("""
                bpy.data.objects.remove(bpy.data.objects['Lampe'])
                a = lamp('Spot', 'SPOT', (-3, 0, 4.5), 3000, (1, 0.5, 0.2)) if 'lamp' in globals() else None
                d = bpy.data.lights.new('Spot', 'SPOT'); d.energy = 4000; d.color = (1, 0.55, 0.2); d.spot_size = 0.9; d.spot_blend = 0.3; o = bpy.data.objects.new('Spot', d); o.location = (-4, 0, 4.6); o.rotation_euler = (0, 0.35, 0); bpy.context.collection.objects.link(o)
                d = bpy.data.lights.new('Bleu', 'POINT'); d.energy = 300; d.color = (0.2, 0.4, 1); o = bpy.data.objects.new('Bleu', d); o.location = (5, 3, 1.5); bpy.context.collection.objects.link(o)
                """);
        closeBlender();
        teleport(e.x() + 0.5, e.y(), e.z() + 7, 180, 14);
        sleep(3500);
        shot("lamps_04_spot");
        leaveWorld();
    }

    // ---------------------------------------------------------------- objects that break blocks

    static void wreck() throws Exception {
        newWorld();
        BlockPos o = get(() -> mc.player.blockPosition()).offset(0, 0, -14);
        fill(o, -4, 0, -2, 4, 6, -2, "minecraft:stone_bricks");
        fill(o, 9, 0, -2, 13, 4, -2, "minecraft:oak_planks");
        fill(o, 11, 0, -2, 11, 4, -2, "minecraft:obsidian");
        teleport(o.getX() + 0.5, o.getY(), o.getZ() + 0.5, 180, 0);
        sleep(500);
        openBlender();
        blender(TOOLS + """
                steel = material('Acier', (0.2, 0.2, 0.22), 1.0, 0.35); lava = material('Lave', (0.1, 0.05, 0.03), Emission_Strength=3.0, Emission_Color=(1, 0.25, 0.05, 1))
                bpy.ops.rigidbody.world_add()
                b = ball('Boulet', (0, -7, 9.5), steel, 1.1); bpy.ops.rigidbody.object_add(type='ACTIVE'); b.rigid_body.mass = 4000; b.rigid_body.collision_shape = 'SPHERE'
                bpy.ops.object.empty_add(location=(0, 1.5, 12)); c = bpy.context.object; bpy.ops.rigidbody.constraint_add(type='POINT'); c.rigid_body_constraint.object1 = b
                w = b.blendermine_wreck; w.on = True; w.force = 1.5
                r = box('Belier', (11, -4, 1.5), (1.6, 3, 1.6), steel); r.blendermine_solid = True; r.keyframe_insert('location', frame=1); r.location.y = 6; r.keyframe_insert('location', frame=80); r.location.y = -4; r.keyframe_insert('location', frame=160); bpy.context.scene.frame_end = 160
                r.blendermine_wreck.on = True; r.blendermine_wreck.hard = 5; r.blendermine_wreck.mends = 12; r.blendermine_wreck.rubble = False
                m = ball('Meteore', (-14, 0, 38), lava, 0.9); bpy.ops.rigidbody.object_add(type='ACTIVE'); m.rigid_body.mass = 3000; m.rigid_body.collision_shape = 'SPHERE'
                m.blendermine_wreck.on = True; m.blendermine_wreck.force = 0.6; m.blendermine_wreck.boom = 5
                """);
        closeBlender();
        teleport(o.getX() + 3, o.getY() + 2, o.getZ() + 12, 180, 5);
        sleep(700);
        shot("wreck_01_start");
        check("the ball breaks the wall", until(12, () -> Wreckers.broken > 8));
        sleep(400);
        shot("wreck_02_wall");
        check("some of the bricks are gone", until(5, () -> there(level -> {
            int left = 0;
            for (BlockPos p : BlockPos.betweenClosed(o.offset(-4, 0, -2), o.offset(4, 6, -2))) {
                left += level.getBlockState(p).is(Blocks.STONE_BRICKS) ? 1 : 0;
            }
            log("bricks left " + left + " of 63");
            return left < 58 && left > 5;
        })));
        check("the ram goes through the planks", until(12, () -> is(o.offset(12, 1, -2), Blocks.AIR)));
        check("and not through obsidian", is(o.offset(11, 1, -2), Blocks.OBSIDIAN));
        check("the meteorite made a crater", until(12, () -> is(o.offset(-14, -1, 0), Blocks.AIR)));
        teleport(o.getX() - 6, o.getY() + 3, o.getZ() + 9, 145, 20);
        sleep(700);
        shot("wreck_03_crater");
        log("broken " + Wreckers.broken + ", remembered " + Wreckers.remembered());
        check("the planks are back", until(30, () -> is(o.offset(12, 1, -2), Blocks.OAK_PLANKS)));
        command("blendermine physics reset " + scene().entry().id());
        check("the wall is back", until(5, () -> is(o.offset(0, 1, -2), Blocks.STONE_BRICKS) && is(o.offset(1, 4, -2), Blocks.STONE_BRICKS)));
        shot("wreck_04_back");
        leaveWorld();
    }

    // ---------------------------------------------------------------- a lock

    static void lock() throws Exception {
        newWorld();
        BlockPos o = get(() -> mc.player.blockPosition()).offset(0, 0, -16);
        // a canal along x: high water on the left (3 deep more), the chamber, low water on the right
        fill(o, -14, 0, -4, 16, 6, 4, "minecraft:stone_bricks");
        fill(o, -13, 1, -2, 15, 6, 2, "minecraft:air");
        fill(o, -13, 1, -2, -5, 4, 2, "minecraft:water");
        fill(o, 6, 1, -2, 15, 1, 2, "minecraft:water");
        sleep(500);
        teleport(o.getX() + 0.5, o.getY(), o.getZ() + 0.5, 180, 0);
        openBlender();
        blender(TOOLS + """
                wood = material('Porte', (0.25, 0.13, 0.05), 0.0, 0.7)
                # blocks -5 | -4 and 5 | 6: the gates stand between them
                up = box('Amont', (-4, -0.5, 3.5), (0.3, 5, 7), wood); down = box('Aval', (6, -0.5, 3.5), (0.3, 5, 7), wood)
                for g in (up, down): g.blendermine_solid = True; g.blendermine_tight.kind = 'WALL'
                b = box('Sas', (1, -0.5, 3.5), (10, 5, 5)); b.blendermine_tight.kind = 'BASIN'; b.blendermine_tight.flow = 0.25
                def slide(o, keys):
                    for f, z in keys: o.location.z = z; o.keyframe_insert('location', frame=f)
                slide(up, ((1, 3.5), (60, 3.5), (90, 10), (260, 10), (290, 3.5), (720, 3.5)))
                slide(down, ((1, 3.5), (330, 3.5), (360, 10), (640, 10), (670, 3.5), (720, 3.5)))
                bpy.context.scene.frame_end = 720; bpy.context.scene.render.fps = 24
                """);
        place(o);
        // the canal must be cut before the water flows
        fill(o, -4, 1, -2, 5, 6, 2, "minecraft:air");
        fill(o, 6, 2, -2, 15, 6, 2, "minecraft:air");
        fill(o, 6, 1, -2, 15, 1, 2, "minecraft:water");
        fill(o, -13, 1, -2, -5, 4, 2, "minecraft:water");
        closeBlender();
        command("gamemode spectator @p");
        String id = scene().entry().id();
        check("the basin has a height", until(10, () -> !Double.isNaN(Tanks.height(id, "Sas"))));
        teleport(o.getX() + 1, o.getY() + 10, o.getZ() + 8, 180, 50);
        double low = 1e9, high = -1e9;
        boolean closed = false;
        for (int i = 0; i < 64; i++) {
            double h = Tanks.height(id, "Sas") - o.getY();
            low = Math.min(low, h);
            high = Math.max(high, h);
            if (i % 8 == 0) {
                shot("lock_" + String.format("%02d", i / 8));
                log(String.format("height %.2f, block in the middle %s", h, there(level -> level.getFluidState(o.offset(0, 3, 0)).getAmount())));
            }
            sleep(i % 8 == 0 ? 0 : 500);
        }
        log("from " + low + " to " + high);
        check("it rose to the high water", high > 4.7 && high < 5.3);
        check("it fell to the low water", low < 2.3);
        leaveWorld();
    }

    // ---------------------------------------------------------------- a bucket, a boat

    static void vessel() throws Exception {
        newWorld();
        BlockPos o = get(() -> mc.player.blockPosition()).offset(0, 0, -14);
        fill(o, -8, -4, -8, 8, -1, 8, "minecraft:stone_bricks");
        fill(o, -7, -3, -7, 7, -1, 7, "minecraft:water");
        sleep(500);
        teleport(o.getX() + 0.5, o.getY(), o.getZ() + 0.5, 180, 0);
        openBlender();
        blender(TOOLS + """
                import bmesh
                tin = material('Fer', (0.6, 0.62, 0.65), 1.0, 0.35); wood = material('Coque', (0.35, 0.18, 0.07), 0.0, 0.6)
                bpy.ops.rigidbody.world_add()
                def hollow(name, at, size, thick, m):
                    o = box(name, at, size, m); bm = bmesh.new(); bm.from_mesh(o.data)
                    bmesh.ops.delete(bm, geom=[f for f in bm.faces if f.normal.z > 0.5], context='FACES_ONLY'); bm.to_mesh(o.data); bm.free()
                    s = o.modifiers.new('S', 'SOLIDIFY'); s.thickness = thick; s.offset = -1; return o
                b = hollow('Seau', (-5, 0, 2.5), (0.9, 0.9, 1.0), 0.06, tin); b.blendermine_tight.kind = 'VESSEL'; b.blendermine_solid = True
                for f, z, r in ((1, 2.5, 0), (60, -1.3, 0), (110, -1.3, 0), (170, 2.5, 0), (260, 2.5, 0), (330, 2.5, 2.4), (400, 2.5, 2.4), (440, 2.5, 0)):
                    b.location.z = z; b.rotation_euler.y = r; b.keyframe_insert('location', frame=f); b.keyframe_insert('rotation_euler', frame=f)
                bpy.context.scene.frame_end = 480; bpy.context.scene.render.fps = 24
                def boat(name, at, leak):
                    o = hollow(name, at, (1.8, 3.6, 0.9), 0.08, wood); bpy.context.view_layer.objects.active = o; bpy.ops.object.modifier_apply(modifier='S')
                    bpy.ops.rigidbody.object_add(type='ACTIVE'); o.rigid_body.mass = 900; o.rigid_body.collision_shape = 'CONVEX_HULL'; o.rigid_body.linear_damping = 0.1; o.rigid_body.angular_damping = 0.4
                    o.blendermine_tight.kind = 'VESSEL'; o.blendermine_tight.leak = leak; return o
                boat('Sain', (0, 2, 0.6), 0); boat('Perce', (4, 1, 0.6), 220)
                """);
        closeBlender();
        String id = scene().entry().id();
        command("gamemode spectator @p");
        place(o);
        teleport(o.getX() - 2, o.getY() + 2.5, o.getZ() + 6.5, 180, 28);
        check("the bucket fills under water", until(25, () -> Tanks.fill(id, "Seau") > 0.8));
        shot("vessel_01_full");
        double sound = Tanks.fill(id, "Sain"), holed = Tanks.fill(id, "Perce");
        log("boats: " + sound + " and " + holed);
        check("the good boat is dry", sound < 0.05);
        check("the other one takes water", holed > 0.1);
        sleep(2500);
        shot("vessel_02_up");
        check("the bucket spills when it leans", until(25, () -> Tanks.fill(id, "Seau") < 0.35));
        shot("vessel_03_spilt");
        check("the boat with a hole sinks", until(40, () -> physics().place(id, "Perce") != null && physics().place(id, "Perce")[1] < o.getY() - 1.6));
        double[] floats = physics().place(id, "Sain");
        log("the good one is at " + (floats[1] - o.getY()) + ", the other at " + (physics().place(id, "Perce")[1] - o.getY()));
        check("the good one still floats", floats[1] > o.getY() - 0.7);
        check("the right way up", physics().upright(id, "Sain") > 0.9);
        double[] sunk = physics().place(id, "Perce");
        log("fills: " + Tanks.fill(id, "Sain") + ", " + Tanks.fill(id, "Perce"));
        teleport(floats[0], floats[1] + 2.6, floats[2] + 2.5, 180, 50);
        sleep(1500);
        shot("vessel_04_floats");
        teleport(sunk[0], o.getY() + 1.5, sunk[2] + 2.5, 180, 50);
        sleep(1500);
        shot("vessel_05_sunk");
        leaveWorld();
    }

    private static blendermine.core.physics.PhysicsServer physics() {
        return blendermine.server.WorldScenes.get().physics();
    }

    // ---------------------------------------------------------------- the ground

    static void ground() throws Exception {
        newWorld(WorldPresets.NORMAL);
        sleep(4000);
        BlockPos spot = there(level -> {
            BlockPos p = level.getServer().getPlayerList().getPlayers().getFirst().blockPosition();
            BlockPos best = p;
            int most = -1;
            for (int i = -9; i <= 9; i++) { // open and dry ground
                for (int j = -9; j <= 9; j++) {
                    int good = 0;
                    BlockPos middle = null;
                    for (int k = 0; k < 25; k++) {
                        BlockPos q = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, p.offset(i * 16 + (k % 5 - 2) * 6, 0, j * 16 + (k / 5 - 2) * 6));
                        var on = level.getBlockState(q.below());
                        good += on.is(Blocks.GRASS_BLOCK) || on.is(Blocks.SAND) || on.is(Blocks.STONE) ? 1 : 0;
                        middle = k == 12 ? q : middle;
                    }
                    if (good > most) {
                        most = good;
                        best = middle;
                    }
                }
            }
            log("open ground: " + most + " of 25");
            return best;
        });
        teleport(spot.getX() + 0.5, spot.getY() + 1, spot.getZ() + 0.5, 180, 10);
        sleep(4000);
        openBlender();
        blender("""
                import bpy
                s = bpy.context.scene; s.cursor.location = (0, 0, -6); s.blendermine_ground_size = (40, 40, 40)
                bpy.data.objects['Cube'].hide_set(True)
                bpy.ops.blendermine.ground()
                for a in bpy.context.screen.areas:
                    if a.type == 'VIEW_3D':
                        r = a.spaces.active.region_3d; r.view_location = (0, 0, -2); r.view_distance = 62
                """);
        check("the ground comes", FeatureScenarios.waitFor(20, "import bpy\nanswer = len(bpy.data.objects['Minecraft Ground'].data.vertices) if 'Minecraft Ground' in bpy.data.objects else 0", text -> !text.isEmpty() && !text.equals("0")));
        sleep(1500);
        shot("ground_01_blender");
        blender("""
                import bpy, numpy as np
                o = bpy.data.objects['Minecraft Ground']; me = o.data
                co = np.empty(len(me.vertices) * 3, np.float32); me.vertices.foreach_get('co', co); co = co.reshape(-1, 3)
                top = co[:, 2].max(); d = np.hypot(co[:, 0] + 8, co[:, 1]); near = (co[:, 2] > np.median(co[:, 2]) - 12) & (np.abs(co[:, 0]) < 18) & (np.abs(co[:, 1]) < 18)
                co[near, 2] += 9 * np.exp(-(d[near] / 4.5) ** 2)
                d = np.hypot(co[:, 0] - 8, co[:, 1]); co[near, 2] -= 6 * np.exp(-(d[near] / 4) ** 2)
                me.vertices.foreach_set('co', co.ravel()); me.update()
                bpy.ops.mesh.primitive_uv_sphere_add(radius=1, location=(0, 0, -9), scale=(3, 14, 2.5)); bpy.context.object.name = 'Grotte'; bpy.context.object.blendermine_digs = 'DIG'
                """);
        sleep(1500);
        shot("ground_02_sculpted");
        var e = scene().entry();
        BlockPos base = BlockPos.containing(e.x(), e.y(), e.z()); // where the middle of Blender is
        int dug = there(level -> count(level, base, Blocks.AIR));
        int hill = there(level -> highest(level, base.offset(-8, 0, 0))), pit = there(level -> highest(level, base.offset(8, 0, 0)));
        blender("import bpy\nbpy.ops.blendermine.ground_apply()");
        check("the hill is there", until(20, () -> there(level -> highest(level, base.offset(-8, 0, 0))) > hill + 5));
        check("the pit too", until(5, () -> there(level -> highest(level, base.offset(8, 0, 0))) < pit - 3));
        log("hill " + hill + " to " + there(level -> highest(level, base.offset(-8, 0, 0))) + ", pit " + pit + " to " + there(level -> highest(level, base.offset(8, 0, 0))));
        sleep(1500);
        shot("ground_03_applied");
        check("the cave is dug", until(5, () -> there(level -> level.getBlockState(base.offset(0, -9, 3)).isAir() && level.getBlockState(base.offset(0, -9, -6)).isAir())));
        closeBlender();
        String top = there(level -> level.getBlockState(new BlockPos(base.getX() - 8, highest(level, base.offset(-8, 0, 0)), base.getZ())).toString());
        log("on the hill: " + top + "; air near " + dug + " then " + there(level -> count(level, base, Blocks.AIR)));
        command("gamemode spectator @p");
        teleport(base.getX() + 0.5, base.getY() + 12, base.getZ() + 22, 180, 32);
        sleep(2500);
        shot("ground_04_game");
        command("effect give @p minecraft:night_vision infinite 0 true");
        teleport(base.getX() + 0.5, base.getY() - 10, base.getZ() + 9, 180, 0);
        sleep(1500);
        shot("ground_05_cave");
        command("blendermine blocks undo");
        check("it can be taken back", until(8, () -> !there(level -> level.getBlockState(base.offset(0, -9, 3)).isAir())));
        leaveWorld();
    }

    private static int highest(net.minecraft.server.level.ServerLevel level, BlockPos at) {
        int y = level.getMaxY();
        while (y > level.getMinY() && !blendermine.server.Grounds.natural(level.getBlockState(new BlockPos(at.getX(), y, at.getZ())))) {
            y--;
        }
        return y;
    }

    private static int count(net.minecraft.server.level.ServerLevel level, BlockPos at, net.minecraft.world.level.block.Block block) {
        int n = 0;
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-18, -18, -18), at.offset(18, 2, 18))) {
            n += level.getBlockState(p).is(block) ? 1 : 0;
        }
        return n;
    }

    // ---------------------------------------------------------------- the generation of the world

    static void grow() throws Exception {
        newWorld(WorldPresets.NORMAL);
        sleep(3000);
        openBlender();
        blender(TOOLS + """
                stone = material('Pierre', (0.45, 0.43, 0.4), 0.0, 0.85); gold = material('Or', (1, 0.7, 0.15), 1.0, 0.2)
                for x, y in ((-2, -2), (2, -2), (-2, 2), (2, 2)): box('Pilier', (x, y, 2), (0.8, 0.8, 4), stone)
                box('Socle', (0, 0, 0.15), (6, 6, 0.3), stone).blendermine_solid = True; box('Toit', (0, 0, 4.3), (5.6, 5.6, 0.6), stone); ball('Relique', (0, 0, 1.6), gold, 0.6)
                g = bpy.context.scene.blendermine_worldgen; g.on = True; g.spacing = 5; g.chance = 1.0; g.slope = 5
                """);
        closeBlender();
        String id = scene().entry().id(), name = scene().entry().name();
        check("saved", until(20, () -> scene().entry().revision() > 0));
        sleep(2500);
        command("execute as @p run gamemode spectator @s");
        for (int i = 1; i <= 6; i++) { // new parts of the world
            teleport(i * 260, 130, i * 90, -110, 25);
            sleep(3500);
        }
        check("some have appeared", until(30, () -> WorldGen.made() >= 3));
        log("appeared: " + WorldGen.made() + ", scenes " + blendermine.server.WorldScenes.get().scenes().size());
        var one = blendermine.server.WorldScenes.get().scenes().stream().filter(entry -> entry.generated()).findFirst().orElse(null);
        check("they are scenes like it", one != null && one.of().equals(id));
        teleport(one.x() + 1, one.y() + 4, one.z() + 11, 180, 15);
        check("the player has it", until(30, () -> studio().scene(one.id()) != null && studio().scene(one.id()).model() != null));
        sleep(3500);
        shot("grow_01_found");
        check("one stands on it", there(level -> blendermine.server.WorldScenes.get().solid(one.id())) != null);
        command("execute as @p at @s run blendermine locate \"" + name + "\"");
        // as blocks
        openBlenderFor(id);
        blender("bpy.context.scene.blendermine_worldgen.blocks = True\nbpy.context.scene.name = bpy.context.scene.name");
        closeBlender();
        sleep(4000);
        int before = WorldGen.made(), scenes = blendermine.server.WorldScenes.get().scenes().size();
        for (int i = 1; i <= 6 && WorldGen.made() == before; i++) {
            teleport(i * -300, 130, i * -260, 60, 25);
            sleep(4500);
        }
        check("others as blocks", until(20, () -> WorldGen.made() > before));
        int[] last = WorldGen.newest();
        log("as blocks at " + Arrays.toString(last) + ", scenes " + scenes + " then " + blendermine.server.WorldScenes.get().scenes().size());
        check("without a scene", blendermine.server.WorldScenes.get().scenes().size() == scenes);
        teleport(last[0] + 1, last[1] + 5, last[2] + 12, 180, 18);
        sleep(3500);
        shot("grow_02_blocks");
        leaveWorld();
        openWorld();
        check("they are remembered", until(20, () -> blendermine.server.WorldScenes.get() != null && blendermine.server.WorldScenes.get().get(one.id()) != null && WorldGen.made() >= 3));
        leaveWorld();
    }

    private static void openBlenderFor(String id) {
        client(() -> studio().open(id));
        check("Blender opens again", until(90, () -> studio().ready() && scene().live()));
        sleep(1500);
    }

    // ---------------------------------------------------------------- scripts in a mod

    static void mod() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy
                cube = bpy.data.objects['Cube']; cube.name = 'Ascenseur'; cube.location = (0, 0, 0.5); cube.scale = (0.5, 0.5, 0.5); cube.blendermine_solid = True
                t = bpy.data.texts.new('Ascenseur.py'); t.write('import json, random\\nobj.location = (0, 0, 2 + math.sin(time * 2) * 1.5)\\n')
                cube.blendermine_script = t
                bpy.context.scene.blendermine_item = True
                g = bpy.context.scene.blendermine_worldgen; g.on = True; g.spacing = 6; g.slope = 8
                """);
        String code = ask("import bpy\nanswer = open(bpy.utils.user_resource('CONFIG') + '/none', 'r').read() if False else 'x'", 5);
        closeBlender();
        var entry = scene().entry();
        command("blendermine rename " + entry.id() + " Ascenseur magique");
        command("blendermine scripts allow " + entry.id());
        check("the script moves it here", until(20, () -> moved(entry.id())));
        Path folder = Path.of("blendermine", "mods");
        if (Files.exists(folder)) {
            try (var files = Files.list(folder)) {
                files.forEach(file -> file.toFile().delete());
            }
        }
        command("blendermine mod " + entry.id());
        Path file = folder.resolve("ascenseur-magique-1.0.0.jar");
        check("the mod is made", until(60, () -> Files.exists(file)));
        try (var zip = new java.util.zip.ZipFile(file.toFile())) {
            log(Files.size(file) + " bytes, Python " + zip.getEntry("creation/python-windows-x64.zip").getSize());
            check("with its Python", zip.getEntry("creation/python-windows-x64.zip") != null);
        }
        leaveWorld();
    }

    static boolean moved(String id) {
        var motion = blendermine.server.WorldScenes.get().scripts().motion(id);
        return motion != null && Math.abs(motion.placeOf("Ascenseur")[11]) > 0.3;
    }

    /** The mod alone, in a game without Blender. */
    static void modAfter() throws Exception {
        var creation = blendermine.Creations.all().stream().findFirst().orElse(null);
        check("the creation is there", creation != null);
        check("there is no Blender", !blendermine.core.client.Installation.present(mc.gameDirectory.toPath()));
        newWorld(WorldPresets.NORMAL);
        command("execute as @p run give @s " + creation.id);
        sleep(1000);
        for (int i = 1; i <= 4; i++) {
            teleport(i * 260, 130, i * 90, -110, 25);
            sleep(3500);
        }
        check("its scenes appear in the world", until(30, () -> WorldGen.made() >= 1));
        var one = blendermine.server.WorldScenes.get().scenes().stream().filter(entry -> entry.generated()).findFirst().orElse(null);
        teleport(one.x() + 1, one.y() + 3, one.z() + 7, 180, 15);
        check("its script runs in its own Python", until(40, () -> moved(one.id())));
        sleep(2000);
        shot("mod_after_script");
        leaveWorld();
    }
}
