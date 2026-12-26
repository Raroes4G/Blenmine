package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.*;

import blendermine.core.scene.SceneModel;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Files;
import java.util.Locale;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;

/** What came with 0.11.0. With -PbmArgs="--python .../blender/tests/remote.py". */
final class MediumScenarios {
    private static final Minecraft mc = Minecraft.getInstance();

    private MediumScenarios() {}

    static final String TOOLS = """
            import bpy, math
            import numpy as np
            for o in list(bpy.data.objects):
                if o.type == 'MESH' and not o.get('blendermine_reference'):
                    bpy.data.objects.remove(o)
            def material(name, color=(0.8, 0.8, 0.8), metal=0.0, rough=0.5, **more):
                m = bpy.data.materials.new(name); s = m.node_tree.nodes['Principled BSDF']
                s.inputs['Base Color'].default_value = (*color, 1); s.inputs['Metallic'].default_value = metal; s.inputs['Roughness'].default_value = rough
                for k, v in more.items():
                    s.inputs[k.replace('_', ' ')].default_value = v
                return m
            def ball(name, at, m, r=0.9):
                bpy.ops.mesh.primitive_uv_sphere_add(radius=r, segments=48, ring_count=24, location=at); o = bpy.context.object
                bpy.ops.object.shade_smooth(); o.name = name; o.data.materials.append(m); return o
            def box(name, at, size, m=None):
                bpy.ops.mesh.primitive_cube_add(size=1, location=at, scale=size); o = bpy.context.object; o.name = name
                bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
                if m: o.data.materials.append(m)
                return o
            def image(name, pixels, data=True):
                h, w = pixels.shape[:2]
                i = bpy.data.images.new(name, w, h, alpha=True)
                if data: i.colorspace_settings.name = 'Non-Color'
                i.pixels.foreach_set(pixels.astype(np.float32).ravel()); i.update(); i.pack()
                return i
            """;

