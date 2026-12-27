package blendermine.core.link;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The images of a scene are most of its memory: 16 MB for one of 2048 x 2048, and a model has dozens of them. They are kept compressed, and
 * once for all: the world, the game and the Blender of the same computer have the same ones.
 */
public final class Packer {
    /** What is smaller stays as it is. */
    private static final int SMALL = 1 << 16;
    private static final int THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 3);
    /** How many wait to be compressed: whoever brings more waits too, rather than filling the memory. */
    private static final Semaphore ROOM = new Semaphore(THREADS + 2);
    private static final ExecutorService WORK = Executors.newFixedThreadPool(THREADS, task -> {
        Thread thread = new Thread(task, "Blenmine images");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    private record Key(int length, long first, long second) {}

    private static final Map<Key, WeakReference<Message>> KNOWN = new HashMap<>();

    private Packer() {}

    /** The same message, or one from before that says the same; compressed soon. */
    public static Message keep(Message message) {
        byte[] body = message.raw();
        if (body == null || body.length < SMALL) {
            return message;
        }
        CRC32C one = new CRC32C();
        CRC32 other = new CRC32();
        one.update(body);
        other.update(body);
        Key key = new Key(body.length, one.getValue(), other.getValue());
        synchronized (KNOWN) {
            WeakReference<Message> known = KNOWN.get(key);
            Message same = known == null ? null : known.get();
            if (same != null) {
                return same;
            }
            KNOWN.values().removeIf(entry -> entry.get() == null);
            KNOWN.put(key, new WeakReference<>(message));
        }
        ROOM.acquireUninterruptibly();
        WORK.execute(() -> {
            try {
                message.pack();
            } finally {
                ROOM.release();
            }
        });
        return message;
    }

    /** Null when it would hardly be smaller. */
    static byte[] deflate(byte[] body) {
        byte[] out = new byte[body.length / 8 * 7];
        Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
        try {
            deflater.setInput(body);
            deflater.finish();
            int size = 0;
            while (!deflater.finished()) {
                if (size == out.length) {
                    return null;
                }
                size += deflater.deflate(out, size, out.length - size);
            }
            return java.util.Arrays.copyOf(out, size);
        } finally {
            deflater.end();
        }
    }

    static byte[] inflate(byte[] packed, int length) {
        byte[] out = new byte[length];
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(packed);
            int size = 0;
            while (size < length && !inflater.finished()) {
                int more = inflater.inflate(out, size, length - size);
                if (more == 0 && inflater.needsInput()) {
                    break;
                }
                size += more;
            }
            if (size != length) {
                throw new IllegalStateException("A compressed message is cut: " + size + " of " + length);
            }
            return out;
        } catch (DataFormatException e) {
            throw new IllegalStateException(e);
        } finally {
            inflater.end();
        }
    }
}
