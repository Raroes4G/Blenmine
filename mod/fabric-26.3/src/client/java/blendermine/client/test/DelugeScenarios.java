package blendermine.client.test;

import static blendermine.client.test.TestRunner.*;
import static blendermine.client.test.WorldScenarios.blender;
import static blendermine.client.test.WorldScenarios.closeBlender;
import static blendermine.client.test.WorldScenarios.openBlender;
import static blendermine.client.test.WorldScenarios.server;
import static blendermine.client.test.WorldScenarios.teleport;

import blendermine.client.bridge.WorldFeed;
import blendermine.client.render.ClientWrecks;
import blendermine.client.render.GameView;
import blendermine.core.water.Deluge;
import blendermine.core.water.Flood;
import blendermine.core.world.SceneEntry;
import blendermine.water.Waters;
import blendermine.water.Wrecks;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** What a tsunami fills, breaks and leaves dry, forwards and backwards in the timeline. */
final class DelugeScenarios {
    private static final Minecraft mc = Minecraft.getInstance();
    /** The shore, and the first block over the land: the sea is towards -x. */
    private static int x, y, z;

    private DelugeScenarios() {}

    private static void fill(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1, BlockState state) {
        for (BlockPos pos : BlockPos.betweenClosed(x + x0, y + y0, z + z0, x + x1, y + y1, z + z1)) {
            level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    private static void door(ServerLevel level, int dx, int dz, boolean open) {
        BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, net.minecraft.core.Direction.EAST).setValue(DoorBlock.OPEN, open);
        fill(level, dx, 0, dz, dx, 0, dz, door);
        fill(level, dx, 1, dz, dx, 1, dz, door.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
    }

    /** A house of 9 x 9, its window to the sea, its door on the other side. */
    private static void house(ServerLevel level, int dx, int dz, BlockState walls, BlockState roof, boolean open) {
        fill(level, dx, 0, dz, dx + 8, 4, dz + 8, walls);
        fill(level, dx + 1, 0, dz + 1, dx + 7, 4, dz + 7, Blocks.AIR.defaultBlockState());
        fill(level, dx, 5, dz, dx + 8, 5, dz + 8, roof);
        fill(level, dx, 1, dz + 3, dx, 3, dz + 5, walls.is(Blocks.STONE_BRICKS) && !open ? Blocks.BARRIER.defaultBlockState() : Blocks.GLASS.defaultBlockState());
        door(level, dx + 8, dz + 4, open);
    }

    private static void tree(ServerLevel level, int dx, int dz, int high) {
        fill(level, dx - 2, high - 2, dz - 2, dx + 2, high - 1, dz + 2, Blocks.OAK_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true));
        fill(level, dx - 1, high, dz - 1, dx + 1, high + 1, dz + 1, Blocks.OAK_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true));
        fill(level, dx, 0, dz, dx, high, dz, Blocks.OAK_LOG.defaultBlockState());
    }

