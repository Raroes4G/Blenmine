package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.blender;
import static blendermine.client.test.WorldScenarios.closeBlender;
import static blendermine.client.test.WorldScenarios.openBlender;
import static blendermine.client.test.WorldScenarios.server;
import static blendermine.client.test.WorldScenarios.teleport;

import blendermine.client.render.GameView;
import blendermine.client.render.WaterRenderer;
import blendermine.core.water.Water.Key;
import blendermine.core.water.WaterState;
import blendermine.core.world.SceneEntry;
import blendermine.water.Waters;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** The water of Minecraft changed in the World tab: its look, its waves, its physics, its keyframes. */
final class WaterScenarios {
    private static final Minecraft mc = Minecraft.getInstance();
    private static int x, y, z;

    private WaterScenarios() {}

    /** The average colour of a part of the picture: red, green, blue, from 0 to 255. */
    static double[] color(double fx, double fy) {
        CompletableFuture<double[]> found = new CompletableFuture<>();
        client(() -> Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                double[] sum = new double[3];
                int n = 0;
                for (int dx = -30; dx <= 30; dx += 3) {
                    for (int dy = -20; dy <= 20; dy += 3) {
                        int argb = image.getPixel((int) (image.getWidth() * fx) + dx, (int) (image.getHeight() * fy) + dy);
                        sum[0] += argb >> 16 & 255;
                        sum[1] += argb >> 8 & 255;
                        sum[2] += argb & 255;
                        n++;
                    }
                }
                found.complete(new double[] {sum[0] / n, sum[1] / n, sum[2] / n});
            }
        }));
        return found.join();
    }

    /** How much two pictures, half a second apart, differ in the lower half. */
    private static double motion() {
        int[][] shots = new int[2][];
        for (int i = 0; i < 2; i++) {
            CompletableFuture<int[]> found = new CompletableFuture<>();
            client(() -> Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    int[] row = new int[400];
                    for (int k = 0; k < 400; k++) {
                        row[k] = image.getPixel(image.getWidth() * (5 + k % 20 * 4) / 100, image.getHeight() * (55 + k / 20 * 2 - 0) / 110) >> 8 & 255;
                    }
                    found.complete(row);
                }
            }));
            shots[i] = found.join();
            sleep(500);
        }
        double sum = 0;
        for (int k = 0; k < 400; k++) {
            sum += Math.abs(shots[0][k] - shots[1][k]);
        }
        return sum / 400;
    }

    /** A pool of 41 x 41 blocks and 8 deep next to the player, in the flat world. */
    private static void pool() throws Exception {
        newWorld();
        x = (int) Math.floor(get(() -> mc.player.getX()));
        y = (int) Math.floor(get(() -> mc.player.getY()));
        z = (int) Math.floor(get(() -> mc.player.getZ())) - 26;
        // the ground of the flat world is 4 thick: the pool goes up instead
        command("fill " + (x - 22) + " " + y + " " + (z - 22) + " " + (x + 22) + " " + (y + 7) + " " + (z + 22) + " minecraft:sandstone");
        command("fill " + (x - 20) + " " + y + " " + (z - 20) + " " + (x + 20) + " " + (y + 7) + " " + (z + 20) + " minecraft:water");
        command("fill " + (x - 20) + " " + y + " " + (z - 20) + " " + (x - 14) + " " + (y + 6) + " " + (z + 20) + " minecraft:sand");
        sleep(500);
        command("fill " + (x + 12) + " " + (y + 5) + " " + (z - 6) + " " + (x + 13) + " " + (y + 12) + " " + (z - 5) + " minecraft:red_wool");
        // what the player stands on
        for (int[] at : new int[][] {{0, 10, 24}, {-4, 8, 12}, {0, 13, 14}, {0, 10, 30}}) {
            command("setblock " + (x + at[0]) + " " + (y + at[1]) + " " + (z + at[2]) + " minecraft:barrier");
        }
        sleep(1500);
        y += 8; // over the water
    }

    private static void look(String shot) {
        sleep(1200);
        shot("water_" + shot);
    }

    private static WaterState state() {
        // asked anew: the world may be paused behind Blender
        return get(() -> Waters.at(Waters.states(studio(), mc.level.dimension().identifier().toString(), mc.level.getGameTime()), x, z));
    }

    private static double surface(double px, double pz) {
        return get(() -> {
            Waters.Surface surface = Waters.surface(mc.level, px, y - 0.5, pz);
            return surface == null ? Double.NaN : surface.y();
        });
    }

    private static Vec3 of(String tag) throws Exception {
        return server(level -> {
            for (Entity entity : level.getAllEntities()) {
                if (entity.entityTags().contains(tag)) {
                    return entity.position();
                }
            }
            return Vec3.ZERO;
        });
    }

    private static void set(String code) {
        openBlender();
        blender("import bpy\nw = scene_water = bpy.context.scene.world.blendermine_water\n" + code);
        sleep(1500);
        closeBlender();
        sleep(1500);
    }

    static void look() throws Exception {
        pool();
        teleport(x, y + 3, z + 24, 180, 22);
        look("01_minecraft");
        double[] before = color(0.5, 0.6);
        double still = motion();
        openBlender();
        blender("""
                import bpy
                bpy.data.objects['Cube'].location = (0, 8, 9)
                for area in window.screen.areas:
                    if area.type == 'PROPERTIES':
                        area.spaces.active.context = 'WORLD'
                        panel = area
                bpy.ops.blendermine.water_preset(preset='ocean')
                w = bpy.context.scene.world.blendermine_water
                w.wave_height = 1.0
                w.color_mix = 1.0
                """);
        sleep(2500);
        shot("water_02_panel");
        closeBlender();
        check("the world has it", state() != null && state().get(Key.WAVE_HEIGHT) == 1);
        look("03_ocean");
        int quads = get(() -> WaterRenderer.INSTANCE.quads); // between two pictures: it is counted while they are drawn
        check("drawn: " + quads, quads > 1000);
        double[] after = color(0.5, 0.6);
        double moving = motion();
        log(String.format(Locale.ROOT, "before %.0f %.0f %.0f, after %.0f %.0f %.0f; motion %.1f then %.1f", before[0], before[1], before[2], after[0], after[1], after[2], still, moving));
        check("another colour", Math.abs(before[0] - after[0]) + Math.abs(before[1] - after[1]) + Math.abs(before[2] - after[2]) > 25);
        check("waves move", moving > (get(blendermine.client.render.Shaders::active) ? 3 : still + 2)); // the water of a pack moves by itself
        log("fps " + mc.getFps());
        teleport(x, y - 3, z + 6, 180, -20);
        look("04_under");
        teleport(x - 4, y + 1, z + 12, 200, 10);
        look("05_near");
        for (String preset : new String[] {"minecraft", "lake", "storm", "tropical", "swamp", "toxic", "mercury", "frozen", "magic"}) {
            set("bpy.ops.blendermine.water_preset(preset='" + preset + "')");
            teleport(x, y + 3, z + 24, 180, 22);
            look("06_" + preset);
        }
        // as Minecraft draws it: nearly the same picture
        set("bpy.ops.blendermine.water_preset(preset='minecraft')");
        look("07_as_minecraft");
        double[] same = color(0.5, 0.6);
        log(String.format(Locale.ROOT, "minecraft %.0f %.0f %.0f, ours without realism %.0f %.0f %.0f", before[0], before[1], before[2], same[0], same[1], same[2]));
        check("without realism, the water of Minecraft (a shader pack has its own)", get(blendermine.client.render.Shaders::active) || Math.abs(before[0] - same[0]) < 14 && Math.abs(before[1] - same[1]) < 14 && Math.abs(before[2] - same[2]) < 14);
        // an image, then a material
        set("""
                image = bpy.data.images.new('Checks', 64, 64)
                image.generated_type = 'COLOR_GRID'
                w.realism = 0.3
                w.texture = image
                w.texture_scale = 4
                """);
        check("the image is there", state().water.texture.equals("Checks"));
        look("08_image");
        set("""
                m = bpy.data.materials.new('Brick water')
                m.use_nodes = True
                shader = next(n for n in m.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
                bricks = m.node_tree.nodes.new('ShaderNodeTexBrick')
                m.node_tree.links.new(bricks.outputs[0], shader.inputs['Base Color'])
                bricks.inputs['Color1'].default_value = (0.8, 0.05, 0.02, 1)
                shader.inputs['Roughness'].default_value = 0.3
                w.material = m
                bpy.ops.blendermine.water_paint()
                """);
        check("the material is there: " + state().water.texture, state().water.texture.startsWith("Minecraft water"));
        look("09_material");
        // only near the scene
        set("w.material = None\nw.source = 'MINECRAFT'\nbpy.ops.blendermine.water_preset(preset='toxic')\nw.area = 'RADIUS'\nw.radius = 18");
        SceneEntry entry = scene().entry();
        teleport(x, y + 6, z + 14, 180, 40);
        look("10_radius");
        check("not beyond", get(() -> Waters.at(mc.level, entry.x(), entry.z() - 20)) == null && get(() -> Waters.at(mc.level, entry.x(), entry.z() - 8)) != null);
        // off: Minecraft draws its water again
        set("w.enabled = False");
        teleport(x, y + 3, z + 24, 180, 22);
        look("11_off");
        double[] off = color(0.5, 0.6);
        check("the water of Minecraft is back", WaterRenderer.INSTANCE.quads == 0 && Math.abs(before[2] - off[2]) < 6);
        leaveWorld();
    }

    static void physics() throws Exception {
        pool();
        teleport(x, y + 3, z + 24, 180, 22);
        set("bpy.ops.blendermine.water_preset(preset='ocean')\nw.wave_height = 2.0\nw.wave_length = 14\nw.current = 0\nw.wave_push = 0");
        // boats go up and down with the surface
        command("summon minecraft:oak_boat " + x + " " + y + " " + z + " {Tags:[\"boat\"]}");
        sleep(2500);
        double low = 1e9, high = -1e9, off = 0;
        for (int i = 0; i < 60; i++) {
            Vec3 boat = of("boat");
            double there = surface(boat.x, boat.z);
            low = Math.min(low, boat.y);
            high = Math.max(high, boat.y);
            off = Math.max(off, Math.abs(boat.y - there));
            if (i == 20) {
                shot("water_20_boat");
            }
            sleep(100);
        }
        log(String.format(Locale.ROOT, "boat from %.2f to %.2f, at most %.2f from the surface", low, high, off));
        check("the boat rides the waves", high - low > 0.5 && off < 0.9);
        command("kill @e[tag=boat]");
        // a current takes things along +X of the scene
        set("w.wave_height = 0\nw.current = 4\nw.current_direction = 0");
        command("summon minecraft:pig " + (x - 8) + " " + (y - 1) + " " + z + " {Tags:[\"pig\"],NoAI:0b}");
        command("summon minecraft:item " + (x - 8) + " " + (y - 1) + " " + (z + 3) + " {Tags:[\"item\"],PickupDelay:32767,Item:{id:\"minecraft:apple\",count:1}}");
        sleep(4000);
        Vec3 pig = of("pig"), item = of("item");
        log(String.format(Locale.ROOT, "pig moved %.1f, item %.1f", pig.x - x + 8, item.x - x + 8));
        check("the current carries them", pig.x - x + 8 > 3 && item.x - x + 8 > 3);
        command("kill @e[type=!player]");
        // what swims sinks, or floats up
        set("w.current = 0\nw.buoyancy = 3");
        command("summon minecraft:item " + x + " " + (y - 6) + " " + z + " {Tags:[\"up\"],PickupDelay:32767,Item:{id:\"minecraft:apple\",count:1}}");
        sleep(2500);
        double up = of("up").y;
        check("it floats up: " + (up - y), up > y - 1.5);
        set("w.buoyancy = 0");
        sleep(3500);
        double down = of("up").y;
        check("it sinks: " + (down - y), down < y - 4);
        command("kill @e[type=!player]");
        // solid
        set("w.buoyancy = 1\nw.solid = True\nw.wave_height = 1");
        command("summon minecraft:cow " + x + " " + (y + 2) + " " + z + " {Tags:[\"cow\"],NoAI:0b}");
        sleep(2500);
        Vec3 cow = of("cow");
        double under = surface(cow.x, cow.z);
        check("it stands on the water: " + (cow.y - under), Math.abs(cow.y - under) < 0.35);
        shot("water_21_solid");
        command("gamemode survival @p");
        teleport(x + 2, y + 3, z + 2, 180, 20);
        sleep(2500);
        for (int i = 0; i < 12; i++) {
            log(get(() -> String.format(Locale.ROOT, "player at %.2f (%.1f %.1f), surface %.2f, ground %s, speed %.3f", mc.player.getY() - y, mc.player.getX() - x, mc.player.getZ() - z,
                    surface(mc.player.getX(), mc.player.getZ()) - y, mc.player.onGround(), mc.player.getDeltaMovement().y)));
            sleep(120);
        }
        double feet = get(() -> mc.player.getY()), there = surface(get(() -> mc.player.getX()), get(() -> mc.player.getZ()));
        check("and so does the player: " + (feet - there), Math.abs(feet - there) < 0.35 && get(() -> !mc.player.isInWater()));
        // damage, and breathing
        set("w.solid = False\nw.wave_height = 0\nw.damage = 2\nw.breathable = True\nw.buoyancy = 0");
        command("effect give @p minecraft:instant_health 1 10");
        teleport(x + 2, y - 5, z + 2, 180, 20);
        float health = get(() -> mc.player.getHealth());
        sleep(2500);
        log("health " + health + " -> " + get(() -> mc.player.getHealth()) + ", air " + get(() -> mc.player.getAirSupply()) + ", under " + get(() -> mc.player.isUnderWater()));
        check("it hurts", get(() -> mc.player.getHealth()) < health - 1);
        check("one breathes in it", get(() -> mc.player.getAirSupply()) >= get(() -> mc.player.getMaxAirSupply()) - 5 && get(() -> mc.player.isUnderWater()));
        command("gamemode creative @p");
        command("kill @e[type=!player]");
        // it does not spread, then it does
        teleport(x, y + 3, z + 30, 180, 22);
        set("w.damage = 0\nw.flow = 0");
        command("setblock " + (x + 24) + " " + (y + 1) + " " + z + " minecraft:stone");
        command("setblock " + (x + 24) + " " + (y + 2) + " " + z + " minecraft:water");
        sleep(2000);
        check("no spreading", server(level -> level.getFluidState(new net.minecraft.core.BlockPos(x + 25, y + 2, z)).isEmpty()));
        set("w.flow = 1");
        sleep(4000);
        check("it spreads again", !server(level -> level.getFluidState(new net.minecraft.core.BlockPos(x + 25, y + 2, z)).isEmpty()));
        leaveWorld();
    }

    /** The boat of this tag as the player sees it: x, y, z, how it leans along x and z, the height of the water there. */
    private static double[] seen(String tag) throws Exception {
        int id = server(level -> {
            for (Entity entity : level.getAllEntities()) {
                if (entity.entityTags().contains(tag)) {
                    return entity.getId();
                }
            }
            return -1;
        });
        return get(() -> {
            Entity boat = mc.level.getEntity(id);
            if (boat == null) {
                return new double[] {Double.NaN, 0, 0, 0, 0, 0};
            }
            double[] lean = ((blendermine.water.Leaning) boat).blendermine$lean(1);
            Waters.Surface surface = Waters.surface(mc.level, boat.getX(), boat.getY(), boat.getZ());
            return new double[] {boat.getX(), boat.getY(), boat.getZ(), lean[0], lean[1], surface == null ? Double.NaN : surface.y()};
        });
    }

    /** Waves take boats along, draw them, and make them lean; then a tsunami, with the player in the boat. */
    static void boats() throws Exception {
        pool();
        command("setblock " + x + " " + (y + 1) + " " + (z + 9) + " minecraft:barrier");
        teleport(x, y + 2, z + 9, 180, 15);
        String[] cases = {"w.wave_height = 0", "w.wave_height = 1.5", "w.wave_push = -3", "w.wave_push = 1\nimport math\nw.wave_direction = math.radians(90)"};
        for (int i = 0; i < cases.length; i++) {
            set((i == 0 ? "bpy.ops.blendermine.water_preset(preset='ocean')\nw.wave_length = 14\nw.wave_spread = 0\nbpy.data.objects['Cube'].location = (0, 0, 40)\n" : "") + cases[i]);
            command("kill @e[tag=boat]");
            command("summon minecraft:oak_boat " + x + " " + y + " " + z + " {Tags:[\"boat\"],Rotation:[" + (i == 2 ? 90 : 0) + "f,0f]}");
            sleep(1500);
            double[] from = seen("boat"), now = from;
            double lx = 0, lz = 0;
            for (int k = 0; k < 60; k++) {
                now = seen("boat");
                lx = Math.max(lx, Math.abs(now[3]));
                lz = Math.max(lz, Math.abs(now[4]));
                if (k % 15 == 7) {
                    shot("water_80_boat_" + i + "_" + k / 15);
                }
                sleep(100);
            }
            double dx = now[0] - from[0], dz = now[2] - from[2];
            log(String.format(Locale.ROOT, "%s: moved %.1f %.1f, leaned at most %.2f %.2f", cases[i].replace('\n', ';'), dx, dz, lx, lz));
            check("boat " + i, switch (i) {
                case 0 -> Math.abs(dx) + Math.abs(dz) < 0.3 && lx + lz < 0.01;
                case 1 -> dx > 1.5 && Math.abs(dz) < 1 && lx > 0.15 && lz < 0.2; // it ends next to the shore
                case 2 -> dx < -1.5 && lx > 0.15;
                default -> dz < -1.5 && lz > 0.1 && lx < 0.1; // north is Y in Blender
            });
        }
        leaveWorld();
    }

    static void tsunami() throws Exception {
        newWorld(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL);
        net.minecraft.core.BlockPos place = server(level -> {
            for (int far = 0; far < 160; far++) { // no land for 250 blocks around
                for (int turn = 0; turn < Math.max(1, far * 4); turn++) {
                    double angle = turn * Math.PI * 2 / Math.max(1, far * 4);
                    int px = (int) (Math.cos(angle) * far * 64), pz = (int) (Math.sin(angle) * far * 64);
                    boolean sea = true;
                    for (int dx = -250; dx <= 250 && sea; dx += 50) {
                        for (int dz = -250; dz <= 250 && sea; dz += 50) {
                            sea = level.getUncachedNoiseBiome(px + dx >> 2, 15, pz + dz >> 2).is(net.minecraft.tags.BiomeTags.IS_DEEP_OCEAN);
                        }
                    }
                    if (sea) {
                        return new net.minecraft.core.BlockPos(px, 63, pz);
                    }
                }
            }
            return net.minecraft.core.BlockPos.ZERO;
        });
        x = place.getX();
        z = place.getZ();
        y = 64;
        command("gamemode spectator @p");
        teleport(x, y + 3, z, 0, 8);
        sleep(20000);
        set("bpy.ops.blendermine.water_preset(preset='tsunami')");
        check("as high as asked", state() != null && state().get(Key.WAVE_HEIGHT) == 35);
        sleep(6000);
        teleport(x, y + 30, z, 270, 15);
        for (int i = 0; i < 4; i++) {
            shot("water_81_tsunami_" + i);
            sleep(1500);
        }
        command("gamemode survival @p");
        command("summon minecraft:oak_boat " + x + " " + (y + 25) + " " + z + " {Tags:[\"boat\"],Rotation:[270f,0f]}");
        sleep(200);
        command("ride @p mount @e[tag=boat,limit=1]");
        sleep(6000);
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK));
        double low = 1e9, high = -1e9, off = 0, lean = 0;
        int lost = 0;
        double[] from = seen("boat"), now = from, apart = new double[250];
        for (int i = 0; i < 250; i++) {
            now = seen("boat");
            low = Math.min(low, now[1]);
            high = Math.max(high, now[1]);
            off = Math.max(off, Math.abs(now[1] - now[5]));
            apart[i] = Math.abs(now[1] - now[5]);
            lean = Math.max(lean, Math.hypot(now[3], now[4]));
            if (get(() -> mc.player.getVehicle() == null)) {
                lost++;
            }
            if (i % 30 == 10) {
                shot("water_82_ride_" + i / 30);
            }
            sleep(100);
        }
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON));
        look("83_first_person");
        log(String.format(Locale.ROOT, "boat from %.1f to %.1f, at most %.2f from the surface, leaned %.2f, moved %.1f %.1f, out of it %d times, health %.0f, fps %d", low, high, off, lean,
                now[0] - from[0], now[2] - from[2], lost, get(() -> mc.player.getHealth()), mc.getFps()));
        java.util.Arrays.sort(apart);
        log(String.format(Locale.ROOT, "from the surface: half of the time %.2f, nine times out of ten %.2f, then %.2f", apart[125], apart[225], apart[247]));
        check("it goes up and down the whole wave", high - low > 14);
        log(String.format(Locale.ROOT, "floods worked out %d times, the game held for %.1f ms at most", blendermine.water.Deluges.worked, blendermine.water.Deluges.longest));
        check("on the surface", apart[247] < 1.8); // more when the game is slow
        check("nobody falls out", lost == 0);
        check("carried", now[0] - from[0] > 25);
        check("leans", lean > 0.15);
        command("ride @p dismount");
        command("gamemode creative @p");
        // beyond anything: still drawn, still no error
        set("w.wave_height = 400\nw.wave_length = 1500");
        check("400 blocks", state().get(Key.WAVE_HEIGHT) == 400 && state().get(Key.WAVE_LENGTH) == 1500);
        sleep(3000);
        double there = surface(x, z);
        log("the surface is at " + there);
        command("gamemode spectator @p");
        teleport(x, 250, z, 270, 25);
        for (int i = 0; i < 3; i++) {
            look("84_giant_" + i);
        }
        check("drawn", WaterRenderer.INSTANCE.quads > 500);
        leaveWorld();
    }

    /** What the flood is at a place: its height over the ground now, or NaN; on the side of the server or not. */
    private static double flooded(int px, int ground, int pz, boolean there) throws Exception {
        if (there) {
            return server(level -> {
                momentThere = level.getGameTime() + 1;
                Waters.Surface surface = Waters.surface(level, px + 0.5, ground + 0.1, pz + 0.5);
                return surface == null ? Double.NaN : surface.y() - ground;
            });
        }
        return get(() -> {
            momentHere = mc.level.getGameTime() + 2;
            Waters.Surface surface = Waters.surface(mc.level, px + 0.5, ground + 0.1, pz + 0.5);
            return surface == null ? Double.NaN : surface.y() - ground;
        });
    }

    /** The moment of the waves the last answer of {@link #flooded} was about, on the client and on the server. */
    private static volatile long momentHere, momentThere;

    /** A tsunami on a real coast: over the land, with what is there; and nothing of it left after. */
    static void flood() throws Exception {
        newWorld(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL);
        int[] coast = server(level -> {
            for (int far = 0; far < 120; far++) {
                for (int turn = 0; turn < Math.max(1, far * 5); turn++) {
                    double angle = turn * Math.PI * 2 / Math.max(1, far * 5);
                    int px = (int) (Math.cos(angle) * far * 48), pz = (int) (Math.sin(angle) * far * 48);
                    if (!level.getUncachedNoiseBiome(px >> 2, 16, pz >> 2).is(net.minecraft.world.level.biome.Biomes.BEACH)) {
                        continue;
                    }
                    for (int[] way : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) { // where the sea is
                        boolean fits = true;
                        for (int k = 40; k <= 200 && fits; k += 20) {
                            fits = level.getUncachedNoiseBiome(px + way[0] * k >> 2, 16, pz + way[1] * k >> 2).is(net.minecraft.tags.BiomeTags.IS_OCEAN);
                        }
                        for (int k = 30; k <= 90 && fits; k += 20) {
                            fits = level.getUncachedNoiseBiome(px - way[0] * k >> 2, 16, pz - way[1] * k >> 2).is(net.minecraft.world.level.biome.Biomes.PLAINS);
                        }
                        if (fits) {
                            return new int[] {px, pz, way[0], way[1]};
                        }
                    }
                }
            }
            return null;
        });
        check("a coast", coast != null);
        x = coast[0];
        z = coast[1];
        y = 64;
        int sx = coast[2], sz = coast[3]; // to the sea
        log("coast at " + x + " " + z + ", the sea is to " + sx + " " + sz);
        command("gamemode spectator @p");
        float toLand = (float) Math.toDegrees(Math.atan2(sx, -sz));
        teleport(x + sx * 45, y + 40, z + sz * 45, toLand, 35);
        sleep(25000);
        shot("water_90_coast");
        // the waves come from the sea; x, y of Blender are x, -z here
        double way = Math.toDegrees(Math.atan2(sz, -sx));
        set("import math\nbpy.ops.blendermine.water_preset(preset='tsunami')\nw.wave_direction = math.radians(" + way + ")\nw.wave_spread = 0\nw.flood = 0");
        blendermine.core.water.Flood.Tile[] tile = new blendermine.core.water.Flood.Tile[1];
        check("how far the sea is", until(30, () -> get(() -> {
            blendermine.water.Shores shores = Waters.shores(mc.level);
            tile[0] = shores.at(mc.level, x, z);
            return tile[0] != null && !tile[0].empty();
        })));
        for (int i = 0; i < 18; i++) { // one a tick
            int px = x + (i % 3 - 1) * 64, pz = z + (i / 3 % 3 - 1) * 64;
            client(() -> Waters.shores(mc.level).at(mc.level, px, pz));
            sleep(110);
        }
        get(() -> { // a map of it
            for (int dz = -60; dz <= 60; dz += 12) {
                StringBuilder row = new StringBuilder();
                for (int dx = -60; dx <= 120; dx += 10) {
                    blendermine.core.water.Flood.Tile one = Waters.shores(mc.level).known(x + dx, z + dz);
                    row.append(String.format(Locale.ROOT, " %4.0f/%d", one == null ? -9.0 : one.distance(Math.floorMod(x + dx, 64) + 0.5, Math.floorMod(z + dz, 64) + 0.5),
                            mc.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x + dx, z + dz)));
                }
                log(row.toString());
            }
            return null;
        });
        // dry land, some way from the sea
        int[] spot = get(() -> {
            int[] best = null;
            double wanted = 1e9;
            for (int dx = -60; dx <= 60; dx += 2) {
                for (int dz = -60; dz <= 60; dz += 2) {
                    int px = x + dx, pz = z + dz;
                    blendermine.core.water.Flood.Tile one = Waters.shores(mc.level).known(px, pz);
                    int ground = mc.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, px, pz);
                    if (one == null || ground < 65 || ground > 69 || !mc.level.getFluidState(new net.minecraft.core.BlockPos(px, ground - 1, pz)).isEmpty()) {
                        continue;
                    }
                    double far = one.distance(Math.floorMod(px, 64) + 0.5, Math.floorMod(pz, 64) + 0.5);
                    if (far > 0 && Math.abs(far - 34) < wanted) {
                        wanted = Math.abs(far - 34);
                        best = new int[] {px, ground, pz, (int) far};
                    }
                }
            }
            return best;
        });
        check("dry land near it", spot != null);
        log("dry land at " + spot[0] + " " + spot[1] + " " + spot[2] + ", " + spot[3] + " blocks from the sea");
        double most = 0;
        for (int i = 0; i < 60; i++) {
            most = Math.max(most, Double.isNaN(flooded(spot[0], spot[1], spot[2], false)) ? 0 : 1);
            sleep(150);
        }
        check("without flood, it stays dry", most == 0);
        shot("water_91_no_flood");
        set("w.flood = 96");
        sleep(6000);
        command("summon minecraft:pig " + spot[0] + " " + spot[1] + " " + spot[2] + " {Tags:[\"pig\"],NoAI:0b}");
        teleport(spot[0] + sx * 30, y + 25, spot[2] + sz * 30, toLand, 35); // near enough for the pig to live
        sleep(1500);
        Vec3 from = of("pig");
        double high = 0, highThere = 0, moved = 0, apart = 0;
        int dry = 0, wet = 0, compared = 0;
        boolean swam = false;
        for (int i = 0; i < 160; i++) {
            double here = flooded(spot[0], spot[1], spot[2], false), there = flooded(spot[0], spot[1], spot[2], true);
            if (Double.isNaN(here)) {
                dry++;
            } else {
                wet++;
                high = Math.max(high, here);
            }
            highThere = Math.max(highThere, Double.isNaN(there) ? 0 : there);
            if (!Double.isNaN(here) && !Double.isNaN(there) && Math.abs(momentHere - momentThere) <= 1) { // a slow frame between the two is not a difference
                compared++;
                apart = Math.max(apart, Math.abs(here - there));
            }
            Vec3 pig = of("pig");
            moved = Math.max(moved, Math.hypot(pig.x - from.x, pig.z - from.z));
            swam |= server(level -> {
                for (Entity entity : level.getAllEntities()) {
                    if (entity.entityTags().contains("pig") && entity.isInWater()) {
                        return true;
                    }
                }
                return false;
            });
            if (i % 12 == 0) {
                shot("water_92_flood_" + String.format("%02d", i / 12));
            }
            sleep(100);
        }
        log(String.format(Locale.ROOT, "flood up to %.1f blocks over the ground (server %.1f, apart by %.2f, %d times), dry %d times, wet %d times; the pig went %.1f blocks, swam %s, fps %d", high, highThere, apart, compared, dry, wet,
                moved, swam, mc.getFps()));
        check("the wave comes over the land", high > 2 && wet > 5);
        check("and goes back", dry > 5);
        check("the same on the server", compared > 3 && apart < 2 && highThere > 2);
        check("the pig is carried", swam && moved > 5);
        // a player on the ground
        command("effect give @p minecraft:resistance infinite 4");
        command("gamemode survival @p");
        teleport(spot[0] + 0.5, spot[1], spot[2] + 0.5, toLand + 180, 0);
        double gone = 0;
        boolean under = false, floats = false;
        int shots = 0;
        for (int i = 0; i < 140; i++) {
            gone = Math.max(gone, get(() -> Math.hypot(mc.player.getX() - spot[0], mc.player.getZ() - spot[2])));
            floats |= get(() -> mc.player.isInWater());
            boolean now = get(() -> mc.player.isUnderWater());
            if (i % 20 == 0 || now && !under) {
                shot("water_93_player_" + shots++);
            }
            under |= now;
            sleep(100);
        }
        log(String.format(Locale.ROOT, "player carried %.1f blocks, in water %s, under it %s", gone, floats, under));
        check("the player is carried", floats && gone > 5);
        command("gamemode spectator @p");
        // in a cave under it, nothing
        command("fill " + (spot[0] - 2) + " 40 " + (spot[2] - 2) + " " + (spot[0] + 2) + " 44 " + (spot[2] + 2) + " minecraft:stone");
        command("fill " + (spot[0] - 1) + " 41 " + (spot[2] - 1) + " " + (spot[0] + 1) + " 43 " + (spot[2] + 1) + " minecraft:air");
        sleep(500);
        boolean cave = false;
        for (int i = 0; i < 60; i++) {
            cave |= !Double.isNaN(flooded(spot[0], 41, spot[2], true));
            sleep(100);
        }
        check("caves stay dry", !cave);
        check("no block is left", server(level -> level.getFluidState(new net.minecraft.core.BlockPos(spot[0], spot[1], spot[2])).isEmpty()));
        // in Blender: a wave that stands still over the place
        double[] length = {150, -9};
        for (double l = 150; l < 260; l += 0.25) {
            double sum = 0, near = sx != 0 ? spot[0] : spot[2];
            double[] lengths = {1, 0.71, 0.47, 0.31, 0.21, 0.13}, shares = {0.40, 0.23, 0.16, 0.10, 0.07, 0.04};
            for (int i = 0; i < 6; i++) {
                sum += shares[i] * Math.cos(2 * Math.PI / (l * lengths[i]) * (near + (sx != 0 ? sx : sz) * 12));
            }
            if (sum > length[1]) {
                length = new double[] {l, sum};
            }
        }
        set("bpy.data.objects['Cube'].location = (0, 0, 90)\nw.wave_speed = 0\nw.wave_length = " + length[0]);
        teleport(x + sx * 25, y + 30, z + sz * 25, toLand, 35);
        sleep(6000);
        shot("water_94_game");
        log("the wave that stands still is " + flooded(spot[0], spot[1], spot[2], false) + " over the ground");
        key(InputConstants.KEY_F9);
        check("drawn by Blender", until(90, () -> GameView.INSTANCE.active()));
        until(90, () -> blendermine.client.bridge.WorldFeed.INSTANCE.complete());
        sleep(15000);
        shot("water_94_f9");
        // a face of the sea goes up as a whole, or it hangs from the wave to the ground
        String torn = FeatureScenarios.ask("""
                import numpy as np
                torn = whole = 0
                for o in bpy.data.objects:
                    if o.type == 'MESH' and 'version' in o and 'Room' in o.data.attributes:
                        m = o.data
                        n = len(m.loops)
                        room, hold, co = np.zeros(n * 3, 'f4'), np.zeros(n * 4, 'f4'), np.zeros(n * 3, 'f4')
                        m.attributes['Room'].data.foreach_get('vector', room)
                        m.attributes['Hold'].data.foreach_get('color', hold)
                        m.vertices.foreach_get('co', co)
                        kind = np.zeros(len(m.polygons), 'i4')
                        m.polygons.foreach_get('material_index', kind)
                        sea = (kind == sys.modules['blendermine_bridge.terrain'].KINDS.index('Water')) & (hold.reshape(-1, 4, 4)[:, :, 3] <= 0).all(axis=1)
                        z = co.reshape(-1, 4, 3)[:, :, 2]
                        top = (z - np.floor(z) > 0.05).all(axis=1)
                        both = room.reshape(-1, 4, 3)[:, :, 1] > 0.5
                        torn += int((sea & top & (both.any(axis=1) != both.all(axis=1))).sum())
                        whole += int((sea & top & ~both.any(axis=1)).sum())
                answer = '%d %d' % (torn, whole)
                """, 20);
        check("no face of the sea hangs from a wave: " + torn, torn.startsWith("0 ") && !torn.endsWith(" 0"));
        key(InputConstants.KEY_F9);
        sleep(1000);
        leaveWorld();
    }

    /** High waves in Blender. */
    static void tall() throws Exception {
        pool();
        teleport(x, y + 3, z + 24, 180, 22);
        openBlender();
        blender("bpy.ops.blendermine.water_preset(preset='ocean')\nw = bpy.context.scene.world.blendermine_water\nw.color_mix = 1\nw.wave_spread = 0\nw.wave_length = 14\nbpy.data.objects['Cube'].location = (0, 8, 39)\narea.ui_type = 'MC_VIEW_3D'");
        until(60, () -> blendermine.client.bridge.WorldFeed.INSTANCE.complete());
        sleep(1500);
        blender("bpy.ops.blendermine.player_view()\narea.spaces.active.shading.type = 'MATERIAL'");
        sleep(7000);
        // a tide that only the moved surface can show: the red wool goes under
        blender("w = bpy.context.scene.world.blendermine_water\nw.wave_height = 0\nw.level = 0");
        sleep(6000);
        blender("bpy.ops.blendermine.player_view()");
        sleep(4000);
        shot("water_95_flat");
        double[] dry = color(0.36, 0.10);
        blender("w = bpy.context.scene.world.blendermine_water\nw.wave_length = 400\nw.wave_height = 24");
        sleep(6000);
        shot("water_95_tall");
        double[] under = color(0.36, 0.10);
        double changed = Math.abs(dry[0] - under[0]) + Math.abs(dry[1] - under[1]) + Math.abs(dry[2] - under[2]);
        blender("w = bpy.context.scene.world.blendermine_water\nw.wave_length = 14\nw.wave_height = 3");
        sleep(6000);
        shot("water_95_waves");
        log(String.format(Locale.ROOT, "far shore %.0f %.0f %.0f, then %.0f %.0f %.0f", dry[0], dry[1], dry[2], under[0], under[1], under[2]));
        check("the surface moves in Blender", changed > 40);
        back();
        leaveWorld();
    }

    static void keys() throws Exception {
        pool();
        teleport(x, y + 6, z + 14, 180, 50);
        openBlender();
        blender("""
                import bpy
                s = bpy.context.scene
                s.frame_start, s.frame_end, s.render.fps = 1, 97, 24
                bpy.ops.blendermine.water_preset(preset='lake')
                w = s.world.blendermine_water
                w.realism, w.color_mix, w.ripples, w.foam, w.reflection = 0.6, 1.0, 0.0, 0.0, 0.0
                for frame, color, height, level, speed in ((1, (0.9, 0.05, 0.05), 0.0, 0.0, 0.2), (49, (0.05, 0.1, 0.95), 2.0, -0.5, 4.0), (97, (0.9, 0.05, 0.05), 0.0, 0.0, 0.2)):
                    s.frame_set(frame)
                    w.color, w.wave_height, w.level, w.wave_speed = color, height, level, speed
                    for name in ('color', 'wave_height', 'level', 'wave_speed'):
                        s.world.keyframe_insert('blendermine_water.' + name)
                s.frame_set(1)
                """);
        sleep(1500);
        for (int frame : new int[] {1, 49}) {
            blender("bpy.context.scene.frame_set(" + frame + ")");
            sleep(1200);
            float red = state().get(Key.COLOR_R);
            check("frame " + frame + " of the timeline: " + red, frame == 1 ? red > 0.8 : red < 0.2);
        }
        shot("water_30_keys");
        closeBlender();
        check("animated", scene().model().animation() != null && scene().model().animation().changesWater());
        double reddest = 0, bluest = 0, lowest = 9, highest = -9, worst = 0, before = Double.NaN;
        for (int i = 0; i < 45; i++) {
            WaterState state = state();
            double[] c = color(0.5, 0.5);
            reddest = Math.max(reddest, c[0] - c[2]);
            bluest = Math.max(bluest, c[2] - c[0]);
            lowest = Math.min(lowest, state.get(Key.LEVEL));
            highest = Math.max(highest, state.get(Key.WAVE_HEIGHT));
            if (!Double.isNaN(before)) {
                worst = Math.max(worst, before - state.phase);
            }
            before = state.phase;
            if (i == 10 || i == 25) {
                shot("water_31_playing_" + i);
            }
            sleep(60);
        }
        log(String.format(Locale.ROOT, "red %.0f, blue %.0f, level down to %.2f, waves up to %.2f, phase back by %.3f", reddest, bluest, lowest, highest, worst));
        check("from red to blue", reddest > 40 && bluest > 40);
        check("the tide and the waves", lowest < -0.4 && highest > 1.6);
        check("the waves never jump back", worst <= 0);
        // the server has the same
        double there = server(level -> Waters.at(level, x, z).phase), here = state().phase;
        check("the same on the server: " + (here - there), Math.abs(here - there) < 2);
        leaveWorld();
        openWorld();
        check("still there, without Blender", until(30, () -> studio() != null && Waters.at(mc.level, x, z) != null));
        sleep(3000);
        shot("water_32_again");
        check("drawn", WaterRenderer.INSTANCE.quads > 500);
        leaveWorld();
    }

    /** The inside of a boat, rain, the other transparency of Minecraft, glass and particles before the water, a render of Blender. */
    static void more() throws Exception {
        pool();
        set("bpy.data.objects['Cube'].location = (0, 8, 9)\nbpy.ops.blendermine.water_preset(preset='ocean')\nw.wave_height = 0.5");
        teleport(x, y + 3, z + 24, 180, 30);
        // the player in a boat looks down into it
        command("summon minecraft:oak_boat " + x + " " + y + " " + z + " {Tags:[\"boat\"],Rotation:[180f,0f]}");
        command("fill " + (x - 8) + " " + y + " " + (z + 4) + " " + (x - 5) + " " + (y + 3) + " " + (z + 4) + " minecraft:light_blue_stained_glass");
        command("setblock " + (x + 5) + " " + y + " " + (z + 3) + " minecraft:campfire[lit=true]");
        command("setblock " + (x + 5) + " " + (y - 1) + " " + (z + 3) + " minecraft:stone");
        sleep(800);
        command("ride @p mount @e[tag=boat,limit=1]");
        sleep(2500);
        client(() -> mc.player.setXRot(60));
        look("60_boat");
        client(() -> mc.player.setXRot(10));
        look("61_boat_ahead");
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK));
        look("62_boat_outside");
        client(() -> mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON));
        command("ride @p dismount");
        command("kill @e[tag=boat]");
        teleport(x, y + 3, z + 24, 180, 22);
        command("weather rain");
        sleep(6000);
        look("63_rain");
        double[] classic = color(0.5, 0.6);
        boolean before = get(() -> mc.options.improvedTransparency().get());
        client(() -> mc.options.improvedTransparency().set(!before));
        sleep(4000);
        look("64_other_transparency");
        double[] other = color(0.5, 0.6);
        log(String.format(Locale.ROOT, "%s %.0f %.0f %.0f, %s %.0f %.0f %.0f", before, classic[0], classic[1], classic[2], !before, other[0], other[1], other[2]));
        check("the same water", Math.abs(classic[0] - other[0]) + Math.abs(classic[1] - other[1]) + Math.abs(classic[2] - other[2]) < 40);
        client(() -> mc.options.improvedTransparency().set(before));
        command("weather clear");
        command("time set midnight");
        sleep(3000);
        look("65_night");
        command("time set noon");
        // the pack draws the water, the physics stay
        set("w.keep_pack = True\nw.current = 3");
        look("66_keep_pack");
        boolean pack = get(blendermine.client.render.Shaders::active);
        check("drawn by " + (pack ? "the pack" : "us"), WaterRenderer.INSTANCE.any() != pack && state() != null);
        // a render with MC Renderer: another colour at another frame
        openBlender();
        blender("""
                import math, os
                scene = bpy.context.scene
                w = scene.world.blendermine_water
                w.keep_pack, w.current, w.color_mix, w.realism = False, 0, 1, 0.5
                scene.frame_start, scene.frame_end = 1, 20
                for frame, color in ((1, (0.9, 0.1, 0.1)), (20, (0.1, 0.9, 0.2))):
                    w.color = color
                    scene.world.keyframe_insert('blendermine_water.color', frame=frame)
                scene.render.engine = 'BLENDERMINE_MC'
                camera = scene.camera
                camera.location = (0, -4, 16)
                camera.rotation_euler = (math.radians(60), 0, 0)
                scene.render.resolution_x, scene.render.resolution_y = 640, 360
                scene.view_settings.view_transform = 'Standard'
                scene.render.image_settings.file_format = 'PNG'
                """);
        String[] ways = {"write_still=True", "'INVOKE_DEFAULT', write_still=True"}; // from a script, then as F12 does
        for (String way : ways) {
            double[][] seen = new double[2][];
            for (int i = 0; i < 2; i++) {
                int frame = i == 0 ? 1 : 20;
                java.nio.file.Path file = java.nio.file.Path.of(System.getenv("TEMP"), "bm_water_" + frame + ".png");
                java.nio.file.Files.deleteIfExists(file);
                blender("import os\nscene = window.scene\nscene.frame_set(" + frame + ")\nscene.render.filepath = os.path.join(os.environ['TEMP'], 'bm_water_" + frame
                        + ".png')\nbpy.ops.render.render(" + way + ")");
                check("a render", until(90, () -> java.nio.file.Files.exists(file)));
                sleep(2500);
                java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(file.toFile());
                java.awt.Color water = new java.awt.Color(image.getRGB(image.getWidth() / 5, image.getHeight() / 5));
                seen[i] = new double[] {water.getRed(), water.getGreen()};
                log("render " + i + ": " + water);
            }
            check("red then green: " + way, seen[0][0] > seen[0][1] + 20 && seen[1][1] > seen[1][0] + 20);
        }
        leaveWorld();
    }

    /** The whole panel, in French. */
    static void panel() throws Exception {
        newWorld();
        openBlender();
        blender("""
                import bpy, sys
                bpy.context.preferences.use_preferences_save = False  # it would be kept for the next Blender
                bpy.context.preferences.view.language = 'fr_FR'
                water = sys.modules['blendermine_bridge.water']
                water.unregister()
                water.register()
                bpy.ops.blendermine.water_preset(preset='ocean')
                w = window.scene.world.blendermine_water
                window.scene.world.keyframe_insert('blendermine_water.wave_height')
                for area in window.screen.areas:
                    if area.type == 'VIEW_3D':
                        area.ui_type = 'PROPERTIES'
                        area.spaces.active.context = 'WORLD'
                        area.spaces.active.search_filter = ''
                for area in window.screen.areas:
                    area.tag_redraw()
                """);
        sleep(2500);
        shot("water_70_panel");
        for (int i = 0; i < 5; i++) {
            move(0.3, 0.5);
            for (int k = 0; k < 8; k++) {
                client(() -> mc.mouseHandler.onScroll(mc.getWindow().handle(), 0, -1));
                sleep(40);
            }
            sleep(600);
            shot("water_71_panel_" + i);
        }
        closeBlender();
        leaveWorld();
    }

    /** A real sea: how long it takes to come, and how many pictures a second. */
    static void sea() throws Exception {
        newWorld(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL);
        net.minecraft.core.BlockPos place = server(level -> {
            var found = level.findClosestBiome3d(biome -> biome.is(net.minecraft.tags.BiomeTags.IS_OCEAN) && !biome.is(net.minecraft.tags.BiomeTags.IS_DEEP_OCEAN),
                    net.minecraft.core.BlockPos.ZERO, 6400, 32, 64);
            return found == null ? net.minecraft.core.BlockPos.ZERO : found.getFirst();
        });
        x = place.getX();
        z = place.getZ();
        y = 64;
        command("gamemode spectator @p");
        teleport(x, y + 3, z, 0, 8);
        sleep(25000);
        look("50_sea_minecraft");
        int before = mc.getFps();
        openBlender();
        blender("bpy.ops.blendermine.water_preset(preset='ocean')");
        sleep(1500);
        closeBlender();
        long start = System.currentTimeMillis();
        int last = -1;
        for (int i = 0; i < 60; i++) {
            int now = WaterRenderer.INSTANCE.quads;
            if (now == last && now > 0) {
                break;
            }
            last = now;
            sleep(500);
        }
        log("all there after " + (System.currentTimeMillis() - start) + " ms: " + last + " faces");
        sleep(3000);
        shot("water_51_sea");
        log("pictures a second: " + before + " then " + mc.getFps());
        for (int turn : new int[] {90, 180, 270}) {
            teleport(x, y + 3, z, turn, 8);
            look("52_sea_" + turn);
        }
        teleport(x, y + 40, z, 0, 30);
        look("53_sea_above");
        set("w.level = -0.8\nw.wave_height = 0.3");
        look("54_low_tide");
        leaveWorld();
    }

    /** In the MC viewport, and with F9. */
    static void blenderWater() throws Exception {
        pool();
        teleport(x, y + 3, z + 24, 180, 22);
        openBlender();
        blender("bpy.ops.blendermine.water_preset(preset='ocean')\nbpy.context.scene.world.blendermine_water.color_mix = 1\nbpy.data.objects['Cube'].location = (0, 8, 9)\narea.ui_type = 'MC_VIEW_3D'");
        check("the world is in Blender", until(60, () -> blendermine.client.bridge.WorldFeed.INSTANCE.complete()));
        sleep(1500);
        blender("bpy.ops.blendermine.player_view()\narea.spaces.active.shading.type = 'MATERIAL'\nprint('BM water', [m.name for m in bpy.data.materials], bpy.data.materials['Minecraft Water'].get('key'))");
        sleep(9000);
        shot("water_40_viewport");
        blender("bpy.context.scene.frame_set(20)");
        sleep(4000);
        shot("water_41_viewport_later");
        // the scene is turned: the waves of Blender and those of the game are still the same
        closeBlender();
        command("blendermine rotate " + scene().entry().id() + " 35");
        sleep(1000);
        openBlender();
        blender("w = bpy.context.scene.world.blendermine_water\nw.wave_direction = 0.7\nw.current = 2\nw.current_direction = 1.1");
        sleep(6000);
        until(60, () -> blendermine.client.bridge.WorldFeed.INSTANCE.complete());
        java.nio.file.Path found = java.nio.file.Path.of(System.getenv("TEMP"), "bm_waves.txt");
        java.nio.file.Files.deleteIfExists(found);
        blender("""
                import math, os
                terrain = sys.modules['blendermine_bridge.terrain']
                nodes = bpy.data.materials['Minecraft Water'].node_tree.nodes
                base = terrain.state.origin[1]
                out = []
                for wx, wz in ((%1$d + 3.3, %2$d - 2.2), (%1$d - 7.1, %2$d + 5.5)):
                    x, y, total = wx - base[0], base[2] - wz, 0.0
                    for i in range(6):
                        wave = nodes['Wave %%d' %% i].inputs[1].default_value
                        a = wave[0] * x + wave[1] * y + nodes['Phase %%d' %% i].outputs[0].default_value
                        total += nodes['Height %%d' %% i].outputs[0].default_value * (math.cos(a) + nodes['Sharp'].outputs[0].default_value * math.cos(2 * a))
                    out.append(total)
                place = nodes['Place'].inputs['Location'].default_value
                open(os.path.join(os.environ['TEMP'], 'bm_waves.txt'), 'w').write('%%f %%f %%f %%f' %% (out[0], out[1], place[0], place[1]))
                """.formatted(x, z));
        check("the numbers of Blender", until(10, () -> java.nio.file.Files.exists(found)));
        sleep(300);
        String[] numbers = java.nio.file.Files.readString(found).split(" ");
        double[] ours = get(() -> {
            java.util.List<WaterState> states = new java.util.ArrayList<>();
            studio().waters(mc.level.dimension().identifier().toString(), (entry, water, model, animation, still, motion) -> states.add(new WaterState(entry, water, animation, 0, still)));
            WaterState s = states.getFirst();
            return new double[] {s.offset(x + 3.3, z - 2.2, 1), s.offset(x - 7.1, z + 5.5, 1), s.entry.yaw()};
        });
        log("yaw " + ours[2] + ": waves of Blender " + numbers[0] + " " + numbers[1] + ", of the game " + ours[0] + " " + ours[1]);
        check("the same waves", Math.abs(Double.parseDouble(numbers[0]) - ours[0]) < 0.01 && Math.abs(Double.parseDouble(numbers[1]) - ours[1]) < 0.01 && ours[2] != 0);
        closeBlender();
        command("blendermine rotate " + scene().entry().id() + " 0");
        sleep(1000);
        openBlender();
        // a material of nodes, as it is
        blender("""
                w = bpy.context.scene.world.blendermine_water
                w.current = 0
                m = bpy.data.materials.new('Lava water')
                m.use_nodes = True
                n, l = m.node_tree.nodes, m.node_tree.links
                shader = next(o for o in n if o.type == 'BSDF_PRINCIPLED')
                noise, ramp = n.new('ShaderNodeTexVoronoi'), n.new('ShaderNodeValToRGB')
                l.new(noise.outputs[0], ramp.inputs[0])
                ramp.color_ramp.elements[0].color = (1, 0.1, 0, 1)
                ramp.color_ramp.elements[1].color = (0.02, 0, 0, 1)
                l.new(ramp.outputs[0], shader.inputs['Base Color'])
                l.new(ramp.outputs[0], shader.inputs['Emission Color'])
                shader.inputs['Emission Strength'].default_value = 1
                w.material = m
                w.texture_scale = 4
                """);
        sleep(6000);
        until(60, () -> blendermine.client.bridge.WorldFeed.INSTANCE.complete());
        blender("bpy.ops.blendermine.player_view()");
        sleep(5000);
        shot("water_41_viewport_nodes");
        blender("bpy.context.scene.world.blendermine_water.material = None");
        sleep(1500);
        blender("bpy.context.scene.frame_set(1)");
        closeBlender();
        key(InputConstants.KEY_F9);
        check("drawn by Blender", until(60, () -> GameView.INSTANCE.active()));
        sleep(6000);
        int images = GameView.INSTANCE.images;
        double moving = motion();
        shot("water_42_f9");
        sleep(3000);
        shot("water_43_f9");
        log("images " + (GameView.INSTANCE.images - images) + ", motion " + moving);
        check("new images while nobody moves", GameView.INSTANCE.images > images + 3);
        key(InputConstants.KEY_F9);
        sleep(1500);
        shot("water_44_back");
        check("Minecraft draws it again", WaterRenderer.INSTANCE.any());
        leaveWorld();
    }
}
