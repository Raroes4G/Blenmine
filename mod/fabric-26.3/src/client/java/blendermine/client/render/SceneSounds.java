package blendermine.client.render;

import blendermine.BlenderMine;
import blendermine.client.BlenderMineClient;
import blendermine.client.bridge.WorldFeed;
import blendermine.core.client.ClientScene;
import blendermine.core.client.Studio;
import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.lwjgl.openal.AL10;
import org.lwjgl.system.MemoryUtil;

/**
 * The speakers of Blender: their sound loops where they stand in the world, louder as one comes near. Through OpenAL,
 * which the game opened, with its listener: the volume of the blocks applies.
 */
public final class SceneSounds {
    private static final double MAX_DISTANCE = 48;

    private static final class Playing {
        int source = -1;
        String buffer;
        boolean paused;
    }

    private static final Map<String, Integer> buffers = new HashMap<>();
    private static final Map<String, Playing> playing = new HashMap<>();
    private static boolean broken;

    private SceneSounds() {}

    /** For the tests. */
    public static int playing() {
        return (int) playing.values().stream().filter(p -> p.source >= 0).count();
    }

    public static void tick(Minecraft mc) {
        Studio studio = BlenderMineClient.studio();
        if (broken || studio == null || mc.level == null) {
            clear();
            return;
        }
        try {
            String dimension = mc.level.dimension().identifier().toString();
            Vec3 ear = mc.gameRenderer.mainCamera().position();
            float gain = mc.options.getFinalSoundSourceVolume(SoundSource.BLOCKS);
            Set<String> wanted = new HashSet<>();
            for (ClientScene scene : studio.scenes()) {
                if (scene.model() == null || !scene.entry().shownIn(dimension)) {
                    continue;
                }
                JsonArray speakers = scene.model().speakers();
                Matrix4d toWorld = WorldFeed.sceneToWorld(scene.entry());
                for (int i = 0; i < speakers.size(); i++) {
                    JsonArray s = speakers.get(i).getAsJsonArray();
                    Vector3d at = toWorld.transformPosition(new Vector3d(s.get(0).getAsDouble(), s.get(1).getAsDouble(), s.get(2).getAsDouble()));
                    double reach = Math.min(s.get(6).getAsDouble() * scene.entry().scale(), MAX_DISTANCE);
                    if (at.distance(ear.x, ear.y, ear.z) > reach + 4) {
                        continue;
                    }
                    String key = scene.entry().id() + "/" + i, sound = s.get(3).getAsString();
                    Message data = scene.model().sound(sound);
                    if (data == null) {
                        continue;
                    }
                    String bufferKey = scene.entry().id() + "/" + sound + "#" + System.identityHashCode(data);
                    Playing p = playing.computeIfAbsent(key, k -> new Playing());
                    if (p.source < 0 || !bufferKey.equals(p.buffer)) {
                        stop(p);
                        p.source = AL10.alGenSources();
                        AL10.alSourcei(p.source, AL10.AL_BUFFER, buffer(bufferKey, data));
                        AL10.alSourcei(p.source, AL10.AL_LOOPING, AL10.AL_TRUE);
                        AL10.alSourcef(p.source, AL10.AL_ROLLOFF_FACTOR, 1);
                        AL10.alSourcef(p.source, AL10.AL_REFERENCE_DISTANCE, 0);
                        AL10.alSourcef(p.source, AL10.AL_MAX_DISTANCE, (float) reach);
                        AL10.alSourcef(p.source, AL10.AL_PITCH, Math.clamp(s.get(5).getAsFloat(), 0.1F, 4));
                        AL10.alSource3f(p.source, AL10.AL_POSITION, (float) at.x, (float) at.y, (float) at.z);
                        AL10.alSourcef(p.source, AL10.AL_GAIN, s.get(4).getAsFloat() * gain);
                        sync(p, s);
                        AL10.alSourcePlay(p.source);
                        p.buffer = bufferKey;
                    }
                    AL10.alSource3f(p.source, AL10.AL_POSITION, (float) at.x, (float) at.y, (float) at.z);
                    AL10.alSourcef(p.source, AL10.AL_GAIN, Math.clamp(s.get(4).getAsFloat(), 0, 4) * gain);
                    if (mc.isPaused() != p.paused) {
                        p.paused = mc.isPaused();
                        if (p.paused) {
                            AL10.alSourcePause(p.source);
                        } else {
                            sync(p, s);
                            AL10.alSourcePlay(p.source);
                        }
                    }
                    wanted.add(key);
                }
            }
            float music = mc.options.getFinalSoundSourceVolume(SoundSource.MUSIC);
            for (Zones.Music one : Zones.music()) {
                ClientScene scene = studio.scene(one.entry().id());
                Message data = scene == null || scene.model() == null ? null : scene.model().sound(one.sound());
                if (data == null) {
                    continue;
                }
                String bufferKey = scene.entry().id() + "/" + one.sound() + "#" + System.identityHashCode(data);
                Playing p = playing.computeIfAbsent(one.key(), k -> new Playing());
                if (p.source < 0 || !bufferKey.equals(p.buffer)) {
                    stop(p);
                    p.source = AL10.alGenSources();
                    AL10.alSourcei(p.source, AL10.AL_BUFFER, buffer(bufferKey, data));
                    AL10.alSourcei(p.source, AL10.AL_LOOPING, AL10.AL_TRUE);
                    AL10.alSourcei(p.source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE); // in the ears, wherever one is
                    AL10.alSourcef(p.source, AL10.AL_ROLLOFF_FACTOR, 0);
                    AL10.alSource3f(p.source, AL10.AL_POSITION, 0, 0, 0);
                    AL10.alSourcef(p.source, AL10.AL_GAIN, 0);
                    AL10.alSourcePlay(p.source);
                    p.buffer = bufferKey;
                    p.paused = false;
                }
                AL10.alSourcef(p.source, AL10.AL_GAIN, Math.clamp(one.volume(), 0, 2) * music);
                if (mc.isPaused() != p.paused) {
                    p.paused = mc.isPaused();
                    if (p.paused) {
                        AL10.alSourcePause(p.source);
                    } else {
                        AL10.alSourcePlay(p.source);
                    }
                }
                wanted.add(one.key());
            }
            for (Iterator<Map.Entry<String, Playing>> it = playing.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Playing> e = it.next();
                if (!wanted.contains(e.getKey())) {
                    stop(e.getValue());
                    it.remove();
                }
            }
        } catch (RuntimeException | LinkageError e) {
            BlenderMine.LOG.warn("The speakers of Blender cannot be heard", e);
            broken = true;
            clear();
        }
    }