    /** A sea of 8 blocks deep, a land as high as it, and what there is on it. */
    private static void coast() throws Exception {
        newWorld();
        x = (int) Math.floor(get(() -> mc.player.getX()));
        y = (int) Math.floor(get(() -> mc.player.getY())) + 8;
        z = (int) Math.floor(get(() -> mc.player.getZ()));
        command("gamemode spectator @p");
        command("time set noon");
        command("gamerule random_tick_speed 0");
        teleport(x + 10, y + 30, z, 90, 40);
        sleep(4000);
        server(level -> {
            BlockState stone = Blocks.STONE.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
            fill(level, -90, -8, -60, -1, -1, 60, Blocks.SMOOTH_SANDSTONE.defaultBlockState());
            fill(level, -88, -8, -58, -1, -1, 58, Blocks.WATER.defaultBlockState());
            fill(level, 0, -8, -60, 80, -2, 60, stone);
            fill(level, 0, -1, -60, 80, -1, 60, Blocks.GRASS_BLOCK.defaultBlockState());
            fill(level, 0, -1, -60, 3, -1, 60, Blocks.SAND.defaultBlockState());
            // a pool, and a crater
            fill(level, 12, -4, -30, 20, -1, -22, Blocks.SMOOTH_QUARTZ.defaultBlockState());
            fill(level, 13, -3, -29, 19, -1, -23, air);
            for (int dy = 1; dy <= 6; dy++) {
                int r = 8 - dy;
                fill(level, 36 - r, -dy, -26 - r, 36 + r, -dy, -26 + r, air);
            }
            // houses: closed, open, of wood
            house(level, 10, -14, Blocks.STONE_BRICKS.defaultBlockState(), Blocks.STONE_BRICKS.defaultBlockState(), false);
            house(level, 10, 0, Blocks.STONE_BRICKS.defaultBlockState(), Blocks.STONE_BRICKS.defaultBlockState(), true);
            house(level, 10, 14, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.STONE_BRICK_SLAB.defaultBlockState(), false);
            fill(level, 11, 0, 15, 11, 0, 15, Blocks.CHEST.defaultBlockState());
            if (level.getBlockEntity(new BlockPos(x + 11, y, z + 15)) instanceof ChestBlockEntity chest) {
                chest.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 7));
            }
            // what closes them, where wood would break: iron
            fill(level, 18, 0, -10, 18, 1, -10, Blocks.IRON_BLOCK.defaultBlockState());
            for (int i = 0; i < 5; i++) {
                tree(level, 8 + i * 9, 32 + i % 2 * 5, 7 + i % 3 * 2);
            }
            // a cave whose mouth is on the land
            fill(level, 30, -7, 6, 33, -1, 8, air);
            fill(level, 34, -7, 6, 52, -5, 8, air);
            return null;
        });
        sleep(6000);
    }

    /** How high the water is over the land there, or NaN. */
    private static double water(double dx, double dy, double dz, boolean there) throws Exception {
        if (there) {
            return server(level -> height(level, dx, dy, dz));
        }
        return get(() -> height(mc.level, dx, dy, dz));
    }

    private static double height(net.minecraft.world.level.Level level, double dx, double dy, double dz) {
        if (Waters.dry(level, x + dx, y + dy, z + dz)) {
            return Double.NaN;
        }
        Waters.Surface surface = Waters.surface(level, x + dx, y + dy, z + dz);
        return surface == null || surface.y() < y + dy ? Double.NaN : surface.y() - y;
    }

    private static boolean block(int dx, int dy, int dz, boolean there) throws Exception {
        BlockPos pos = new BlockPos(x + dx, y + dy, z + dz);
        return there ? server(level -> !level.getBlockState(pos).isAir()) : get(() -> !mc.level.getBlockState(pos).isAir());
    }

    /** How colourful a place of the picture is. */
    private static double bright(double fx, double fy) {
        double[] c = WaterScenarios.color(fx, fy);
        return Math.max(c[0], Math.max(c[1], c[2])) - Math.min(c[0], Math.min(c[1], c[2]));
    }

    private static Deluge.Result result() {
        return get(() -> Waters.deluge(mc.level, x + 16, z));
    }

    private static String state() throws Exception {
        return String.format(Locale.ROOT, "pool %.2f, crater %.2f, closed house %.2f, open house %.2f, hut %.2f, cave %.2f, land %.2f, wood %s, window %s, tree %s, broken %d",
                water(16.5, -2.9, -25.5, false), water(36.5, -5.9, -25.5, false), water(14.5, 0.1, -9.5, false), water(14.5, 0.1, 4.5, false), water(14.5, 0.1, 18.5, false),
                water(50.5, -6.9, 7.5, false), water(24.5, 0.1, 4.5, false), block(10, 0, 14, false), block(10, 2, 18, false), block(8, 8, 32, false), get(() -> ClientWrecks.INSTANCE.count()));
    }

    /** To the axes of the scene. */
    private static String at(double dx, double dy, double dz) {
        SceneEntry entry = scene().entry();
        return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", x + dx - entry.x(), entry.z() - z - dz, y + dy - entry.y());
    }

    private static final String MODELS = """
            import bpy, bmesh, math
            def sheet(name, quads, color, alpha=1.0):
                mesh = bpy.data.meshes.new(name)
                corners, faces = [], []
                for o, u, v in quads:
                    n = len(corners)
                    corners += [tuple(o), tuple(a + b for a, b in zip(o, u)), tuple(a + b + c for a, b, c in zip(o, u, v)), tuple(a + b for a, b in zip(o, v))]
                    faces.append((n, n + 1, n + 2, n + 3))
                mesh.from_pydata(corners, [], faces)
                obj = bpy.data.objects.new(name, mesh)
                bpy.context.scene.collection.objects.link(obj)
                m = bpy.data.materials.new(name)
                m.use_nodes = True
                shader = m.node_tree.nodes['Principled BSDF']
                shader.inputs['Base Color'].default_value = (*color, 1)
                shader.inputs['Alpha'].default_value = alpha
                mesh.materials.append(m)
                return obj
            # a car of 6 x 3 x 2.4: a hole for the door in its side, a windshield towards the sea and one behind
            L, W, H = 6.0, 3.0, 2.4
            body = sheet('Car', [((0,0,0),(L,0,0),(0,W,0)), ((0,0,H),(L,0,0),(0,W,0)), ((0,W,0),(L,0,0),(0,0,H)),
                ((0,0,0),(0,W,0),(0,0,1.0)), ((0,0,2.2),(0,W,0),(0,0,0.2)), ((0,0,1),(0,.3,0),(0,0,1.2)), ((0,W-.3,1),(0,.3,0),(0,0,1.2)),
                ((L,0,0),(0,W,0),(0,0,1.0)), ((L,0,2.2),(0,W,0),(0,0,0.2)), ((L,0,1),(0,.3,0),(0,0,1.2)), ((L,W-.3,1),(0,.3,0),(0,0,1.2)),
                ((0,0,0),(2,0,0),(0,0,H)), ((3.5,0,0),(2.5,0,0),(0,0,H)), ((2,0,2.1),(1.5,0,0),(0,0,.3))], (0.8, 0.05, 0.03))
            glass = [sheet('Windshield', [((0,.3,1),(0,W-.6,0),(0,0,1.2))], (.8,.9,1), .15), sheet('Back window', [((L,.3,1),(0,W-.6,0),(0,0,1.2))], (.8,.9,1), .15)]
            door = sheet('Door', [((0,0,0),(1.5,0,0),(0,0,2.1))], (0.9, 0.5, 0.05))
            door.location = (2, 0, 0)
            for o in (*glass, door):
                o.parent = body
            """;

    /** Follows what is written in {@code run/try.txt}, as often as it changes: to look for what is wrong without starting again. */
    static void attempt() throws Exception {
        coast();
        models(18);
        follow();
    }

    /** The same in a copy of another world, {@code run/saves/Ditch}: places are the ones of the world. */
    static void elsewhere() throws Exception {
        client(() -> mc.createWorldOpenFlows().openWorld("Ditch", () -> mc.gui.setScreen(new net.minecraft.client.gui.screens.TitleScreen())));
        check("world opened", until(120, () -> mc.player != null && mc.gui.screen() == null));
        x = y = z = 0;
        client(() -> mc.options.renderDistance().set(10));
        follow();
    }

    /** What the water of a column is. */
    private static String column(int cx, int cz) {
        StringBuilder out = new StringBuilder("column " + cx + " " + cz + ": ");
        Flood.Tile tile = Waters.shores(mc.level).known(cx, cz);
        int tx = Math.floorMod(cx, Flood.TILE), tz = Math.floorMod(cz, Flood.TILE);
        out.append(tile == null ? "no tile" : "far " + tile.far(tx, tz) + " sea " + tile.sea(tx, tz));
        Deluge.Result found = Waters.deluge(mc.level, cx, cz);
        if (found == null) {
            out.append(", no square");
        } else {
            int column = found.column(cx, cz);
            out.append(", is sea ").append(found.sea[column]);
            for (int i = found.first[column]; i < found.first[column + 1]; i++) {
                out.append(String.format("; place %.2f..%.2f hold %.2f %.2f %.2f %.2f part %x", found.floor[i], found.ceiling[i], found.hold[i * 20], found.hold[i * 20 + 1], found.hold[i * 20 + 2],
                        found.hold[i * 20 + 3], found.part[i]));
            }
        }
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int cy = 100; cy > 45; cy--) {
            var state = mc.level.getBlockState(at.set(cx, cy, cz));
            if (!state.isAir()) {
                out.append(" | ").append(cy).append(' ').append(state.getBlock().getDescriptionId().replace("block.minecraft.", "")).append(state.getFluidState().isEmpty() ? "" : state.getFluidState().isSource() ? "~" : "~flow");
            }
            if (state.canOcclude()) {
                break;
            }
        }
        for (var state : Waters.states(studio(), mc.level.dimension().identifier().toString(), mc.level.getGameTime())) {
            out.append(String.format("%n  %s covers %s radius %.1f height %.1f flood %.1f level %.1f clock %.2f surge %.2f wave %.2f", state.entry.name(), state.covers(cx, cz), state.water.radius(),
                    state.get(blendermine.core.water.Water.Key.WAVE_HEIGHT), state.get(blendermine.core.water.Water.Key.FLOOD), state.get(blendermine.core.water.Water.Key.LEVEL), state.clock, state.surge, state.offset(cx, cz, 1)));
        }
        return out.toString();
    }

    /** The square of a block, every fourth column: S the sea, o a pond under the waves, + land they reach, ~ water of its own, . dry; then how far the sea is. */
    private static String square(int cx, int cz) {
        Deluge.Result found = Waters.deluge(mc.level, cx, cz);
        if (found == null) {
            return "no square";
        }
        StringBuilder out = new StringBuilder("square " + found.x0 + " " + found.z0 + ": " + found.count + " places, " + found.when.length + " broken, " + found.spent + " ms");
        for (int dz = 0; dz < 128; dz += 4) {
            out.append("\nSQ ");
            StringBuilder far = new StringBuilder("  ");
            for (int dx = 0; dx < 128; dx += 2) {
                int wx = found.x0 + dx, wz = found.z0 + dz, column = found.column(wx, wz);
                Flood.Tile tile = Waters.shores(mc.level).known(wx, wz);
                int tx = Math.floorMod(wx, Flood.TILE), tz = Math.floorMod(wz, Flood.TILE), sea = tile == null ? Flood.NONE : tile.sea(tx, tz);
                boolean water = sea != Flood.NONE && !mc.level.getFluidState(new BlockPos(wx, sea, wz)).isEmpty(), place = found.first[column] < found.first[column + 1];
                out.append(found.sea[column] ? 'S' : water && place ? 'o' : place ? '+' : water ? '~' : '.');
                int half = tile == null ? 255 : tile.far(tx, tz);
                far.append(half == 0 ? '0' : half == 255 ? ' ' : (char) ('a' + Math.min(25, half / 8)));
            }
            out.append(far);
        }
        return out.toString();
    }

    /** An ordinary world with a house and a pond, then what try.txt says: to look for a bug without starting the game each time. */
    static void here() throws Exception {
        newWorld();
        WorldScenarios.decorate();
        client(() -> { mc.player.setYRot(180); mc.player.setXRot(8); });
        follow();
    }

    private static void follow() throws Exception {
        java.nio.file.Path file = java.nio.file.Path.of("try.txt");
        java.nio.file.Files.deleteIfExists(file);
        log("ready to try");
        for (boolean on = true; on; sleep(500)) {
            if (!java.nio.file.Files.exists(file)) {
                continue;
            }
            java.util.List<String> lines = java.nio.file.Files.readAllLines(file);
            java.nio.file.Files.delete(file);
            StringBuilder code = null;
            for (String line : lines) {
                String[] words = line.strip().split(" ");
                if (code != null) {
                    if (line.equals("end")) {
                        blender(code.toString().replace("HERE", java.nio.file.Path.of("").toAbsolutePath().toString().replace('\\', '/')));
                        code = null;
                    } else {
                        code.append(line).append('\n');
                    }
                    continue;
                }
                switch (words[0]) {
                    case "py" -> code = new StringBuilder();
                    case "shot" -> shot(words[1]);
                    case "sleep" -> sleep(Integer.parseInt(words[1]));
                    case "state" -> {
                        log(state() + ", fps " + mc.getFps());
                        log("worked " + blendermine.water.Deluges.worked + " (" + blendermine.water.Deluges.why + "), uploads " + blendermine.client.render.WaterRenderer.INSTANCE.uploads + ", quads "
                                + blendermine.client.render.WaterRenderer.INSTANCE.quads + "; " + get(() -> blendermine.client.render.WaterRenderer.INSTANCE.pending()));
                    }
                    case "column" -> log(get(() -> column(Integer.parseInt(words[1]), Integer.parseInt(words[2]))));
                    case "square" -> log(get(() -> square(Integer.parseInt(words[1]), Integer.parseInt(words[2]))));
                    case "shapes" -> log(get(() -> { // each mesh that deforms: the vertices it has, and those of its track
                        StringBuilder out = new StringBuilder();
                        for (var one : studio().scenes()) {
                            var model = one.model();
                            out.append(one.entry().name()).append(model == null ? " none" : model.animation() == null ? " still" : " animated").append('\n');
                            for (var mesh : model == null ? java.util.List.<blendermine.core.scene.SceneModel.Mesh>of() : model.meshes()) {
                                var track = model.animation() == null ? null : model.animation().meshes.get(mesh.id());
                                out.append("SHAPE ").append(mesh.id()).append(' ').append(mesh.vertices()).append(' ').append(track == null ? "-" : track.vertices()).append('\n');
                            }
                        }
                        return out.toString();
                    }));
                    case "chat" -> chatCommand(line.strip().substring(5));
                    case "open" -> openBlender();
                    case "close" -> closeBlender();
                    case "f9" -> key(InputConstants.KEY_F9);
                    case "complete" -> until(90, () -> WorldFeed.INSTANCE.complete());
                    case "cmd" -> command(line.strip().substring(4));
                    case "tp" -> teleport(x + Double.parseDouble(words[1]), y + Double.parseDouble(words[2]), z + Double.parseDouble(words[3]), Float.parseFloat(words[4]), Float.parseFloat(words[5]));
                    case "wave" -> log("a wave: " + until(30, () -> { // higher than this, there
                        Waters.Surface surface = Waters.surface(mc.level, x + Double.parseDouble(words[1]), y + 0.1, z + Double.parseDouble(words[2]));
                        return surface != null && surface.y() - y > Double.parseDouble(words[3]);
                    }));
                    case "quit" -> on = false;
                    default -> { }
                }
            }
            log("tried");
        }
        leaveWorld();
    }

    /** The timeline of Blender: everything comes, stays, and goes back. */
    static void timeline() throws Exception {
        coast();
        models(18);
        timelineOf();
    }

    private static void models(int height) throws Exception {
        teleport(x + 34, y + 22, z + 4, 90, 35);
        openBlender();
        blender(MODELS + "body.location = " + at(30, 0.05, -2) + """

                # a pool of a mesh, its edge between blocks
                bpy.ops.mesh.primitive_cylinder_add(radius=3.3, depth=1.7, end_fill_type='NOTHING', location=""" + at(30.3, 0.9, -12.6) + ")\n" + """
                pool = bpy.context.object
                pool.name = 'Pool'
                bm = bmesh.new(); bm.from_mesh(pool.data)
                bm.faces.new([v for v in sorted((v for v in bm.verts if v.co.z < 0), key=lambda v: math.atan2(v.co.y, v.co.x))])
                bm.to_mesh(pool.data); bm.free()
                bpy.data.objects['Cube'].location = """ + at(70, 30, 0) + """

                door.rotation_euler = (0, 0, 0); door.keyframe_insert('rotation_euler', frame=190)
                door.rotation_euler = (0, 0, -1.4); door.keyframe_insert('rotation_euler', frame=200)
                s = bpy.context.scene
                s.frame_start, s.frame_end, s.render.fps = 1, 240, 24
                bpy.ops.blendermine.water_preset(preset='tsunami')
                w = s.world.blendermine_water
                w.wave_length, w.wave_spread, w.wave_direction = 120, 0, 0
                w.wave_height = """ + height + """

                s.frame_set(1)
                """);
    }

    private static void timelineOf() throws Exception {
        check("the wave is worked out", until(60, () -> result() != null && !result().empty()));
        Deluge.Result result = result();
        log("places " + result.count + ", broken " + result.when.length + ", walls " + result.walls.length / 3 + ", " + result.spent + " ms");
        sleep(2500);
        String first = "";
        int most = 0;
        double[] crater = new double[7];
        int[] frames = {1, 40, 70, 100, 140, 185, 240};
        for (int i = 0; i < frames.length; i++) {
            blender("bpy.context.scene.frame_set(" + frames[i] + ")");
            sleep(1500);
            String now = state();
            log("frame " + frames[i] + ": " + now);
            crater[i] = water(36.5, -5.9, -25.5, false);
            first = i == 0 ? now : first;
            most = Math.max(most, get(() -> ClientWrecks.INSTANCE.count()));
            check("the closed house is dry at frame " + frames[i], Double.isNaN(water(14.5, 0.1, -9.5, false)));
            check("the closed car is dry at frame " + frames[i], get(() -> Waters.dry(mc.level, x + 33, y + 1, z - 3.5)) || Double.isNaN(water(33, 1, -3.5, false)) || frames[i] > 190);
        }
        check("the crater is dry at first, full at the end", Double.isNaN(crater[0]) && Math.abs(crater[6] + 1 / 9.0) < 0.05);
        check("the pool too", Math.abs(water(16.5, -2.9, -25.5, false) + 1 / 9.0) < 0.05);
        check("the cave too", water(50.5, -6.9, 7.5, false) > -1);
        check("the pool of a mesh too", Math.abs(water(30.3, 0.4, -12.6, false) - 1.6) < 0.35);
        check("the closed cellar of nobody", Double.isNaN(water(14.5, 0.1, -9.5, false)));
        check("the wood is broken", !block(10, 0, 14, false) && most > 250);
        check("its roof of stone fell", !block(14, 5, 18, false));
        check("the stone holds", block(10, 0, -14, false) && block(10, 0, 0, false));
        check("on the server, nothing moved", block(10, 0, 14, true));
        check("the open car has water in it, with a wave", true);
        blender("bpy.context.scene.frame_set(1)");
        sleep(1500);
        String again = state();
        log("back to frame 1: " + again);
        check("back in time, all is as it was", again.equals(first) && block(10, 0, 14, false) && block(8, 8, 32, false));
        check("with what is in the chest", get(() -> mc.level.getBlockEntity(new BlockPos(x + 11, y, z + 15)) instanceof ChestBlockEntity));
        // what Blender shows
        blender("area.ui_type = 'MC_VIEW_3D'");
        until(90, () -> WorldFeed.INSTANCE.complete());
        blender("bpy.ops.blendermine.player_view()\narea.spaces.active.shading.type = 'MATERIAL'");
        for (int frame : new int[] {1, 70, 100, 240, 1}) {
            blender("bpy.context.scene.frame_set(" + frame + ")");
            sleep(9000);
            shot("deluge_00_blender_" + frame + (frame == 1 && most < 0 ? "_again" : ""));
            most = frame == 240 ? -1 : most;
        }
        // in the game, the waves go on from now
        closeBlender();
        check("the server breaks what the wave breaks", until(40, () -> Wrecks.count() > 250));
        for (int i = 0; i < 8; i++) {
            shot("deluge_10_game_" + i);
            log("game " + i + ": " + state() + ", on the server " + Wrecks.count() + ", fps " + mc.getFps());
            sleep(1200);
        }
        check("the same on the server", Math.abs(water(36.5, -5.9, -25.5, true) - water(36.5, -5.9, -25.5, false)) < 1.2 && !block(10, 0, 14, true));
        check("no thing on the ground", server(level -> {
            for (net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                if (entity instanceof net.minecraft.world.entity.item.ItemEntity item && item.getItem().getItem() instanceof net.minecraft.world.item.BlockItem) {
                    log("on the ground: " + item.getItem());
                    return false;
                }
            }
            return true;
        }));
        // from inside the closed house, and from inside the car
        teleport(x + 16.5, y, z - 9.5, 90, 5);
        int windows = get(() -> Waters.deluge(mc.level, x + 9, z - 10).walls.length / 3);
        check("the water is seen through the window: " + windows, windows >= 9);
        for (int i = 0; i < 4; i++) {
            check("a wave outside", until(20, () -> height(mc.level, 8.5, 0.1, -9.5) > 2.3));
            shot("deluge_20_inside_" + i);
            sleep(400);
        }
        teleport(x + 33, y + 0.1, z - 3.5, 90, 5);
        for (int i = 0; i < 4; i++) {
            sleep(1300);
            shot("deluge_21_car_" + i);
        }
        // without the waves
        openBlender();
        blender("bpy.context.scene.world.blendermine_water.enabled = False");
        sleep(1500);
        closeBlender();
        check("without the waves, all is put back", until(20, () -> Wrecks.count() == 0));
        sleep(1500);
        check("the hut is whole", block(10, 0, 14, true) && block(10, 0, 14, false) && block(14, 5, 18, true));
        check("and its chest is full", server(level -> level.getBlockEntity(new BlockPos(x + 11, y, z + 15)) instanceof ChestBlockEntity chest && chest.getItem(3).getCount() == 7));
        teleport(x + 34, y + 22, z + 4, 90, 35);
        sleep(2500);
        shot("deluge_30_after");
        leaveWorld();
    }

    /** 0.11.0: a tide over the shores, what floats after a wave, objects that waves break, foam and depth in Blender. */
    static void medium() throws Exception {
        coast();
        teleport(x + 26, y + 16, z + 4, 90, 35);
        openBlender();
        blender((MediumScenarios.TOOLS + """
                bpy.ops.blendermine.water_preset(preset='ocean')
                w = bpy.context.scene.world.blendermine_water
                w.wave_height, w.wave_length, w.level, w.foam, w.clarity = 0.4, 14, 1.4, 1.0, 10
                def crate(name, at, strength, sound):
                    o = box(name, at, (2, 2, 2.4), material(name, (0.5, 0.3, 0.1) if strength < 5 else (0.3, 0.3, 0.3))); o.blendermine_solid = True
                    o.blendermine_breaks, o.blendermine_break_strength, o.blendermine_break_pieces, o.blendermine_break_sound = True, strength, 12, sound
                crate('Bois', WOOD, 3, 'WOOD'); crate('Pierre', STONE, 20, 'STONE')
                area.ui_type = 'MC_VIEW_3D'
                """).replace("WOOD,", at(9, 1.2, -18) + ",").replace("STONE,", at(9, 1.2, 28) + ","));
        until(90, () -> WorldFeed.INSTANCE.complete());
        blender("bpy.ops.blendermine.player_view()\narea.spaces.active.shading.type = 'MATERIAL'");
        sleep(9000);
        shot("medium_20_blender");
        closeBlender();
        check("the tide is worked out", until(60, () -> result() != null && !result().empty()));
        check("the land is under the tide", until(30, () -> height(mc.level, 24.5, 0.1, 6.5) > 0.7));
        sleep(3000);
        double[] near = new double[2];
        for (int i = 0; i < 2; i++) {
            near[i] = water(i == 0 ? 6.5 : 30.5, 0.1, 4.5 - 7, false);
        }
        log(String.format(Locale.ROOT, "tide: %.2f near the shore, %.2f farther, in the closed house %.2f, on the server %.2f", near[0], near[1], water(14.5, 0.1, -9.5, false), water(30.5, 0.1, -2.5, true)));
        check("as high near the sea as farther", Math.abs(near[0] - near[1]) < 0.6 && near[1] > 0.7);
        check("the closed house stays dry", Double.isNaN(water(14.5, 0.1, -9.5, false)));
        check("a tide breaks nothing", get(() -> ClientWrecks.INSTANCE.count()) == 0);
        shot("medium_21_tide");
        // a tsunami
        openBlender();
        blender("""
                bpy.ops.blendermine.water_preset(preset='tsunami')
                w = bpy.context.scene.world.blendermine_water
                w.wave_length, w.wave_spread, w.wave_direction, w.wave_height, w.level = 120, 0, 0, 16, 0
                """);
        check("the game knows of the tsunami", until(60, () -> scene().model().extra("post") != null || scene().model().water() != null && scene().model().water().value(blendermine.core.water.Water.key("wave_height")) > 10));
        sleep(1500);
        closeBlender();
        String id = scene().entry().id();
        check("the wave breaks the hut", until(60, () -> ClientWrecks.INSTANCE.count() > 150));
        check("the crate of wood breaks", until(40, () -> broken(id).contains("Bois")));
        sleep(2500);
        for (int i = 0; i < 4; i++) {
            shot("medium_22_debris_" + i);
            log(String.format(Locale.ROOT, "%d pieces seen, %.0f float, the farthest %.1f from its place, fps %d", get(() -> blendermine.client.render.Debris.INSTANCE.drawn),
                    get(() -> blendermine.client.render.Debris.INSTANCE.floating), get(() -> blendermine.client.render.Debris.INSTANCE.farthest), mc.getFps()));
            sleep(1800);
        }
        check("debris float", get(() -> blendermine.client.render.Debris.INSTANCE.drawn) > 10 && get(() -> blendermine.client.render.Debris.INSTANCE.farthest) > 6);
        String[] what = {"all", "without the objects", "without the debris", "all"};
        for (int k = 0; k < what.length; k++) {
            blendermine.client.render.SceneRenderer.without = k == 1 ? id : null;
            blendermine.client.render.Debris.hidden = k == 2;
            sleep(1200);
            long sum = 0;
            for (int i = 0; i < 24; i++) {
                sleep(200);
                sum += mc.getFps();
            }
            log("frames in a second, " + what[k] + ": " + sum / 24);
        }
        check("the block of stone holds", !broken(id).contains("Pierre"));
        teleport(x + 18, y + 3, z + 20, 40, 12);
        sleep(1500);
        shot("medium_23_near");
        openBlender();
        blender("bpy.context.scene.world.blendermine_water.enabled = False");
        check("the game knows that the water is still", until(60, () -> scene().model().water() == null));
        sleep(1500);
        closeBlender();
        sleep(1500);
        check("without the waves, nothing floats and the crate is whole", get(() -> blendermine.client.render.Debris.INSTANCE.drawn) == 0 && !broken(id).contains("Bois"));
        leaveWorld();
    }

    private static java.util.Set<String> broken(String id) {
        return blendermine.server.WorldScenes.get().physics().broken(id);
    }

    /** Waves that go over water: ponds as high as the ground, lower, higher, of one block, and hollows that earlier waves have filled. */
    static void ponds() throws Exception {
        coast();
        server(level -> {
            BlockState water = Blocks.WATER.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
            fill(level, 8, -6, -58, 22, -1, -44, water);
            fill(level, 28, -6, -58, 38, -1, -48, air);
            fill(level, 28, -6, -58, 38, -4, -48, water);
            fill(level, 44, 0, -58, 52, 1, -50, Blocks.STONE_BRICKS.defaultBlockState());
            fill(level, 45, 0, -57, 51, 1, -51, water);
            fill(level, 26, -4, -40, 26, -1, -40, air);
            fill(level, 26, -4, -40, 26, -3, -40, water);
            return null;
        });
        // on each: a place of it, and one of the land, as far from the sea
        double[][] places = {{17.5, 0.1, -55.5}, {33.5, -2.9, -53.5}, {48.5, 2.1, -54.5}, {26.5, -1.9, -39.5}, {16.5, -2.9, -25.5}, {36.5, -5.9, -25.5}};
        String[] names = {"pond", "low pond", "high pond", "hole", "pool", "crater"};
        teleport(x + 28, y + 48, z - 38, 90, 80);
        openBlender();
        blender("""
                import bpy
                bpy.data.objects['Cube'].location = """ + at(70, 30, 0) + """

                bpy.ops.blendermine.water_preset(preset='tsunami')
                w = bpy.context.scene.world.blendermine_water
                w.wave_length, w.wave_spread, w.wave_direction, w.wave_height, w.destruction = 120, 0, 0, 18, 0
                area.ui_type = 'MC_VIEW_3D'
                """);
        until(90, () -> WorldFeed.INSTANCE.complete());
        check("worked out for Blender", until(60, () -> result() != null && !result().empty()));
        blender("bpy.ops.blendermine.player_view()\narea.spaces.active.shading.type = 'MATERIAL'");
        for (int frame : new int[] {1, 60, 90, 120, 180, 240}) {
            blender("bpy.context.scene.frame_set(" + frame + ")");
            sleep(frame == 1 ? 20000 : 5000);
            shot("ponds_blender_" + String.format("%03d", frame));
        }
        closeBlender();
        teleport(x + 28, y + 48, z - 38, 90, 89);
        double[] missing = new double[names.length], longest = new double[names.length], least = new double[names.length];
        check("the wave is worked out", until(60, () -> result() != null && !result().empty()));
        int over = 0, shots = 0;
        long last = System.nanoTime();
        for (int i = 0; i < 600; i++) {
            double[] here = get(() -> {
                double[] found = new double[names.length * 2];
                for (int k = 0; k < names.length; k++) {
                    found[k * 2] = height(mc.level, places[k][0], places[k][1], places[k][2]);
                    found[k * 2 + 1] = height(mc.level, places[k][0], 0.1, k == 4 || k == 5 ? -33.5 : -42.5);
                }
                return found;
            });
            long now = System.nanoTime();
            for (int k = 0; k < names.length; k++) {
                double land = here[k * 2 + 1], there = here[k * 2];
                boolean hole = land > (k == 2 ? 4 : 2) && !(there > land - 2);
                missing[k] = hole ? missing[k] + (now - last) / 1e9 : 0;
                longest[k] = Math.max(longest[k], missing[k]);
                least[k] = hole ? Math.max(least[k], land - (there > 0 ? there : 0)) : least[k];
            }
            last = now;
            boolean covered = here[1] > 3 && here[7] > 2;
            over += covered ? 1 : 0;
            if (covered && over % 12 == 1 && shots < 12) {
                shot("ponds_" + String.format("%02d", shots++));
                last = System.nanoTime();
            }
            sleep(50);
        }
        for (int k = 0; k < names.length; k++) {
            check(String.format(Locale.ROOT, "%s: the wave is over it, missing %.2f s at most, by %.1f blocks", names[k], longest[k], least[k]), longest[k] < 1.2);
        }
        check("waves came: " + over, over > 30);
        leaveWorld();
    }

    /** Renders of Blender with MC Renderer: each frame of the timeline has its own blocks and its own water. */
    static void render() throws Exception {
        coast();
        models(18);
        check("the wave is worked out", until(60, () -> result() != null && !result().empty()));
        java.nio.file.Path folder = java.nio.file.Path.of("deluge_render").toAbsolutePath();
        java.nio.file.Files.createDirectories(folder);
        for (int frame : new int[] {1, 90, 135, 2}) {
            java.nio.file.Path file = folder.resolve("frame_" + frame + ".png");
            java.nio.file.Files.deleteIfExists(file);
            blender("""
                    import bpy, math, mathutils
                    s = bpy.context.scene
                    s.render.engine = 'BLENDERMINE_MC'
                    s.render.resolution_x, s.render.resolution_y, s.render.resolution_percentage = 960, 540, 100
                    s.render.image_settings.file_format = 'PNG'
                    s.camera.location = """ + at(40, 13, -4) + """

                    s.camera.rotation_euler = (math.radians(62), 0, math.radians(90))
                    s.camera.data.lens = 24
                    s.frame_set(FRAME)
                    s.render.filepath = 'FILE'
                    bpy.ops.render.render(write_still=True)
                    """.replace("FRAME", "" + frame).replace("FILE", file.toString().replace('\\', '/')));
            check("a render of frame " + frame, until(90, () -> java.nio.file.Files.exists(file)));
            sleep(500);
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(file.toFile());
            java.awt.Color hut = new java.awt.Color(image.getRGB(24, 250)), pool = new java.awt.Color(image.getRGB(925, 268));
            log("frame " + frame + ": hut " + hut + ", pool " + pool);
            check("the hut at frame " + frame, frame == 135 || hut.getRed() > hut.getGreen() == frame < 10);
            check("the pool at frame " + frame, frame == 135 || pool.getBlue() > pool.getRed() + 25 == frame > 10);
        }
        back();
        leaveWorld();
    }

    /** The game is cut short while a house is broken; then {@link #after} opens the world again. */
    static void cut() throws Exception {
        coast();
        models(18);
        until(60, () -> result() != null && !result().empty());
        closeBlender();
        check("broken", until(60, () -> Wrecks.count() > 250));
        sleep(4000);
        command("save-all flush");
        sleep(5000);
        check("on the disk", java.nio.file.Files.exists(world().resolve("blendermine").resolve("flood.nbt")));
        java.nio.file.Files.writeString(mark("cut"), x + " " + y + " " + z);
        log("cut short");
        Runtime.getRuntime().halt(0);
    }

    static void after() throws Exception {
        String[] at = java.nio.file.Files.readString(mark("cut")).split(" ");
        x = Integer.parseInt(at[0]);
        y = Integer.parseInt(at[1]);
        z = Integer.parseInt(at[2]);
        openWorld();
        sleep(1500);
        log("kept " + Wrecks.count() + ", the hut " + block(10, 0, 14, true));
        check("what was broken is remembered, or put back", Wrecks.count() > 250 != block(10, 0, 14, true));
        check("the waves break it again", until(40, () -> Wrecks.count() > 250));
        check("the hut too", !block(10, 0, 14, true));
        String id = get(() -> studio().scenes().iterator().next().entry().id());
        chatCommand("blendermine delete " + id);
        check("and put back when the waves go", until(30, () -> Wrecks.count() == 0));
        check("with what it held", block(10, 0, 14, true) && block(14, 5, 18, true)
                && server(level -> level.getBlockEntity(new BlockPos(x + 11, y, z + 15)) instanceof ChestBlockEntity chest && chest.getItem(3).getCount() == 7));
        leaveWorld();
    }

    /** A closed car goes under the sea, then its door opens: in Blender, then in the world. */
    static void car() throws Exception {
        coast();
        teleport(x + 4, y + 5, z + 6, 110, 25);
        openBlender();
        blender(MODELS + """
                s = bpy.context.scene
                s.frame_start, s.frame_end, s.render.fps = 1, 240, 24
                bpy.data.objects['Cube'].location = FAR
                for f, p in ((1, LAND), (90, DEEP)):
                    body.location = p
                    body.keyframe_insert('location', frame=f)
                for f, turn in ((130, 0), (140, -1.4), (225, -1.4), (235, 0)):
                    door.rotation_euler = (0, 0, turn)
                    door.keyframe_insert('rotation_euler', frame=f)
                bpy.ops.blendermine.water_preset(preset='lake')
                s.frame_set(1)
                """.replace("FAR", at(70, 30, 0)).replace("LAND", at(6, 0.2, 0)).replace("DEEP", at(-22, -7.95, 0)));
        sleep(3000);
        boolean[] dry = new boolean[5];
        int[] frames = {1, 100, 128, 220, 100};
        for (int i = 0; i < frames.length; i++) {
            blender("bpy.context.scene.frame_set(" + frames[i] + ")");
            sleep(1500);
            dry[i] = inside(frames[i] > 1, false);
            log("frame " + frames[i] + ": dry " + dry[i]);
        }
        check("dry under the sea, with water once it is open, dry again back in time", dry[1] && dry[2] && !dry[3] && dry[4]);
        closeBlender();
        int[] seen = new int[4];
        for (int i = 0; i < 120; i++) {
            double frame = get(() -> mc.level.getGameTime() / 20.0 * 24 % 240);
            if (frame > 95 && frame < 122) {
                seen[inside(true, false) ? 0 : 1]++;
                seen[0] += inside(true, true) ? 0 : 100; // the server says the same
            } else if (frame > 205 && frame < 220) {
                seen[inside(true, false) ? 2 : 3]++;
            }
            if (i % 20 == 0) {
                shot("deluge_60_car_" + i / 20);
            }
            sleep(100);
        }
        log("closed: dry " + seen[0] + ", wet " + seen[1] + "; open: dry " + seen[2] + ", wet " + seen[3]);
        check("the same while it plays in the world", seen[0] > 3 && seen[0] < 100 && seen[1] == 0 && seen[2] == 0 && seen[3] > 2);
        // in it, at the bottom of the sea
        command("gamemode survival @p");
        boolean swam = false, wet = false;
        int there = 0;
        for (int i = 0; i < 150; i++) {
            double frame = get(() -> mc.level.getGameTime() / 20.0 * 24 % 240);
            if (frame > 96 && frame < 100) {
                teleport(x - 19, y - 8, z - 1.5, 90, 0);
            } else if (frame > 106 && frame < 124) {
                there++;
                swam |= get(() -> mc.player.isInWater());
                if (there == 3) {
                    shot("deluge_61_in_the_car");
                }
            } else if (frame > 210 && frame < 220) {
                wet |= get(() -> mc.player.isInWater());
            }
            sleep(100);
        }
        check("the player is in the car without swimming: " + there, there >= 3 && !swam);
        check("and swims once it is open", wet);
        leaveWorld();
    }

    private static boolean inside(boolean under, boolean there) throws Exception {
        double px = x + (under ? -22 : 6) + 3, py = y + (under ? -7.95 : 0.2) + 1.2, pz = z - 1.5;
        return there ? server(level -> Waters.dry(level, px, py, pz)) : get(() -> Waters.dry(mc.level, px, py, pz));
    }

    private static java.nio.file.Path mark(String name) {
        return java.nio.file.Path.of(System.getProperty("blendermine.home"), "mod/core/build/probe/flood_" + name);
    }

    /** Two players: who has the world, and the waves of Blender in it. */
    static void host() throws Exception {
        for (String name : new String[] {"open", "seen", "end"}) {
            java.nio.file.Files.deleteIfExists(mark(name));
        }
        coast();
        mc.getSingleplayerServer().submit(() -> {
            mc.getSingleplayerServer().setUsesAuthentication(false); // the test players have no account
            try {
                mc.getSingleplayerServer().getConnection().startTcpServerListener(java.net.InetAddress.getLoopbackAddress(), 25598);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }).get();
        models(18);
        until(60, () -> result() != null && !result().empty());
        closeBlender();
        check("broken on the server", until(60, () -> Wrecks.count() > 250));
        java.nio.file.Files.writeString(mark("part"), x + " " + y + " " + z);
        java.nio.file.Files.move(mark("part"), mark("open"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        check("another player", until(240, () -> mc.level.players().size() > 1));
        sleep(2000);
        command("gamemode spectator @a");
        command("tp @a " + (x + 34) + " " + (y + 22) + " " + (z + 4) + " 90 35");
        check("they have seen it", until(120, () -> java.nio.file.Files.exists(mark("seen"))));
        openBlender();
        blender("bpy.context.scene.world.blendermine_water.enabled = False");
        sleep(1500);
        closeBlender();
        check("put back", until(20, () -> Wrecks.count() == 0));
        check("the other player is done", until(120, () -> java.nio.file.Files.exists(mark("end"))));
        leaveWorld();
    }

    static void guest() throws Exception {
        check("a host", until(400, () -> java.nio.file.Files.exists(mark("open"))));
        String[] at = java.nio.file.Files.readString(mark("open")).split(" ");
        x = Integer.parseInt(at[0]);
        y = Integer.parseInt(at[1]);
        z = Integer.parseInt(at[2]);
        client(() -> net.minecraft.client.gui.screens.ConnectScreen.startConnecting(new net.minecraft.client.gui.screens.TitleScreen(), mc,
                new net.minecraft.client.multiplayer.resolver.ServerAddress("127.0.0.1", 25598),
                new net.minecraft.client.multiplayer.ServerData("test", "127.0.0.1:25598", net.minecraft.client.multiplayer.ServerData.Type.OTHER), false, null));
        check("joined", until(60, () -> mc.player != null && mc.gui.screen() == null));
        check("where the waves are", until(60, () -> mc.player.distanceToSqr(x + 34, y + 22, z + 4) < 100));
        check("worked out here too", until(60, () -> result() != null && !result().empty()));
        sleep(5000);
        for (int i = 0; i < 3; i++) {
            log(stateHere());
            shot("deluge_50_guest_" + i);
            sleep(900);
        }
        check("the same blocks are gone: " + get(() -> ClientWrecks.INSTANCE.count()), get(() -> ClientWrecks.INSTANCE.count()) > 250 && !blockHere(10, 0, 14) && blockHere(10, 0, -14));
        double crater = get(() -> height(mc.level, x + 36.5 - x, -5.9, -25.5)), closed = get(() -> height(mc.level, 14.5, 0.1, -9.5));
        check("the crater is full, the closed house dry: " + crater, crater > -0.3 && Double.isNaN(closed));
        java.nio.file.Files.createFile(mark("seen"));
        check("put back here too", until(90, () -> blockHere(10, 0, 14) && blockHere(8, 8, 32) && ClientWrecks.INSTANCE.count() == 0));
        shot("deluge_51_guest_after");
        leaveWorld();
        java.nio.file.Files.createFile(mark("end"));
    }

    private static boolean blockHere(int dx, int dy, int dz) {
        return get(() -> !mc.level.getBlockState(new BlockPos(x + dx, y + dy, z + dz)).isAir());
    }

    private static String stateHere() throws Exception {
        return state();
    }

    /** An animation that plays in the world, again and again; then the game is closed in the middle of it. */
    static void loops() throws Exception {
        coast();
        teleport(x + 34, y + 22, z + 4, 90, 35);
        openBlender();
        blender("""
                import bpy
                s = bpy.context.scene
                bpy.data.objects['Cube'].location = """ + at(70, 30, 0) + """

                s.frame_start, s.frame_end, s.render.fps = 1, 240, 24
                bpy.ops.blendermine.water_preset(preset='tsunami')
                w = s.world.blendermine_water
                w.wave_length, w.wave_spread, w.wave_direction = 120, 0, 0
                for frame, height in ((1, 0), (30, 0), (70, 20), (130, 20), (170, 0)):
                    w.wave_height = height
                    s.world.keyframe_insert('blendermine_water.wave_height', frame=frame)
                s.frame_set(1)
                """);
        until(60, () -> result() != null && !result().empty());
        sleep(2000);
        closeBlender();
        check("animated", scene().model().animation() != null && scene().model().animation().changesWater());
        int whole = 0, broken = 0, turns = 0, full = 0, dry = 0;
        boolean was = true;
        for (int i = 0; i < 130; i++) {
            boolean there = block(10, 0, 14, true);
            whole += there ? 1 : 0;
            broken += there ? 0 : 1;
            turns += there != was ? 1 : 0;
            was = there;
            double pool = water(16.5, -2.9, -25.5, false);
            full += pool > -0.5 ? 1 : 0;
            dry += Double.isNaN(pool) ? 1 : 0;
            if (i % 12 == 0 && i < 100) {
                shot("deluge_40_loop_" + String.format("%02d", i / 12));
            }
            sleep(200);
        }
        log("the hut was whole " + whole + " times, broken " + broken + ", " + turns + " changes; the pool full " + full + " times, dry " + dry);
        check("it breaks and is whole again with each loop", whole > 10 && broken > 10 && turns >= 4);
        check("the pool fills and is dry again", full > 10 && dry > 10);
        check("broken now", until(20, () -> Wrecks.count() > 200));
        // with F9
        key(InputConstants.KEY_F9);
        check("drawn by Blender", until(90, () -> GameView.INSTANCE.active()));
        until(90, () -> WorldFeed.INSTANCE.complete());
        long begin = System.currentTimeMillis();
        for (int i = 0; i < 60 && bright(0.5, 0.75) < 12; i++) { // the shaders of Blender are made once
            sleep(1000);
        }
        log("drawn after " + (System.currentTimeMillis() - begin) + " ms");
        sleep(6000);
        for (int i = 0; i < 8; i++) {
            shot("deluge_41_f9_" + i);
            sleep(1500);
        }
        key(InputConstants.KEY_F9);
        sleep(1000);
        until(20, () -> Wrecks.count() > 200);
        leaveWorld();
        openWorld();
        check("back in the world", until(30, () -> studio() != null && Waters.at(mc.level, x, z) != null));
        int[] seen = new int[2];
        for (int i = 0; i < 80; i++) {
            seen[block(10, 0, 14, true) ? 1 : 0]++;
            sleep(200);
        }
        check("it goes on after the world was closed: whole " + seen[1] + ", broken " + seen[0], seen[0] > 5 && seen[1] > 5);
        command("blendermine hide");
        sleep(1000);
        leaveWorld();
    }
}
