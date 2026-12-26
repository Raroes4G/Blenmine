package blendermine.client.render;

import blendermine.core.link.Message;
import blendermine.core.water.Deluge;
import blendermine.core.water.Ground;
import blendermine.core.water.WaterState;
import blendermine.water.Waters;
import blendermine.water.Wrecks;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * The blocks that waves break, for who looks. In the game, the server breaks them and says which. While Blender is open, its
 * timeline says where the waves are, and the world of the server stands still: the blocks of this moment are shown here, in
 * the level of the client only, and are again those of the server when Blender closes.
 */
public final class ClientWrecks {
    public static final ClientWrecks INSTANCE = new ClientWrecks();
    private static final int PIECES = 60, SOUNDS = 5, NEAR = 56;

    /** @param broken it is shown broken and the server has it; or the other way round */
    private record Mine(boolean broken, Wrecks.Broken was) {}

    /** What the server has broken, as it was. */
    private final Map<String, Long2ObjectOpenHashMap<BlockState>> broken = new HashMap<>();
    /** Where the blocks are others than those of the server. */
    private final Long2ObjectOpenHashMap<Mine> mine = new Long2ObjectOpenHashMap<>();
    /** How far each square is. */
    private final Map<Deluge.Result, Integer> done = new IdentityHashMap<>();
    /** The last changes of the server: their blocks are still to come. */
    private final LongOpenHashSet recent = new LongOpenHashSet();
    private int recentAt;
    private ClientLevel level;
    private boolean working;
    private int ticks;
    /** Blocks that have just changed, for who takes a picture. */
    private int changed;

    private ClientWrecks() {}

    public static void link() {
        Wrecks.clientOriginals = INSTANCE::originals;
        Wrecks.clientOwn = (level, pos) -> INSTANCE.working || INSTANCE.recent.contains(pos.asLong());
    }

    private static String name(Level level) {
        return level.dimension().identifier().toString();
    }

    private Long2ObjectMap<BlockState> originals(Level level) {
        Long2ObjectOpenHashMap<BlockState> out = new Long2ObjectOpenHashMap<>(broken.getOrDefault(name(level), new Long2ObjectOpenHashMap<>()));
        if (level == this.level) {
            mine.forEach((pos, one) -> {
                if (one.broken) {
                    out.put((long) pos, one.was.state());
                }
            });
        }
        return out;
    }

    /** The world is left. */
    public void clear() {
        broken.clear();
        mine.clear();
        done.clear();
        recent.clear();
        level = null;
    }

    /** The server has broken blocks, or put some back. */
    public void receive(Message message) {
        Minecraft mc = Minecraft.getInstance();
        String dimension = message.string("dimension");
        Long2ObjectOpenHashMap<BlockState> known = broken.computeIfAbsent(dimension, key -> new Long2ObjectOpenHashMap<>());
        if (message.flag("all")) {
            known.clear();
        }
        ByteBuffer in = message.blob().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        in.rewind();
        boolean here = mc.level != null && name(mc.level).equals(dimension);
        int pieces = 0, sounds = 0;
        for (int i = message.integer("gone"); i > 0; i--) {
            long place = in.getLong();
            BlockState state = Block.stateById(in.getInt());
            known.put(place, state);
            recent(place);
            if (here && !message.flag("all") && pieces < PIECES) {
                BlockPos pos = BlockPos.of(place);
                Vec3 eyes = mc.gameRenderer.mainCamera().position();
                if (pos.closerToCenterThan(eyes, NEAR) && (place * 0x9E3779B97F4A7C15L >>> 60) < 5) {
                    pieces++;
                    mc.level.addDestroyBlockEffect(pos, state);
                    if (sounds++ < SOUNDS) {
                        mc.level.playLocalSound(pos, state.getSoundType().getBreakSound(), SoundSource.BLOCKS, 1.4F, 0.6F + 0.1F * sounds, false);
                    }
                }
            }
        }
        for (int i = message.integer("back"); i > 0; i--) {
            long place = in.getLong();
            known.remove(place);
            recent(place);
        }
    }

    private void recent(long place) {
        mine.remove(place); // the server says what is there
        recent.add(place);
        recentAt = ticks;
    }

    /** Of a render of Blender, and until when it is shown. */
    private List<WaterState> picture;
    private int pictureUntil;

    /** The picture is not done. */
    void hold() {
        pictureUntil = ticks + 12;
    }

    void tick(Minecraft mc, ClientLevel now) {
        ticks++;
        update(mc, now, ticks < pictureUntil ? picture : null);
    }

