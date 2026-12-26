package blendermine.core.water;

import blendermine.core.link.Message;
import blendermine.core.world.SceneEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Map;

/** What a wave does to a little world made here, without Minecraft nor Blender: gradlew :core:delugeProbe */
public final class DelugeProbe {
    private static final int N = Ground.N, SHORE = 80, SEA = 40;
    private static final short AIR = 0, STONE = Ground.cell(7, false, true, false, 0, 0), WATER = Ground.cell(0, true, false, true, 0, 0),
            WOOD = Ground.cell(7, false, true, false, 3, 0), GLASS = Ground.cell(7, false, true, true, 1, 0), IRON_GLASS = Ground.cell(7, false, true, true, 0, 0),
            LEAVES = Ground.cell(0, false, true, true, 2, 0), DOOR = Ground.cell(Ground.WALL_X, false, true, true, 0, 0);
    private static int failed;

    private static Ground ground;

    private static void fill(int x0, int y0, int z0, int x1, int y1, int z1, short cell) {
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    ground.set(x, y, z, cell);
                }
            }
        }
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "ok      " : "FAILED  ") + what);
        failed += ok ? 0 : 1;
    }

    private static Story story(float height) {
        JsonObject json = Message.json("water");
        JsonArray names = new JsonArray(), values = new JsonArray();
        Map.of("enabled", 1F, "wave_height", height, "wave_length", 180F, "wave_speed", 1.5F, "wave_spread", 0F, "flood", 96F, "choppiness", 1F).forEach((name, value) -> {
            names.add(name);
            values.add(value);
        });
        json.add("names", names);
        json.add("values", values);
        SceneEntry entry = new SceneEntry("test", "Test", "minecraft:overworld", 0, 64, 0, 0, 1, "", false, true, false, "", 1, 0, "");
        WaterState state = Story.at(entry, new Water(Message.of(json)), null, null, false, 0);
        return state.story;
    }

    private static final Deluge.Sea COAST = new Deluge.Sea() {
        @Override
        public double far(double x, double z) {
            double far = Math.max(0, x - SHORE);
            return far > 96 ? -1 : far;
        }

        @Override
        public int level(int x, int z) {
            return x - SHORE > 96 ? Flood.NONE : SEA;
        }
    };

    /** The longest time, in seconds, that a wave is seen over the land around a place of this kind and not over it. */
    private static double hole(Deluge.Result r, Story story, boolean hollow) {
        double longest = 0;
        for (int c = 0; c < Ground.CORE * Ground.CORE; c++) {
            int x = r.x0 + c % Ground.CORE, z = r.z0 + c / Ground.CORE;
            double far = COAST.far(x + 0.5, z + 0.5);
            for (int i = r.first[c]; i < r.first[c + 1]; i++) {
                float stays = r.hold[i * 20];
                if (r.ceiling[i] != Deluge.OPEN || (stays != Deluge.NONE) != hollow || far < 0) {
                    continue;
                }
                double since = 0, over = Math.max(stays, r.floor[i]) + 1;
                for (int k = 0; k < story.steps(); k++) {
                    WaterState state = story.at(k);
                    double wave = SEA + Deluge.STILL + state.offset(x + 0.5, z + 0.5, state.open(0, far));
                    since = wave > over && r.level(i, wave, k * story.step()) < wave - 1 ? since + story.step() : 0;
                    longest = Math.max(longest, since);
                }
            }
        }
        return longest;
    }

    private static int place(Deluge.Result r, int x, double y, int z) {
        return r.at(x, y, z);
    }

    private static void wall(MeshWalls walls, double x0, double y0, double z0, double x1, double y1, double z1) {
        if (x0 == x1) {
            walls.add(x0, y0, z0, x0, y1, z0, x0, y1, z1);
            walls.add(x0, y0, z0, x0, y1, z1, x0, y0, z1);
        } else if (z0 == z1) {
            walls.add(x0, y0, z0, x0, y1, z0, x1, y1, z0);
            walls.add(x0, y0, z0, x1, y1, z0, x1, y0, z0);
        } else {
            walls.add(x0, y0, z0, x1, y0, z0, x1, y0, z1);
            walls.add(x0, y0, z0, x1, y0, z1, x0, y0, z1);
        }
    }

    /** A river that comes from a sea outside of the square, and one whose middle is a few blocks wide: the waves come by them. */
    private static void river(Story story) {
        for (boolean outside : new boolean[] {true, false}) {
            Ground before = ground;
            ground = new Ground(0, 0, 0, 96);
            fill(0, 0, 0, N - 1, SEA + 1, N - 1, STONE);
            fill(0, SEA - 5, 120, N - 1, SEA, 129, WATER);
            fill(0, SEA + 1, 120, N - 1, SEA + 1, 129, AIR);
            fill(140, SEA - 5, 160, 150, SEA, 170, WATER); // a pond
            Deluge.Result r = Deluge.work(ground, story, new Deluge.Sea() {
                @Override
                public double far(double x, double z) {
                    double far = Math.abs(z - 125.5) + (outside ? 3 + x / 3 : 0.4 + Math.abs(x - 128) / 3);
                    return far > 96 ? -1 : far;
                }

                @Override
                public int level(int x, int z) {
                    return SEA;
                }
            });
            ground = before;
            String what = outside ? "a river from a sea farther away" : "a river with little of the sea in it";
            boolean all = true;
            for (int x = 64; x < 192; x++) {
                all &= r.sea[r.column(x, 125)];
            }
            check(what + " has its waves", all && !r.sea[r.column(145, 165)]);
            check(what + " floods the land", place(r, 100, SEA + 2, 116) >= 0 && place(r, 100, SEA + 2, 133) >= 0);
        }
    }

    /** Between two waves, water stays over the ground; small waves are as they were. */
    private static void bed() {
        boolean wet = true, same = true, rises = true;
        for (int depth = 1; depth < 16; depth++) {
            int deep = depth;
            float fall = Shore.fall(new Shore.Blocks() {
                @Override
                public boolean open(int x, int z) {
                    return true;
                }

                @Override
                public int depth(int x, int z) {
                    return Math.min(deep, Shore.REACH);
                }

                @Override
                public int deep(int x, int z) {
                    return deep;
                }
            }, 0, 0);
            double last = 0;
            for (double wave = 0; wave < 20; wave += 0.25) {
                double held = WaterState.held(-wave, fall, false);
                wet &= held > -(depth - 1 / 9.0) + 0.05;
                rises &= held <= last + 1e-9 && last - held < 0.2501;
                same &= WaterState.held(wave, fall, false) == wave && (wave > 0.25 * depth || held == -wave);
                last = held;
            }
        }
        check("a hollow between waves leaves water in its bed", wet && rises);
        check("low waves and crests are not changed", same);
    }

    public static void main(String[] args) {
        ground = new Ground(0, 0, 0, 96);
        int land = SEA + 1; // the highest block of the land
        fill(0, 0, 0, N - 1, 10, N - 1, STONE);
        fill(0, 11, 0, SHORE - 1, SEA, N - 1, WATER);
        fill(SHORE, 11, 0, N - 1, land, N - 1, STONE);
        // a crater, 12 wide and 8 deep
        fill(100, land - 7, 100, 111, land, 111, AIR);
        // a closed house of stone with a window, and one whose door is open; both 9 wide
        for (int z : new int[] {70, 130}) {
            fill(95, land + 1, z, 103, land + 6, z + 8, STONE);
            fill(96, land + 1, z + 1, 102, land + 5, z + 7, AIR);
            ground.set(95, land + 2, z + 4, IRON_GLASS);
        }
        ground.set(103, land + 1, 134, AIR);
        ground.set(103, land + 2, 134, AIR);
        ground.set(103, land + 1, 74, DOOR);
        ground.set(103, land + 2, 74, DOOR);
        fill(97, land - 3, 131, 99, land, 133, AIR); // a cellar in the open one
        // a hut of wood with a window, and a roof of stone
        fill(95, land + 1, 150, 101, land + 4, 156, WOOD);
        fill(96, land + 1, 151, 100, land + 4, 155, AIR);
        fill(95, land + 5, 150, 101, land + 5, 156, STONE);
        ground.set(95, land + 2, 153, GLASS);
        // a tree higher than the wave
        fill(98, land + 1, 90, 98, land + 22, 90, WOOD);
        fill(96, land + 19, 88, 100, land + 24, 92, LEAVES);
        // the same far from the sea, where the wave is weak
        fill(170, land + 1, 90, 170, land + 6, 90, WOOD);
        // a cave that opens on the land, then goes down
        fill(110, land - 15, 120, 111, land, 121, AIR);
        fill(112, land - 15, 120, 130, land - 12, 121, AIR);
        // ponds that the sea does not touch: as high as it, and higher
        fill(140, land, 100, 152, land, 112, AIR);
        fill(140, SEA - 5, 100, 152, SEA, 112, WATER);
        fill(140, land - 3, 70, 148, land, 78, WATER);
        // a low way from the sea, and a pond on it, its water up to the ground
        fill(141, land, 170, 175, land, 190, AIR);
        fill(SHORE, land, 186, 175, land, 190, AIR);
        fill(150, SEA - 5, 172, 162, SEA, 184, WATER);
        // a long ditch that goes on beyond the square, and beyond the reach of the waves
        fill(135, land - 4, 116, N - 1, land, 117, AIR);
        // one that nothing reaches
        fill(110, land - 15, 180, 130, land - 12, 185, AIR);
        // a pool of a mesh, its walls in the middle of blocks: 5.4 by 5.4, 1.8 high, on the ground
        MeshWalls walls = new MeshWalls(ground);
        double px = 120.3, pz = 150.3, py = land + 1.02;
        wall(walls, px, py, pz, px + 5.4, py, pz + 5.4);
        wall(walls, px, py, pz, px, py + 1.8, pz + 5.4);
        wall(walls, px + 5.4, py, pz, px + 5.4, py + 1.8, pz + 5.4);
        wall(walls, px, py, pz, px + 5.4, py + 1.8, pz);
        wall(walls, px, py, pz + 5.4, px + 5.4, py + 1.8, pz + 5.4);
        // a closed box
        double bx = 120.3, bz = 80.3;
        for (double h : new double[] {0, 3.4}) {
            wall(walls, bx, py + h, bz, bx + 5.4, py + h, bz + 5.4);
            wall(walls, bx + h / 3.4 * 5.4, py, bz, bx + h / 3.4 * 5.4, py + 3.4, bz + 5.4);
            wall(walls, bx, py, bz + h / 3.4 * 5.4, bx + 5.4, py + 3.4, bz + h / 3.4 * 5.4);
        }
        ground.walls(walls);

        Story story = story(35);
        Deluge.Result r = Deluge.work(ground, story, COAST);
        System.out.printf("%d steps of %.3f s, %d places, %d broken, %d walls, %d ms%n", story.steps(), story.step(), r.count, r.when.length, r.walls.length / 3, r.spent);
        int crater = place(r, 105, land - 6.5, 105);
        check("the crater is reached", crater >= 0);
        float[] h = r.hold;
        System.out.printf("crater: floor %.2f, stays %.2f, from %.2f, at %.2f s, %.2f a second%n", r.floor[crater], h[crater * 20], h[crater * 20 + 1], h[crater * 20 + 2], h[crater * 20 + 3]);
        check("it stays full up to the land", Math.abs(h[crater * 20] - (land + 1 - 1 / 9.0)) < 0.02);
        check("dry at the beginning", r.level(crater, -100, 0) < r.floor[crater]);
        check("full at the end", Math.abs(r.level(crater, -100, 120) - (land + 1 - 1 / 9.0)) < 0.02);
        check("the land is dry when the wave is gone", r.level(place(r, 115, land + 1, 105), SEA, 120) < land + 1);
        check("the closed house is dry", place(r, 99, land + 1, 74) < 0 && place(r, 99, land + 4, 74) < 0);
        int open = place(r, 99, land + 1, 135);
        check("the open one is not", open >= 0 && h[open * 20] == Deluge.NONE);
        int cellar = place(r, 98, land - 2.9, 132);
        check("its cellar keeps water", cellar >= 0 && Math.abs(h[cellar * 20] - (land + 1 - 1 / 9.0)) < 0.02);
        int hut = 0, roof = 0, tree = 0, far = 0, other = 0;
        float hutAt = 1e9F, roofAt = 1e9F;
        for (int i = 0; i < r.when.length; i++) {
            int x = r.broken[i * 3], y = r.broken[i * 3 + 1], z = r.broken[i * 3 + 2];
            if (z >= 150 && z <= 156 && x <= 101 && y <= land + 4) {
                hut++;
                hutAt = Math.min(hutAt, r.when[i]);
            } else if (z >= 150 && z <= 156 && x <= 101) {
                roof++;
                roofAt = Math.min(roofAt, r.when[i]);
            } else if (z >= 88 && z <= 92 && x <= 100) {
                tree++;
            } else if (x == 170) {
                far++;
            } else {
                other++;
            }
        }
        System.out.printf("hut %d from %.2f s, its roof %d from %.2f s, tree %d, far %d, other %d%n", hut, hutAt, roof, roofAt, tree, far, other);
        check("the hut of wood goes", hut == 7 * 7 * 4 - 5 * 5 * 4);
        check("its roof of stone falls after", roof == 49 && roofAt > hutAt);
        check("the whole tree goes, higher than the wave", tree >= 22 + 5 * 5 * 6 - 6);
        check("far from the sea, wood holds", far == 0);
        check("nothing else breaks", other == 0);
        check("in the hut, the ground is wet after", place(r, 98, land + 1, 153) >= 0 && h[place(r, 98, land + 1, 153) * 20 + 2] >= hutAt);
        int cave = place(r, 128, land - 14.5, 120);
        check("the cave is full", cave >= 0 && h[cave * 20] > land);
        check("the closed cave is dry", place(r, 120, land - 14.5, 182) < 0);
        int ditch = place(r, 186, land - 3.5, 116), near = place(r, 150, land - 3.5, 117);
        check("a long ditch keeps its water, also out of reach of the waves", ditch >= 0 && near >= 0 && Math.abs(h[ditch * 20] - (land + 1 - 1 / 9.0)) < 0.05 && h[near * 20] == h[ditch * 20]);
        int pool = place(r, 123, py + 0.3, 153);
        check("the pool of a mesh keeps water", pool >= 0 && h[pool * 20] > py + 1);
        if (pool >= 0) {
            System.out.printf("pool: floor %.2f, stays %.2f%n", r.floor[pool], h[pool * 20]);
            double area = 0;
            for (int z = 149; z < 158; z++) {
                StringBuilder row = new StringBuilder();
                for (int x = 119; x < 128; x++) {
                    int c = r.column(x, z);
                    double part = 0;
                    for (int i = r.first[c]; i < r.first[c + 1]; i++) {
                        if (h[i * 20] == h[pool * 20]) {
                            part = r.part[i] == 0 ? 1 : Long.bitCount(r.part[i]) / 64.0;
                        }
                    }
                    area += part;
                    row.append(String.format(" %.2f", part));
                }
                System.out.println(row);
            }
            check("as wide as the mesh: " + area, Math.abs(area - 5.4 * 5.4) < 1.5);
        }
        check("the closed box is dry", place(r, 123, py + 1.4, 83) < 0);
        int glass = 0;
        for (int i = 0; i < r.walls.length; i += 3) {
            glass += r.walls[i + 1] == Deluge.EAST && r.walls[i + 2] == land + 2 ? 1 : 0;
        }
        check("water is seen through the windows: " + glass, glass >= 2);
        int wet = 0, high = 0, low = 0;
        for (int i = 0; i < 169; i++) {
            wet += place(r, 140 + i % 13, land + 0.5, 100 + i / 13) >= 0 ? 1 : 0;
            low += place(r, 150 + i % 13, land + 0.5, 172 + i / 13) >= 0 ? 1 : 0;
            high += i % 13 < 9 && i / 13 < 9 && place(r, 140 + i % 13, land + 1.1, 70 + i / 13) >= 0 ? 1 : 0;
        }
        check("the wave goes over the whole pond: " + wet + " of 169", wet == 169);
        check("and over the one without an edge: " + low, low == 169);
        check("and over the higher one: " + high + " of 81", high == 81);
        for (float waves : new float[] {35, 12, 7}) {
            Story each = story(waves);
            Deluge.Result found = waves == 35 ? r : Deluge.work(ground, each, COAST);
            double hollows = hole(found, each, true), lands = hole(found, each, false);
            check(String.format("no hole in a wave of %.0f: %.2f s over hollows, %.2f s elsewhere", waves, hollows, lands), hollows < 1.5 && lands < 1.5);
        }
        Deluge.Result weak = Deluge.work(ground, story(5), COAST);
        check("a low wave breaks no wood: " + weak.when.length, weak.when.length <= 4);
        river(story);
        bed();
        long times = 0;
        for (int i = 0; i < 5; i++) {
            times += Deluge.work(ground, story, COAST).spent;
        }
        System.out.println("warm: " + times / 5 + " ms");
        System.out.println(failed == 0 ? "PASSED" : failed + " FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