    /** The sound of a film starts where its images are: they follow the same clock (see ImageTexture). */
    private static void sync(Playing p, JsonArray speaker) {
        double period = speaker.size() > 7 ? speaker.get(7).getAsDouble() : 0;
        if (period > 0) {
            AL10.alSourcef(p.source, org.lwjgl.openal.AL11.AL_SEC_OFFSET, (float) (System.nanoTime() / 1e9 % period));
        }
    }

    private static int buffer(String key, Message data) {
        Integer known = buffers.get(key);
        if (known != null) {
            return known;
        }
        ByteBuffer samples = data.blob();
        ByteBuffer direct = MemoryUtil.memAlloc(samples.remaining());
        try {
            direct.put(samples.duplicate()).flip();
            int buffer = AL10.alGenBuffers();
            AL10.alBufferData(buffer, AL10.AL_FORMAT_MONO16, direct, Math.clamp(data.integer("rate"), 8000, 48000));
            buffers.put(key, buffer);
            return buffer;
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    private static void stop(Playing p) {
        if (p.source >= 0) {
            AL10.alSourceStop(p.source);
            AL10.alDeleteSources(p.source);
            p.source = -1;
        }
    }

    /** The world is left, or Blender changed the sounds. */
    public static void clear() {
        try {
            playing.values().forEach(SceneSounds::stop);
            playing.clear();
            buffers.values().forEach(AL10::alDeleteBuffers);
            buffers.clear();
        } catch (RuntimeException | LinkageError e) {
            playing.clear();
            buffers.clear();
        }
    }
}