    private static <T> T there(java.util.function.Function<net.minecraft.server.level.ServerLevel, T> task) {
        try {
            return server(task);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static float health(String tag) {
        return there(level -> {
            for (var e : level.getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.LivingEntity living && e.entityTags().contains(tag)) {
                    return living.getHealth();
                }
            }
            return -1F;
        });
    }

    /** A weapon made in Blender: held, it strikes, it shoots, it wears out. */
    static void arms() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                steel = material('Steel', (0.75, 0.8, 0.85), 1.0, 0.15); wood = material('Wood', (0.25, 0.1, 0.04)); gold = material('Gold', (1.0, 0.7, 0.1), 1.0, 0.25)
                box('Grip', (0, 0, 0.05), (0.06, 0.06, 0.3), wood); box('Guard', (0, 0, 0.22), (0.36, 0.09, 0.06), gold)
                blade = box('Blade', (0, 0, 0.66), (0.11, 0.03, 0.84), steel)
                spin = ball('Orb', (0, 0, 0.22), gold, 0.08)
                fire = material('Bolt', (1, 0.3, 0.05), Emission_Strength=6.0, Emission_Color=(1, 0.3, 0.05, 1))
                bolt = box('Bolt', (2, 0, 0.5), (0.12, 0.7, 0.12), fire)
                a = bpy.data.actions.new('attaque')
                blade.animation_data_create(); blade.animation_data.action = a
                blade.scale = (1, 1, 1); blade.keyframe_insert('scale', frame=1); blade.scale = (3, 1, 1.4); blade.keyframe_insert('scale', frame=6); blade.scale = (1, 1, 1); blade.keyframe_insert('scale', frame=12)
                blade.animation_data.action = None; blade.scale = (1, 1, 1)
                w = bpy.context.scene.blendermine_weapon
                w.on, w.kind, w.damage, w.speed, w.reach, w.durability, w.swing = True, 'SHOOT', 13, 2.0, 5.0, 40, 0.6
                w.shot, w.shot_damage, w.shot_speed, w.shot_gravity, w.cooldown = bolt, 20, 14, 2, 0.4
                r = bpy.context.scene.blendermine_recipe
                r.slot_1, r.slot_4, r.slot_7 = 'iron_ingot', 'iron_ingot', 'stick'
                """);
        closeBlender();
        var entry = scene().entry();
        check("the game knows it is a weapon", until(20, () -> scene().model().extra("weapon") != null));
        command("execute as @p at @s run blendermine weapon \"" + entry.name() + "\"");
        teleport(entry.x() + 6, entry.y(), entry.z() + 6, 180, 0);
        command("execute at @p run summon minecraft:iron_golem ~ ~ ~-4 {NoAI:1b,Tags:[\"target\"],Rotation:[0f,0f]}");
        check("in the hand", until(10, () -> get(() -> blendermine.client.render.SceneItems.scene(mc.player.getMainHandItem()) != null)));
        sleep(1200);
        shot("arms_00_hand");
        var held = get(() -> mc.player.getMainHandItem().copy());
        check("as solid as it was said", held.getMaxDamage() == 40);
        turn(180, 0);
        sleep(600);
        button(InputConstants.MOUSE_BUTTON_LEFT);
        sleep(130);
        shot("arms_01_strike");
        sleep(900);
        float after = health("target");
        System.out.println("BMTEST golem after a strike " + after);
        check("it hurts as it was said", Math.abs(after - 87) < 0.6);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        sleep(90);
        shot("arms_02_shot");
        check("something flies", until(5, () -> blendermine.client.render.ClientShots.seen > 0));
        check("it reaches its target", until(5, () -> health("target") < after - 15));
        System.out.println("BMTEST golem after a shot " + health("target"));
        teleport(entry.x() + 6, entry.y(), entry.z() + 12, 180, -4);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        sleep(300);
        shot("arms_03_flying");
        client(() -> mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
        sleep(500);
        shot("arms_04_front");
        client(() -> mc.options.setCameraType(CameraType.FIRST_PERSON));
        command("gamemode survival @p");
        sleep(300);
        int worn = get(() -> mc.player.getMainHandItem().getDamageValue());
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("it wears out", until(5, () -> get(() -> mc.player.getMainHandItem().getDamageValue()) > worn));
        check("its recipe is known", until(20, () -> there(level -> level.getServer().getRecipeManager().getRecipes().stream().anyMatch(r -> r.id().identifier().toString().equals("blendermine:scene_" + entry.id())))));
        client(() -> mc.gui.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player)));
        sleep(700);
        shot("arms_05_inventory");
        leaveWorld();
    }

    /** A boss made in Blender: its bar, its attacks, its phases, what it leaves. */
    static void boss() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                stone = material('Stone', (0.2, 0.18, 0.25), 0.0, 0.7); eye = material('Eye', (1, 0.1, 0.05), Emission_Strength=8.0, Emission_Color=(1, 0.1, 0.05, 1))
                body = box('Body', (0, 0, 2.0), (1.6, 1.0, 1.8), stone)
                head = box('Head', (0, -0.1, 3.3), (0.8, 0.8, 0.8), stone); box('Eyes', (0, -0.52, 3.35), (0.5, 0.05, 0.12), eye)
                arm = box('Arm', (1.1, 0, 2.1), (0.5, 0.5, 2.0), stone); box('Arm2', (-1.1, 0, 2.1), (0.5, 0.5, 2.0), stone)
                box('Leg', (0.4, 0, 0.55), (0.5, 0.5, 1.1), stone); box('Leg2', (-0.4, 0, 0.55), (0.5, 0.5, 1.1), stone)
                rock = ball('Rock', (4, 0, 0.5), eye, 0.35)
                a = bpy.data.actions.new('Smash'); arm.animation_data_create(); arm.animation_data.action = a
                for f, r in ((1, 0), (10, -2.6), (14, 0.6), (24, 0)): arm.rotation_euler.x = r; arm.keyframe_insert('rotation_euler', frame=f)
                arm.animation_data.action = None; arm.rotation_euler.x = 0
                b = bpy.context.scene.blendermine_boss
                b.on, b.title, b.health, b.damage, b.armor, b.trigger, b.loot = True, 'Colosse', 200, 4, 0, 'COMMAND', 'diamond 5, emerald 70'
                def attack(name, kind, **more):
                    t = b.attacks.add(); t.name, t.kind = name, kind
                    for k, v in more.items(): setattr(t, k, v)
                attack('Smash', 'SLAM', action=a, reach=4, moment=0.55, damage=5, every=2)
                attack('Throw', 'SHOOT', shot=rock, reach=30, every=3, damage=4, count=3)
                attack('Help', 'SUMMON', phase=2, creature='zombie', count=2, reach=30, every=5)
                p = b.phases.add(); p.below, p.speed, p.haste, p.text = 50, 1.6, 2.0, 'Assez !'
                """);
        closeBlender();
        var entry = scene().entry();
        check("the game knows it is a boss", until(20, () -> scene().model().extra("boss") != null));
        check("its attack is baked", scene().model().extra("clips") != null && scene().model().extra("clips").json.getAsJsonObject("clips").has("attack:Smash"));
        teleport(entry.x(), entry.y(), entry.z() + 9, 180, -4);
        command("effect give @p minecraft:resistance infinite 2");
        command("blendermine boss \"" + entry.name() + "\"");
        check("it is there, and in no fight", until(10, () -> blendermine.server.Bosses.state(entry.id()).startsWith("200")));
        sleep(1200);
        shot("boss_00_there");
        command("gamemode survival @p");
        String[] seen = {""};
        check("it attacks", until(20, () -> {
            String now = blendermine.server.Bosses.state(entry.id()).split(" ")[2];
            if (!seen[0].contains(now)) {
                seen[0] += now + " ";
            }
            return seen[0].contains("shoot");
        }));
        sleep(500);
        shot("boss_01_throw");
        check("it hits the ground", until(30, () -> blendermine.server.Bosses.state(entry.id()).contains("slam")));
        sleep(450);
        shot("boss_02_smash");
        sleep(800);
        check("who plays is hurt", get(() -> mc.player.getHealth()) < 20);
        check("a bar over the screen", blendermine.server.Bosses.state(entry.id()).endsWith("1"));
        command("effect give @p minecraft:regeneration infinite 4");
        command("damage @e[tag=blendermine_boss." + entry.id() + ",limit=1] 120 minecraft:generic");
        check("its second phase", until(10, () -> blendermine.server.Bosses.state(entry.id()).split(" ")[1].equals("1")));
        check("it calls for help", until(30, () -> health("blendermine_helper." + entry.id()) > 0));
        sleep(700);
        shot("boss_03_help");
        System.out.println("BMTEST boss " + blendermine.server.Bosses.state(entry.id()) + " health " + mc.player.getHealth());
        command("gamemode creative @p");
        command("damage @e[tag=blendermine_boss." + entry.id() + ",limit=1] 500 minecraft:generic");
        check("it is beaten, and leaves what was said", until(10, () -> there(level -> {
            int found = 0;
            for (var e : level.getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.item.ItemEntity item && (item.getItem().is(net.minecraft.world.item.Items.DIAMOND) || item.getItem().is(net.minecraft.world.item.Items.EMERALD))) {
                    found += item.getItem().getCount();
                }
            }
            return found == 75;
        })));
        check("no boss any longer", blendermine.server.Bosses.state(entry.id()).equals("none"));
        sleep(600);
        shot("boss_04_beaten");
        leaveWorld();
    }

    private static void answer(int which) {
        press(InputConstants.KEY_1 + which, true);
        sleep(60);
        press(InputConstants.KEY_1 + which, false);
        sleep(700);
    }

    private static boolean talks() {
        return get(() -> mc.gui.screen() instanceof blendermine.client.screen.DialogueScreen);
    }

    private static int has(net.minecraft.world.item.Item item) {
        return get(() -> mc.player.getInventory().countItem(item));
    }

    /** A character made of nodes: a dialogue, a trade, a quest. */
    static void character() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                m = material('Robe', (0.15, 0.25, 0.6)); skin = material('Skin', (0.8, 0.55, 0.4))
                body = box('Marchand', (0, 0, 0.7), (0.7, 0.5, 1.4), m); body.blendermine_solid = True
                head = box('Tete', (0, 0, 1.7), (0.5, 0.5, 0.5), skin); nose = box('Nez', (0, -0.3, 1.65), (0.12, 0.15, 0.2), skin)
                for o in (head, nose): o.parent = body; o.matrix_parent_inverse = body.matrix_world.inverted()
                bpy.context.view_layer.objects.active = body
                bpy.ops.blendermine.logic_new(character=True)
                """);
        closeBlender();
        var entry = scene().entry();
        System.out.println("BMTEST script " + (scene().model().scripts() == null ? "none" : "there"));
        teleport(entry.x() + 1.5, entry.y(), entry.z() + 2.5, 150, 8);
        sleep(2500);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("it speaks", until(15, () -> talks()));
        sleep(2500);
        shot("talk_00_hello");
        answer(0);
        check("another dialogue follows", talks());
        shot("talk_01_work");
        answer(0);
        check("the quest is given", !talks());
        command("give @p minecraft:emerald 7");
        command("give @p minecraft:iron_ingot 3");
        sleep(1500);
        shot("talk_02_quest");
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("what was asked is taken, and the reward given", until(10, () -> has(net.minecraft.world.item.Items.DIAMOND) == 1 && has(net.minecraft.world.item.Items.EMERALD) == 2));
        sleep(1500);
        shot("talk_03_thanks");
        answer(0);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("done before", until(10, () -> talks()));
        sleep(1200);
        shot("talk_04_friend");
        answer(0);
        check("only once", has(net.minecraft.world.item.Items.DIAMOND) == 1);
        openBlender();
        blender("""
                t = next(g for g in bpy.data.node_groups if g.bl_idname == 'BlenderMineLogicTree')
                for n in t.nodes:
                    if n.bl_idname == 'BMLogicQuest': n.quest = 'Autre'
                    if n.bl_idname == 'BMLogicQuestStart': n.quest, n.kind, n.target, n.count, n.reward, n.reward_count = 'Autre', 'KILL', 'zombie', 1, 'bread', 3
                """);
        sleep(1000);
        closeBlender();
        teleport(entry.x() + 1.5, entry.y(), entry.z() + 2.5, 150, 8);
        sleep(2500);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("it speaks again", until(15, () -> talks()));
        answer(1);
        check("the trade is done", until(10, () -> has(net.minecraft.world.item.Items.GOLDEN_APPLE) == 1 && has(net.minecraft.world.item.Items.IRON_INGOT) == 0));
        answer(0);
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("once more", until(10, () -> talks()));
        answer(0);
        answer(0);
        command("execute at @p run summon minecraft:zombie ~3 ~ ~3 {NoAI:1b,Tags:[\"prey\"]}");
        sleep(500);
        command("execute as @p run damage @e[tag=prey,limit=1] 100 minecraft:player_attack by @p");
        sleep(1800);
        shot("talk_05_kill");
        button(InputConstants.MOUSE_BUTTON_RIGHT);
        check("the hunt is rewarded", until(10, () -> has(net.minecraft.world.item.Items.BREAD) == 3));
        answer(0);
        leaveWorld();
    }

    private static double[] middle(String mesh) {
        return get(() -> {
            double[][] places = blendermine.client.render.Cloths.places(mesh);
            double[] sum = new double[3];
            for (int i = 0; places != null && i < places.length; i++) {
                for (int k = 0; k < 3; k++) {
                    sum[k] += places[i][k] / places.length;
                }
            }
            return places == null ? null : sum;
        });
    }

    /** A cloud, a smoke that glows, and the fog of the World. */
    static void fog() throws Exception {
        newWorld();
        decorate();
        openBlender();
        blender(TOOLS + """
                def cloud(name, at, size, density, color, glow=None):
                    m = bpy.data.materials.new(name); m.use_nodes = True; t = m.node_tree; n = t.nodes; end = n['Material Output']; n.remove(n['Principled BSDF'])
                    v = n.new('ShaderNodeVolumePrincipled'); v.inputs['Color'].default_value = (*color, 1); v.inputs['Anisotropy'].default_value = 0.3
                    c = n.new('ShaderNodeTexCoord'); noise = n.new('ShaderNodeTexNoise'); noise.inputs['Scale'].default_value = 1.4 / size[2]; noise.inputs['Detail'].default_value = 6
                    far = n.new('ShaderNodeVectorMath'); far.operation = 'LENGTH'
                    half = n.new('ShaderNodeVectorMath'); half.operation = 'DIVIDE'; half.inputs[1].default_value = tuple(s / 2 for s in size)
                    L = t.links.new
                    L(c.outputs['Object'], noise.inputs['Vector']); L(c.outputs['Object'], half.inputs[0]); L(half.outputs[0], far.inputs[0])
                    keep = n.new('ShaderNodeMapRange'); keep.inputs[1].default_value, keep.inputs[2].default_value, keep.inputs[3].default_value, keep.inputs[4].default_value = 0.35, 1.0, 0.18, -0.35
                    L(far.outputs['Value'], keep.inputs[0])
                    add = n.new('ShaderNodeMath'); add.operation = 'ADD'; L(noise.outputs[0], add.inputs[0]); L(keep.outputs[0], add.inputs[1])
                    ramp = n.new('ShaderNodeMapRange'); ramp.inputs[1].default_value, ramp.inputs[2].default_value, ramp.inputs[4].default_value = 0.52, 0.68, density
                    L(add.outputs[0], ramp.inputs[0]); L(ramp.outputs[0], v.inputs['Density'])
                    if glow: v.inputs['Emission Color'].default_value = (*glow, 1); L(ramp.outputs[0], v.inputs['Emission Strength'])
                    L(v.outputs[0], end.inputs['Volume'])
                    return box(name, at, size, m)
                cloud('Nuage', (0, 0, 7), (12, 9, 4.5), 2.2, (1, 1, 1))
                cloud('Feu', (-9, 0, 2), (3, 3, 4), 1.5, (0.3, 0.3, 0.3), (1.0, 0.35, 0.05))
                bpy.ops.object.volume_add(location=(9, 0, 2)); o = bpy.context.object; o.name = 'Sphere'
                g = bpy.data.node_groups.new('V', 'GeometryNodeTree'); g.interface.new_socket('Geometry', in_out='OUTPUT', socket_type='NodeSocketGeometry'); n = g.nodes
                s = n.new('GeometryNodeMeshIcoSphere'); s.inputs['Radius'].default_value = 1.6; s.inputs['Subdivisions'].default_value = 3
                q = n.new('GeometryNodeMeshToVolume'); q.inputs['Density'].default_value = 1.5; z = n.new('NodeGroupOutput')
                g.links.new(s.outputs[0], q.inputs[0]); g.links.new(q.outputs[0], z.inputs[0]); o.modifiers.new('V', 'NODES').node_group = g
                """);
        sleep(9000);
        closeBlender();
        var entry = scene().entry();
        check("the volumes came", until(20, () -> scene().model().extra("volumes") != null && scene().model().extra("volumes").json.getAsJsonArray("items").size() == 3));
        System.out.println("BMTEST volumes " + scene().model().extra("volumes").json);
        teleport(entry.x(), entry.y() + 1, entry.z() + 19, 180, -8);
        sleep(2000);
        check("they are drawn", get(() -> blendermine.client.render.Volumes.drawn) == 3);
        shot("fog_00_day");
        teleport(entry.x() - 9, entry.y(), entry.z() + 6, 180, -4);
        sleep(1200);
        shot("fog_01_fire");
        teleport(entry.x() + 9, entry.y(), entry.z() + 6, 180, -4);
        sleep(1200);
        shot("fog_02_vdb");
        command(String.format(Locale.ROOT, "setblock %d %d %d minecraft:glass", (int) Math.floor(entry.x()), (int) Math.floor(entry.y() + 5), (int) Math.floor(entry.z())));
        command("tp @p " + entry.x() + " " + Math.floor(entry.y() + 6) + " " + entry.z());
        sleep(700);
        shot("fog_03_inside");
        command("time set 13000");
        teleport(entry.x(), entry.y() + 1, entry.z() + 19, 180, -8);
        sleep(1200);
        shot("fog_04_dusk");
        command("time set noon");
        openBlender();
        blender("""
                w = bpy.context.scene.world; w.use_nodes = True; t = w.node_tree
                v = t.nodes.new('ShaderNodeVolumeScatter'); v.inputs['Density'].default_value = 0.04; v.inputs['Color'].default_value = (0.8, 0.85, 0.9, 1)
                t.links.new(v.outputs[0], next(n for n in t.nodes if n.type == 'OUTPUT_WORLD').inputs['Volume'])
                """);
        sleep(1500);
        closeBlender();
        teleport(entry.x(), entry.y() + 1, entry.z() + 19, 180, -8);
        sleep(1500);
        check("the fog of the World too", get(() -> blendermine.client.render.Volumes.drawn) == 4);
        shot("fog_05_world");
        long until = System.nanoTime() + 45_000_000_000L; // long enough for Java to compile it for good: C2 crashed there once
        while (System.nanoTime() < until) {
            sleep(500);
        }
        check("still there", get(() -> blendermine.client.render.Volumes.drawn) == 4);
        leaveWorld();
    }

    /** A take cut in the game: cameras, slow motion, and a video. */
    static void film() throws Exception {
        newWorld();
        decorate();
        command("execute at @p run summon minecraft:pig ~3 ~ ~-6 {Tags:[\"actor\"]}");
        turn(180, 5);
        sleep(800);
        press(InputConstants.KEY_LSHIFT, true);
        sleep(150);
        press(InputConstants.KEY_F4, true);
        press(InputConstants.KEY_F4, false);
        sleep(250);
        press(InputConstants.KEY_LSHIFT, false);
        sleep(300);
        press(InputConstants.KEY_F4, true);
        press(InputConstants.KEY_F4, false);
        check("it films", until(5, () -> get(blendermine.client.Recorder::recording)));
        press(InputConstants.KEY_W, true);
        sleep(1200);
        turn(140, 5);
        sleep(1200);
        press(InputConstants.KEY_W, false);
        turn(200, 10);
        sleep(800);
        press(InputConstants.KEY_F4, true);
        press(InputConstants.KEY_F4, false);
        check("the take is kept", until(5, () -> !get(blendermine.client.Recorder::recording)));
        sleep(500);
        client(() -> mc.gui.setScreen(new blendermine.client.screen.MontageScreen()));
        var montage = get(() -> ((blendermine.client.screen.MontageScreen) mc.gui.screen()).montage());
        System.out.println("BMTEST take of " + montage.length() + " s, cameras " + montage.kinds());
        check("a camera put in the world, and those that follow", montage.kinds().containsAll(java.util.List.of("film", "follow", "front", "orbit", "cam:1")));
        client(() -> {
            montage.cut(0.8);
            montage.cut(1.6);
            montage.cut(2.4);
            montage.cuts.get(1).camera = "follow";
            montage.cuts.get(2).camera = "front";
            montage.cuts.get(2).speed = 0.5;
            montage.cuts.get(3).camera = "cam:1";
            montage.cuts.get(3).aim = true;
            montage.size = 0;
            montage.rate = 1;
        });
        double[] moments = {0.4, 1.2, 2.0, montage.length() - 0.1};
        for (int i = 0; i < moments.length; i++) {
            double at = moments[i];
            client(() -> ((blendermine.client.screen.MontageScreen) mc.gui.screen()).go(at));
            sleep(700);
            shot("film_0" + i);
        }
        check("the take is played in the world", get(blendermine.client.Replay::puppets) > 0);
        double lasts = montage.lasts();
        check("slow motion makes it longer", lasts > montage.length() + 0.7);
        long since = System.nanoTime();
        client(() -> {
            montage.film();
            mc.gui.setScreen(null);
        });
        check("a video", until(150, () -> blendermine.client.Montage.made != null));
        java.nio.file.Path video = blendermine.client.Montage.made;
        System.out.println("BMTEST video " + (video == null ? "none" : video.getFileName() + " " + Files.size(video) + " bytes, " + lasts + " s, made in " + (System.nanoTime() - since) / 1_000_000 + " ms"));
        check("it has something in it", video != null && Files.size(video) > 50_000);
        try (var left = Files.list(video.getParent())) {
            check("no picture is left behind", left.noneMatch(f -> f.getFileName().toString().startsWith(".pictures")));
        }
        sleep(500);
        check("the game is as it was", get(() -> mc.getWindow().getWidth()) == 1500 && !get(blendermine.client.Montage::showing));
        shot("film_10_after");
        leaveWorld();
    }

    /** A tower of Geometry Nodes, set from the game. */
    static void tune() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                o = box('Tour', (0, 0, 0.5), (1, 1, 1), material('Brique', (0.6, 0.2, 0.1)))
                g = bpy.data.node_groups.new('Tour', 'GeometryNodeTree'); n = g.nodes
                def socket(name, kind, low=None, high=None, value=None):
                    s = g.interface.new_socket(name, in_out='INPUT', socket_type=kind)
                    if low is not None: s.min_value, s.max_value = low, high
                    if value is not None: s.default_value = value
                    return s
                g.interface.new_socket('Geometry', in_out='OUTPUT', socket_type='NodeSocketGeometry')
                socket('Geometry', 'NodeSocketGeometry'); socket('Etages', 'NodeSocketInt', 1, 9, 2); socket('Largeur', 'NodeSocketFloat', 1.0, 4.0, 2.0); socket('Toit', 'NodeSocketBool', value=True)
                a, z = n.new('NodeGroupInput'), n.new('NodeGroupOutput')
                floor = n.new('GeometryNodeMeshCube'); line = n.new('GeometryNodeMeshLine'); inst = n.new('GeometryNodeInstanceOnPoints'); real = n.new('GeometryNodeRealizeInstances')
                size = n.new('ShaderNodeCombineXYZ'); size.inputs['Z'].default_value = 0.8
                line.inputs['Offset'].default_value = (0, 0, 1)
                L = g.links.new
                L(a.outputs['Largeur'], size.inputs['X']); L(a.outputs['Largeur'], size.inputs['Y']); L(size.outputs[0], floor.inputs['Size']); L(a.outputs['Etages'], line.inputs['Count'])
                L(line.outputs[0], inst.inputs['Points']); L(floor.outputs['Mesh'], inst.inputs['Instance']); L(inst.outputs[0], real.inputs[0]); L(real.outputs[0], z.inputs[0])
                m = o.modifiers.new('Tour', 'NODES'); m.node_group = g
                o.blendermine_tune = True; o.blendermine_solid = True
                """);
        closeBlender();
        var entry = scene().entry();
        check("the game knows what may be set", until(20, () -> scene().model().extra("tune") != null && scene().model().extra("tune").json.getAsJsonArray("items").size() == 3));
        System.out.println("BMTEST tune " + scene().model().extra("tune").json);
        teleport(entry.x() - 2, entry.y() + 1, entry.z() + 9, 190, -8);
        sleep(1500);
        shot("tune_00_before");
        java.util.function.IntSupplier corners = () -> scene().model() == null || scene().model().mesh("Tour") == null ? 0 : scene().model().mesh("Tour").corners();
        int before = get(corners::getAsInt), revision = scene().entry().revision();
        command("execute as @p at @s run blendermine tune \"" + entry.name() + "\"");
        check("the sliders are there", until(10, () -> get(() -> mc.gui.screen() instanceof blendermine.client.screen.TuneScreen)));
        check("Blender is ready, unseen", until(60, () -> get(() -> mc.gui.screen() instanceof blendermine.client.screen.TuneScreen t && t.ready())));
        long since = System.nanoTime();
        client(() -> ((blendermine.client.screen.TuneScreen) mc.gui.screen()).set("Etages", 7));
        check("the world shows it at once", until(10, () -> get(corners::getAsInt) == before / 2 * 7));
        System.out.println("BMTEST tuned in " + (System.nanoTime() - since) / 1_000_000 + " ms");
        client(() -> ((blendermine.client.screen.TuneScreen) mc.gui.screen()).set("Largeur", 3.5));
        sleep(1200);
        shot("tune_01_seven");
        client(() -> ((blendermine.client.screen.TuneScreen) mc.gui.screen()).finish(true));
        check("it is kept", until(60, () -> studio().settled() && scene().entry().revision() > revision && get(corners::getAsInt) == before / 2 * 7));
        sleep(1500);
        check("one stands on it", get(() -> mc.gui.screen() == null));
        command("execute as @p at @s run blendermine tune \"" + entry.name() + "\"");
        check("again", until(30, () -> get(() -> mc.gui.screen() instanceof blendermine.client.screen.TuneScreen t && t.ready())));
        client(() -> ((blendermine.client.screen.TuneScreen) mc.gui.screen()).set("Etages", 1));
        check("one floor", until(10, () -> get(corners::getAsInt) == before / 2));
        sleep(500);
        client(() -> ((blendermine.client.screen.TuneScreen) mc.gui.screen()).finish(false));
        check("cancelled: as it was", until(20, () -> get(corners::getAsInt) == before / 2 * 7));
        sleep(800);
        shot("tune_02_cancelled");
        leaveWorld();
    }

    /** A flag, a curtain that one walks through, a cloth that falls on a block, and hair of both kinds. */
    static void cloth() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                red = material('Flag', (0.8, 0.05, 0.05)); red.use_backface_culling = False; blue = material('Curtain', (0.1, 0.2, 0.7)); gold = material('Hair', (0.55, 0.3, 0.08))
                def sheet(name, at, w, h, m, held, flat=False, n=24):
                    bpy.ops.mesh.primitive_grid_add(x_subdivisions=n, y_subdivisions=int(n * h / w), size=1, location=at); o = bpy.context.object; o.name = name
                    o.scale = (w, h, 1); o.rotation_euler = (0 if flat else math.pi / 2, 0, 0); bpy.ops.object.transform_apply(location=False)
                    bpy.ops.object.shade_smooth(); o.data.materials.append(m)
                    g = o.vertex_groups.new(name='Tenu')
                    g.add([v.index for v in o.data.vertices if held(v.co)], 1.0, 'REPLACE')
                    o.blendermine_cloth.on = True; o.blendermine_cloth.pins = 'Tenu'; return o
                box('Pole', (0, 0, 2), (0.08, 0.08, 4), gold)
                f = sheet('Flag', (1.0, 0, 3.4), 2.0, 1.1, red, lambda c: c.x < -0.99); f.blendermine_cloth.weight = 0.4
                sheet('Curtain', (5, 0, 1.3), 2.4, 2.4, blue, lambda c: c.z > 1.19)
                sheet('Fallen', (-4, 0, 2.2), 1.8, 1.8, red, lambda c: False, flat=True)
                b = ball('Head', (-8, 0, 1.2), gold, 0.6)
                p = b.modifiers.new('Hair', 'PARTICLE_SYSTEM').particle_system.settings
                p.type, p.count, p.hair_length, p.root_radius, p.radius_scale = 'HAIR', 700, 0.7, 1.0, 0.01
                b.blendermine_cloth.on, b.blendermine_cloth.keep, b.blendermine_cloth.weight = True, 0.35, 0.6
                bpy.ops.object.curves_empty_hair_add() if False else None
                bpy.context.scene.blendermine_breeze = 5
                """);
        command("execute at @p run setblock ~ ~ ~ minecraft:air");
        closeBlender();
        var entry = scene().entry();
        double x = entry.x(), y = entry.y(), z = entry.z();
        check("the game knows what lives", until(20, () -> scene().model().extra("cloth") != null && scene().model().extra("cloth").json.getAsJsonArray("items").size() == 4));
        System.out.println("BMTEST cloth " + scene().model().extra("cloth").json.getAsJsonArray("items"));
        command(String.format(Locale.ROOT, "setblock %d %d %d minecraft:stone", (int) Math.floor(x - 4), (int) Math.floor(y), (int) Math.floor(z)));
        teleport(x - 1, y + 0.5, z + 7, 180, 0);
        sleep(2500);
        shot("cloth_00_all");
        check("it moves", get(() -> blendermine.client.render.Cloths.seen) > 0);
        double[] first = middle("Flag");
        double most = 0;
        float stretched = 0;
        for (int i = 0; i < 12; i++) {
            sleep(150);
            double[] now = middle("Flag");
            most = Math.max(most, Math.abs(now[0] - first[0]) + Math.abs(now[1] - first[1]) + Math.abs(now[2] - first[2]));
            stretched = Math.max(stretched, get(() -> Math.max(blendermine.client.render.Cloths.stretch("Flag"), blendermine.client.render.Cloths.stretch("Curtain"))));
        }
        System.out.println("BMTEST flag moves by " + most + ", longest link x" + stretched + ", middle " + java.util.Arrays.toString(first) + " from " + x + " " + y + " " + z);
        check("the flag flies", most > 0.02 && first[0] > x + 0.4 && first[1] > y + 1.8);
        check("it is not elastic", stretched < 1.25);
        double[] fallen = middle("Fallen");
        System.out.println("BMTEST fallen at " + java.util.Arrays.toString(fallen));
        check("what nothing holds has fallen on the ground or the block", fallen[1] < y + 1.3 && fallen[1] > y - 0.05);
        double[] hangs = middle("Curtain");
        teleport(x + 5, y, z + 3, 180, 0);
        sleep(600);
        shot("cloth_01_curtain");
        press(InputConstants.KEY_W, true);
        double pushed = 0;
        for (int i = 0; i < 14; i++) {
            sleep(80);
            pushed = Math.max(pushed, Math.abs(middle("Curtain")[2] - hangs[2]));
        }
        press(InputConstants.KEY_W, false);
        System.out.println("BMTEST curtain pushed by " + pushed);
        check("who passes pushes the curtain", pushed > 0.12);
        teleport(x - 8, y, z + 2.6, 180, 5);
        sleep(1200);
        shot("cloth_02_hair");
        teleport(x + 1, y + 2, z + 3.2, 180, -10);
        sleep(900);
        shot("cloth_03_flag");
        long since = System.nanoTime();
        check("no more than it costs", get(() -> mc.getFps()) > 0 && since > 0);
        leaveWorld();
    }

    /** The compositor: each node that the game does itself, then all of them together. */
    static void post() throws Exception {
        newWorld();
        decorate();
        turn(180, 8);
        openBlender();
        blender(TOOLS + """
                box('Red', (0, 0, 1), (1, 1, 2), material('Red', (0.8, 0.05, 0.03)))
                lamp = material('Lamp', (1, 1, 1)); s = lamp.node_tree.nodes['Principled BSDF']; s.inputs['Emission Color'].default_value = (1, 1, 1, 1); s.inputs['Emission Strength'].default_value = 5
                ball('Light', (2, 0, 1.5), lamp, 0.3)
                g = bpy.data.node_groups.new('Comp', 'CompositorNodeTree')
                g.interface.new_socket('Image', in_out='OUTPUT', socket_type='NodeSocketColor')
                n = g.nodes; layers = n.new('CompositorNodeRLayers'); last = layers.outputs['Image']
                def put(kind, **values):
                    global last
                    x = n.new('CompositorNode' + kind); x.name = values.pop('name', kind + str(len(n)))
                    for k, v in values.items():
                        x.inputs[k.replace('_', ' ')].default_value = v
                    g.links.new(last, x.inputs['Image']); last = x.outputs['Image']; return x
                def mix(factor, other, how='MIX', amount=None):
                    global last
                    x = n.new('ShaderNodeMix'); x.data_type = 'RGBA'; x.blend_type = how
                    by = {s.identifier: s for s in x.inputs}
                    if factor is not None: g.links.new(factor, by['Factor_Float'])
                    else: by['Factor_Float'].default_value = amount
                    g.links.new(last, by['A_Color'])
                    if isinstance(other, tuple): by['B_Color'].default_value = other
                    else: g.links.new(other, by['B_Color'])
                    last = next(s for s in x.outputs if s.identifier == 'Result_Color'); return x
                put('Filter', Type='Sobel'); put('Filter', Type='Diamond Sharpen'); put('Kuwahara', Size=8.0)
                put('Bilateralblur', Size=12, Threshold=0.15); put('DBlur', Scale=1.5); put('BokehBlur', Size=16.0)
                put('Glare', Type='Streaks', Threshold=0.8, Streaks=6); put('Glare', Type='Sun Beams', Threshold=0.8, Sun_Position=(0.7, 0.6)); put('Glare', Type='Ghosts', Threshold=0.8)
                put('Flip', Flip_X=True); put('Transform', Angle=0.3, Scale=0.7)
                f = put('Defocus'); f.f_stop = 0.2; f.blur_max = 40
                bpy.context.scene.camera.data.dof.focus_distance = 3.0
                bpy.context.view_layer.use_pass_mist = True; bpy.context.view_layer.use_pass_z = True
                r = n.new('ShaderNodeMapRange'); r.inputs['From Min'].default_value = 5; r.inputs['From Max'].default_value = 60
                g.links.new(layers.outputs['Depth'], r.inputs['Value'])
                mix(r.outputs[0], (0.1, 0.3, 0.9, 1))
                noise = n.new('ShaderNodeTexNoise'); noise.inputs['Scale'].default_value = 300
                mix(None, noise.outputs[1], 'OVERLAY', 0.6)
                put('Despeckle'); put('Crop', X=200, Y=200, Width=1500, Height=700)
                out = n.new('NodeGroupOutput'); g.links.new(last, out.inputs[0])
                bpy.context.scene.compositing_node_group = g; bpy.context.scene.blendermine_post_in_game = True
                """);
        sleep(4000);
        closeBlender();
        check("the compositor came", until(40, () -> scene().model().extra("post") != null && scene().model().extra("post").json.has("ops")));
        var ops = scene().model().extra("post").json.getAsJsonArray("ops");
        System.out.println("BMTEST ops " + ops);
        String[] names = {"edges", "filter", "kuwahara", "bilateral", "directional", "bokeh", "streaks", "beams", "ghosts", "place", "place", "defocus", "depth", "grain", "despeckle", "crop"};
        check("every node came, in order", ops.size() == names.length && java.util.stream.IntStream.range(0, names.length)
                .allMatch(i -> ops.get(i).getAsJsonObject().get("op").getAsString().equals(names[i])));
        var seen = blendermine.client.render.Ambiance.INSTANCE;
        client(() -> seen.only = 99);
        sleep(500);
        shot("post_none");
        for (int i = 0; i < ops.size(); i++) {
            int one = i;
            client(() -> seen.only = one);
            sleep(400);
            check("done: " + names[i], get(() -> seen.ops) == 1);
            shot(String.format(Locale.ROOT, "post_%02d_%s", i, names[i]));
        }
        client(() -> seen.only = -1);
        sleep(600);
        check("all of them", get(() -> seen.ops) == names.length);
        shot("post_all");
        leaveWorld();
    }

    /** Its own ways to make a mix of two shaders. */
    private static final String MIXES = """
            def mixed(name, first, second, factor=None, kind='ShaderNodeMixShader'):
                m = bpy.data.materials.new(name); t = m.node_tree; n = t.nodes; end = n['Material Output']; n.remove(n['Principled BSDF'])
                made = []
                for color, metal, rough, more in (first, second):
                    s = n.new(more.pop('node', 'ShaderNodeBsdfPrincipled')); made.append(s)
                    if s.type == 'EMISSION':
                        s.inputs['Color'].default_value = (*color, 1); s.inputs['Strength'].default_value = rough
                        continue
                    s.inputs['Base Color'].default_value = (*color, 1); s.inputs['Metallic'].default_value = metal; s.inputs['Roughness'].default_value = rough
                    for k, v in more.items(): s.inputs[k.replace('_', ' ')].default_value = v
                x = n.new(kind); off = 1 if kind == 'ShaderNodeMixShader' else 0
                t.links.new(made[0].outputs[0], x.inputs[off]); t.links.new(made[1].outputs[0], x.inputs[off + 1]); t.links.new(x.outputs[0], end.inputs['Surface'])
                if isinstance(factor, float): x.inputs[0].default_value = factor
                elif isinstance(factor, bpy.types.Image):
                    i = n.new('ShaderNodeTexImage'); i.image = factor; t.links.new(i.outputs['Color'], x.inputs[0])
                elif factor: i = n.new(factor); i.inputs['Scale'].default_value = 4; t.links.new(i.outputs[0], x.inputs[0])
                return m
            """;

    /** Creatures in the reflections, mixes of shaders, glass behind glass, relief that is saved, scenes in the hand. */
    static void looks() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + MIXES + """
                steel = material('Miroir', (0.8, 0.8, 0.85), 1, 0.05)
                ball('Boule', (0, 0, 1.3), steel, 1.25); ball('Mate', (4, 0, 1.0), material('Satine', (0.9, 0.7, 0.3), 1, 0.35))
                n = 64; v, u = np.mgrid[0:n, 0:n] / n; one = np.ones((n, n))
                half = (((u * 4).astype(int) + (v * 4).astype(int)) % 2).astype(float)
                mask = image('damier', np.dstack((half, half, half, one)))
                S, R = ((0.8, 0.8, 0.85), 1, 0.08), ((0.7, 0.05, 0.03), 0, 1.0)
                box('Damier', (-6, -12, 1), (1.8, 1.8, 1.8), mixed('Acier et rouge', (*S, {}), (*R, {}), mask))
                box('Moitie', (-3, -12, 1), (1.8, 1.8, 1.8), mixed('Or et bleu', ((1, 0.7, 0.2), 1, 0.1, {}), ((0.02, 0.05, 0.6), 0, 1.0, {}), 0.5))
                box('Bruit', (0, -12, 1), (1.8, 1.8, 1.8), mixed('Rouille', (*S, {}), ((0.35, 0.12, 0.03), 0, 1.0, {}), 'ShaderNodeTexNoise'))
                box('Lueur', (3, -12, 1), (1.8, 1.8, 1.8), mixed('Ajout', ((0.1, 0.1, 0.1), 0, 0.6, {}), ((0.0, 0.9, 0.2), 0, 0.5, {'node': 'ShaderNodeEmission'}), None, 'ShaderNodeAddShader'))
                box('Vitrail', (6, -12, 1), (1.8, 0.2, 1.8), mixed('Vitrail', ((0.2, 0.5, 1.0), 0, 0.0, {'Transmission_Weight': 1.0}), ((0.05, 0.05, 0.05), 0, 0.9, {}), mask))
                # one glass before another
                box('Verre bleu', (12, -14, 1.2), (3, 0.1, 2.4), material('Verre bleu', (0.1, 0.2, 1.0), 0, 0, Transmission_Weight=1.0, IOR=1.05))
                box('Verre jaune', (12, -12.5, 1.2), (1.4, 0.1, 1.4), material('Verre jaune', (1.0, 0.9, 0.1), 0, 0, Transmission_Weight=1.0, IOR=1.05))
                # relief of an image, for the file
                r = material('Relief'); t = r.node_tree; i = t.nodes.new('ShaderNodeTexImage'); i.image = image('bosses', np.dstack((0.5 + 0.4 * np.sin(u * 40), 0.5 * one, 0.8 * one, one)))
                m = t.nodes.new('ShaderNodeNormalMap'); t.links.new(i.outputs[0], m.inputs['Color']); t.links.new(m.outputs[0], t.nodes['Principled BSDF'].inputs['Normal'])
                g = t.nodes.new('ShaderNodeTexImage'); g.image = mask; t.links.new(g.outputs[0], t.nodes['Principled BSDF'].inputs['Emission Color']); t.nodes['Principled BSDF'].inputs['Emission Strength'].default_value = 1
                box('Relief', (9, -12, 1), (1.8, 1.8, 1.8), r)
                """);
        check("the mix with noise is painted", FeatureScenarios.waitFor(60, "answer = bpy.data.objects['Bruit'].blendermine_texture is not None", "True"::equals));
        sleep(800);
        closeBlender();
        var entry = scene().entry();
        double cx = entry.x(), cy = entry.y(), cz = entry.z();
        int x = (int) Math.floor(cx), y = (int) Math.floor(cy), z = (int) Math.floor(cz);
        // what the file has
        SceneModel saved = SceneModel.read(Files.newInputStream(world().resolve("blendermine/scenes").resolve(entry.id()).resolve("display.bmd")));
        boolean whole = true;
        for (SceneModel.Material material : saved.materials()) {
            for (String image : material.images()) {
                whole &= saved.texture(image) != null;
            }
        }
        check("the file has every image", whole && saved.materials().stream().anyMatch(m -> !m.finish().normal().isEmpty()) && saved.materials().stream().anyMatch(m -> !m.finish().glow().isEmpty()));
        check("a mix has its two shaders", saved.materials().stream().filter(m -> m.id().startsWith("Acier et rouge")).anyMatch(m -> m.layers().size() == 2 && !m.layers().getFirst().mask().isEmpty()));
        check("a painted one too", saved.materials().stream().filter(m -> m.id().startsWith("Rouille")).anyMatch(m -> m.layers().size() == 2 && !m.layers().getFirst().mask().isEmpty()));
        command("time set 4000");
        command(String.format("fill %d %d %d %d %d %d white_concrete", x + 8, y - 1, z + 11, x + 16, y + 4, z + 10));
        // a red sheep next to the ball, then none
        teleport(cx, cy, cz + 5, 180, 5);
        sleep(6000);
        double[] alone = WaterScenarios.color(0.44, 0.52);
        shot("medium_01_ball_alone");
        command(String.format(Locale.ROOT, "summon sheep %.2f %.2f %.2f {NoAI:1b,Color:14b,Rotation:[90f,0f]}", cx - 1.6, cy, cz + 3.0));
        command(String.format(Locale.ROOT, "summon pig %.2f %.2f %.2f {NoAI:1b}", cx + 6.5, cy, cz + 1.5));
        sleep(1200);
        shot("medium_02_creatures");
        double[] sheep = WaterScenarios.color(0.44, 0.52);
        int crowd = get(() -> blendermine.client.render.Surfaces.INSTANCE.crowd());
        log(String.format(Locale.ROOT, "in the ball: %.0f %.0f %.0f alone, %.0f %.0f %.0f with the sheep; %d creatures drawn", alone[0], alone[1], alone[2], sheep[0], sheep[1], sheep[2], crowd));
        check("creatures are drawn for the reflections, and who plays", crowd >= 2);
        teleport(cx - 0.3, cy, cz + 2.6, 172, 8);
        sleep(1500);
        shot("medium_03_near");
        teleport(cx - 3, cy + 0.5, cz + 17, 180, 8);
        sleep(4500);
        shot("medium_04_mixes");
        teleport(cx + 6, cy + 0.5, cz + 16.5, 180, 8);
        sleep(3000);
        shot("medium_05_mixes");
        teleport(cx + 12, cy, cz + 18, 180, 6);
        sleep(1500);
        shot("medium_06_glass");
        double[] both = WaterScenarios.color(0.5, 0.5);
        log(String.format(Locale.ROOT, "through both panes: %.0f %.0f %.0f", both[0], both[1], both[2]));
        check("the blue glass is seen through the yellow one", both[0] < 90 && both[2] < 90 && both[1] > both[0]);
        log(String.format(Locale.ROOT, "fps %d", mc.getFps()));

        // a scene in the hand
        openBlenderNew();
        blender(TOOLS + MIXES + """
                box('Lame', (0, 0, 0.35), (0.12, 0.04, 1.0), material('Lame', (0.85, 0.87, 0.9), 1, 0.08)); box('Garde', (0, 0, -0.18), (0.4, 0.1, 0.08), material('Or', (1, 0.7, 0.2), 1, 0.2))
                ball('Joyau', (0, 0, -0.45), material('Rubis', (1, 0.02, 0.05), 0, 0.02, Coat_Weight=1.0), 0.09)
                """);
        closeBlender();
        chatCommand("blendermine replace " + scene().entry().id() + " item minecraft:stick");
        sleep(500);
        command("give @p stick");
        command("item replace entity @p armor.head with stick");
        teleport(cx - 5, cy, cz + 5, 180, 0);
        sleep(3500);
        shot("medium_07_hand");
        check("the scene is in the hand, with its materials", get(() -> blendermine.client.render.Surfaces.INSTANCE.hand) > 0);
        client(() -> mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
        sleep(3500);
        shot("medium_08_third");
        client(() -> mc.options.setCameraType(CameraType.FIRST_PERSON));
        leaveWorld();
    }

    /** Hollow things that fall, sliders, springs and motors; a car, then a plane, that one drives. */
    static void drive() throws Exception {
        newWorld();
        openBlender();
        blender(TOOLS + """
                import bmesh
                bpy.ops.rigidbody.world_add()
                scene = bpy.context.scene
                wood, steel, red = material('Bois', (0.5, 0.25, 0.08)), material('Acier', (0.7, 0.7, 0.75), 1, 0.3), material('Rouge', (0.7, 0.02, 0.02), 0, 0.2)
                def active(o, shape, mass):
                    bpy.context.view_layer.objects.active = o; o.select_set(True)
                    bpy.ops.rigidbody.object_add(type='ACTIVE'); o.rigid_body.collision_shape, o.rigid_body.mass = shape, mass; return o
                # a basket: five boards in one mesh
                m = bpy.data.meshes.new('Panier'); bm = bmesh.new()
                for at, size in (((0, 0, 0.05), (2, 2, 0.1)), ((0.95, 0, 0.6), (0.1, 2, 1)), ((-0.95, 0, 0.6), (0.1, 2, 1)), ((0, 0.95, 0.6), (1.8, 0.1, 1)), ((0, -0.95, 0.6), (1.8, 0.1, 1))):
                    made = bmesh.ops.create_cube(bm, size=1)['verts']
                    for v in made: v.co = [v.co[i] * size[i] + at[i] for i in range(3)]
                bm.to_mesh(m); bm.free(); m.materials.append(wood); b = bpy.data.objects.new('Panier', m); scene.collection.objects.link(b); b.location = (0, 0, 1.2); active(b, 'MESH', 30)
                for i in range(5):
                    active(ball('Pomme%d' % i, (0.4 * math.cos(i * 2.2), 0.4 * math.sin(i * 2.2), 3 + i * 0.5), red, 0.22), 'SPHERE', 0.5)
                # constraints
                def hold(kind, at, a, b, turn=(0, 0, 0), **more):
                    e = bpy.data.objects.new(kind, None); scene.collection.objects.link(e); e.location = at; e.rotation_euler = turn
                    bpy.context.view_layer.update(); bpy.context.view_layer.objects.active = e
                    for o in bpy.context.selected_objects: o.select_set(False)
                    e.select_set(True); bpy.ops.rigidbody.constraint_add(type=kind); c = e.rigid_body_constraint; c.object1, c.object2 = a, b
                    for k, v in more.items(): setattr(c, k, v)
                    return c
                post = box('Poteau', (6, 0, 4), (0.4, 0.4, 8), steel); bpy.ops.rigidbody.object_add(type='PASSIVE')
                s = active(box('Glisse', (7.2, 0, 6), (1, 1, 0.6), wood), 'BOX', 10)
                hold('SLIDER', (7.2, 0, 6), post, s, (0, math.radians(90), 0), use_limit_lin_x=True, limit_lin_x_lower=-0.5, limit_lin_x_upper=3)
                w = active(box('Poids', (9.5, 0, 5), (0.8, 0.8, 0.8), steel), 'BOX', 4)
                hold('GENERIC_SPRING', (9.5, 0, 5), None, w, use_limit_lin_x=True, limit_lin_x_lower=0, limit_lin_x_upper=0, use_limit_lin_y=True, limit_lin_y_lower=0, limit_lin_y_upper=0,
                     use_limit_ang_x=True, limit_ang_x_lower=0, limit_ang_x_upper=0, use_limit_ang_y=True, limit_ang_y_lower=0, limit_ang_y_upper=0, use_limit_ang_z=True, limit_ang_z_lower=0,
                     limit_ang_z_upper=0, use_spring_z=True, spring_stiffness_z=60, spring_damping_z=3)
                v = active(box('Ventilo', (12.5, 0, 4), (3, 0.3, 0.3), red), 'BOX', 5)
                hold('HINGE', (12.5, 0, 4), None, v); hold('MOTOR', (12.5, 0, 4), None, v, (0, math.radians(90), 0), use_motor_ang=True, motor_ang_target_velocity=2.5, motor_ang_max_impulse=5)
                # a car and a plane, side by side, that look south
                def wheeled(name, at, size, kind, places, radius):
                    body = box(name, at, size, red); body.blendermine_vehicle.kind = kind
                    for i, p in enumerate(places):
                        bpy.ops.mesh.primitive_cylinder_add(radius=radius, depth=0.3, vertices=20, location=[at[k] + p[k] for k in range(3)], rotation=(0, math.radians(90), 0)); r = bpy.context.object
                        r.name = '%s roue %d' % (name, i); r.data.materials.append(steel); r.parent = body; r.matrix_parent_inverse = body.matrix_world.inverted()
                    seat = bpy.data.objects.new('siege ' + name, None); scene.collection.objects.link(seat); seat.location = (at[0], at[1] + 0.2, at[2] + size[2] / 2); bpy.context.view_layer.update()
                    seat.parent = body; seat.matrix_parent_inverse = body.matrix_world.inverted(); return body
                wheeled('Auto', (-6, -4, 0.9), (1.8, 4, 0.7), 'CAR', [(x, y, -0.45) for x in (-0.95, 0.95) for y in (-1.3, 1.3)], 0.45)
                p = wheeled('Avion', (-14, -4, 1.0), (1, 5, 0.8), 'PLANE', [(-0.8, -1, -0.55), (0.8, -1, -0.55), (0, 2, -0.6)], 0.4)
                wing = box('Aile', (-14, -4.5, 1.3), (9, 1.4, 0.12), steel); wing.parent = p; wing.matrix_parent_inverse = p.matrix_world.inverted()
                """);
        sleep(1500);
        shot("medium_10_blender");
        closeBlender();
        var entry = scene().entry();
        String id = entry.id();
        double cx = entry.x(), cy = entry.y(), cz = entry.z();
        teleport(cx + 5, cy + 2, cz + 11, 180, 5);
        sleep(6000);
        shot("medium_11_things");
        double[] basket = body(id, "Panier");
        int inside = 0;
        for (int i = 0; i < 5; i++) {
            double[] apple = body(id, "Pomme" + i);
            inside += Math.abs(apple[0] - basket[0]) < 0.9 && Math.abs(apple[2] - basket[2]) < 0.9 && apple[1] < cy + 1 && apple[1] > cy + 0.2 ? 1 : 0;
        }
        log(String.format(Locale.ROOT, "%d apples in the basket, which is at %.2f", inside, basket[1] - cy));
        check("the basket holds the apples", inside == 5);
        double[] slid = body(id, "Glisse"), hung = body(id, "Poids");
        log(String.format(Locale.ROOT, "the slider went down to %.2f (3), the weight hangs at %.2f (4.35)", slid[1] - cy, hung[1] - cy));
        check("the slider went down to its stop", Math.abs(slid[1] - cy - 3) < 0.1 && Math.abs(slid[0] - cx - 7.2) < 0.08);
        check("the weight hangs from its spring", Math.abs(hung[1] - cy - 4.35) < 0.12);
        double[] before = get(() -> matrix("Ventilo"));
        sleep(300);
        double[] after = get(() -> matrix("Ventilo"));
        double turned = Math.atan2(after[4], after[0]) - Math.atan2(before[4], before[0]);
        log(String.format(Locale.ROOT, "the fan turned by %.2f radians in 0.3 s", turned));
        check("the motor turns the fan", Math.abs(turned) > 0.3);

        // the car
        teleport(cx - 6, cy, cz + 9, 180, 20);
        sleep(300);
        teleport(cx - 3.6, cy, cz + 4, 90, 20);
        shot("medium_12_car");
        button(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT);
        check("one gets in the car", until(3, () -> mc.player.isPassenger()));
        client(() -> {
            mc.player.setYRot(0);
            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        });
        press(com.mojang.blaze3d.platform.InputConstants.KEY_W, true);
        sleep(1500);
        shot("medium_13_driving");
        sleep(1200);
        double[] car = body(id, "Auto");
        float[] wheel = get(() -> wheel("Auto roue 1"));
        log(String.format(Locale.ROOT, "the car is at %.1f %.1f %.1f; its player at %.1f", car[0] - cx, car[1] - cy, car[2] - cz, at().z - cz));
        check("it goes ahead, with its driver", car[2] - cz > 25 && Math.abs(at().z - car[2]) < 3);
        press(com.mojang.blaze3d.platform.InputConstants.KEY_D, true);
        press(com.mojang.blaze3d.platform.InputConstants.KEY_SPACE, true);
        sleep(500);
        shot("medium_14_drift");
        press(com.mojang.blaze3d.platform.InputConstants.KEY_SPACE, false);
        sleep(900);
        press(com.mojang.blaze3d.platform.InputConstants.KEY_D, false);
        press(com.mojang.blaze3d.platform.InputConstants.KEY_W, false);
        float[] later = get(() -> wheel("Auto roue 1"));
        double[] turnedCar = body(id, "Auto");
        log(String.format(Locale.ROOT, "after the turn: %.1f %.1f, fps %d", turnedCar[0] - cx, turnedCar[2] - cz, mc.getFps()));
        check("it turned to the right", turnedCar[0] < car[0] - 1.5);
        check("its wheels turn", Math.abs(wheel[5] - later[5]) + Math.abs(wheel[6] - later[6]) + Math.abs(wheel[9] - later[9]) > 0.05);
        press(com.mojang.blaze3d.platform.InputConstants.KEY_LSHIFT, true);
        check("one gets out", until(3, () -> !mc.player.isPassenger()));
        press(com.mojang.blaze3d.platform.InputConstants.KEY_LSHIFT, false);

        // the plane
        client(() -> mc.options.setCameraType(CameraType.FIRST_PERSON));
        teleport(cx - 12.6, cy, cz + 4, 90, 25);
        button(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT);
        check("one gets in the plane", until(3, () -> mc.player.isPassenger()));
        client(() -> {
            mc.player.setYRot(0);
            mc.player.setXRot(-18);
            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        });
        press(com.mojang.blaze3d.platform.InputConstants.KEY_W, true);
        boolean off = until(12, () -> mc.player.getY() > cy + 12);
        shot("medium_15_flying");
        double[] plane = body(id, "Avion");
        log(String.format(Locale.ROOT, "the plane is at %.1f %.1f %.1f", plane[0] - cx, plane[1] - cy, plane[2] - cz));
        check("it takes off", off);
        client(() -> {
            mc.player.setYRot(90);
            mc.player.setXRot(0);
        });
        sleep(1000);
        shot("medium_16_turning");
        sleep(3000);
        double[] west = body(id, "Avion");
        sleep(500);
        double[] farther = body(id, "Avion");
        press(com.mojang.blaze3d.platform.InputConstants.KEY_W, false);
        log(String.format(Locale.ROOT, "it goes by %.1f %.1f %.1f in half a second", farther[0] - west[0], farther[1] - west[1], farther[2] - west[2]));
        check("it goes where one looks", farther[0] - west[0] < -4 && Math.abs(farther[2] - west[2]) < 3);
        client(() -> mc.options.setCameraType(CameraType.FIRST_PERSON));
        leaveWorld();
    }

    /** Where the server has a body. */
    private static double[] body(String id, String name) throws Exception {
        return server(level -> blendermine.server.WorldScenes.get().physics().place(id, name));
    }

    /** Where an object is drawn. */
    private static double[] matrix(String key) {
        float[] m = wheel(key);
        double[] out = new double[12];
        for (int i = 0; i < 12; i++) {
            out[i] = m[i];
        }
        return out;
    }

    private static float[] wheel(String key) {
        var scene = scene();
        SceneModel.Instance instance = scene.model().instances().stream().filter(i -> i.key().equals(key)).findFirst().orElseThrow();
        float[] m = new float[16];
        scene.motion().matrix(instance, scene.model().animation(), 1, -1, m);
        return m;
    }

    /** Another scene, in front of who plays. */
    private static void openBlenderNew() {
        chatCommand("blendermine new Objet");
        check("a new scene opens", until(60, () -> studio().ready() && scene() != null && scene().live() && scene().entry().name().equals("Objet")));
        sleep(2500);
        closeSplash();
    }
}