    /** @param picture the waters of a render of Blender, or null */
    private void update(Minecraft mc, ClientLevel now, List<WaterState> picture) {
        if (ticks - recentAt > 40) {
            recent.clear();
        }
        if (level != now) {
            mine.clear();
            done.clear();
            level = now;
        }
        List<WaterState> states = picture != null ? picture : Waters.states(now);
        WaterState still = null;
        for (WaterState state : states) {
            still = state.scene != null && state.scene.still() ? state : still;
        }
        working = true;
        try {
            if (still == null) {
                if (!mine.isEmpty()) {
                    for (long place : mine.keySet().toLongArray()) {
                        show(place, broken.getOrDefault(name(now), new Long2ObjectOpenHashMap<>()).containsKey(place));
                    }
                    mine.clear();
                }
                done.clear();
                return;
            }
            follow(mc, states);
        } finally {
            working = false;
        }
    }

    private void follow(Minecraft mc, List<WaterState> states) {
        Vec3 eyes = mc.gameRenderer.mainCamera().position();
        double reach = Math.min(160, mc.options.getEffectiveRenderDistance() * 16);
        Map<Deluge.Result, Integer> wanted = new IdentityHashMap<>();
        for (int x = (int) Math.floor((eyes.x - reach) / Ground.CORE); x <= (eyes.x + reach) / Ground.CORE; x++) {
            for (int z = (int) Math.floor((eyes.z - reach) / Ground.CORE); z <= (eyes.z + reach) / Ground.CORE; z++) {
                Deluge.Result result = Waters.deluge(level, x * Ground.CORE, z * Ground.CORE);
                WaterState state = Waters.over(states, x, z);
                if (result != null) {
                    wanted.put(result, state == null ? 0 : result.broken(state.clock));
                }
            }
        }
        if (done.keySet().equals(wanted.keySet())) {
            wanted.forEach((result, count) -> {
                for (int i = done.get(result); i < count; i++) {
                    show(place(result, i), true);
                }
                for (int i = done.get(result) - 1; i >= count; i--) {
                    show(place(result, i), false);
                }
            });
        } else { // others: everything again
            LongSet all = new LongOpenHashSet();
            wanted.forEach((result, count) -> {
                for (int i = 0; i < count; i++) {
                    all.add(place(result, i));
                }
            });
            for (long place : mine.keySet().toLongArray()) {
                if (mine.get(place) != null && mine.get(place).broken && !all.contains(place)) {
                    show(place, false);
                }
            }
            for (long place : broken.getOrDefault(name(level), new Long2ObjectOpenHashMap<>()).keySet().toLongArray()) {
                if (!all.contains(place)) {
                    show(place, false);
                }
            }
            all.forEach(place -> show(place, true));
        }
        done.clear();
        done.putAll(wanted);
    }

    private static long place(Deluge.Result result, int i) {
        return BlockPos.asLong(result.broken[i * 3], result.broken[i * 3 + 1], result.broken[i * 3 + 2]);
    }

    private void show(long place, boolean gone) {
        Mine own = mine.get(place);
        BlockState original = broken.getOrDefault(name(level), new Long2ObjectOpenHashMap<>()).get(place);
        if ((own != null ? own.broken : original != null) == gone) {
            return;
        }
        BlockPos pos = BlockPos.of(place);
        if (!level.isLoaded(pos)) {
            return;
        }
        changed++;
        if (gone) {
            Wrecks.Broken was = Wrecks.take(level, pos);
            if (own != null) {
                mine.remove(place);
            } else if (was != null) {
                mine.put(place, new Mine(true, was));
            }
        } else if (own != null) {
            Wrecks.put(level, pos, own.was);
            mine.remove(place);
        } else {
            Wrecks.Broken was = new Wrecks.Broken(original, null);
            Wrecks.put(level, pos, was);
            mine.put(place, new Mine(false, was));
        }
    }

    /** Shows the blocks of a render of Blender. Returns how many are others than before. */
    int picture(List<WaterState> states) {
        int before = changed;
        picture = states;
        pictureUntil = ticks + 12;
        if (level != null) {
            update(Minecraft.getInstance(), level, states);
        }
        return changed - before;
    }

    /** How many blocks are shown broken, for the tests. */
    public int count() {
        return (int) mine.values().stream().filter(one -> one.broken).count() + (level == null ? 0 : broken.getOrDefault(name(level), new Long2ObjectOpenHashMap<>()).size())
                - (int) mine.values().stream().filter(one -> !one.broken).count();
    }
}
