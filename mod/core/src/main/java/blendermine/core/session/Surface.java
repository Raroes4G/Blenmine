package blendermine.core.session;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

/** The pixels of one Blender window: the reading side of a lock-free triple buffer. */
public final class Surface {
    private final SharedFile file;
    private final int capacity;
    public final int window, generation;
    private int front = 2;
    private int sequence;

    private Surface(SharedFile file, int window, int generation, int capacity) {
        this.file = file;
        this.window = window;
        this.generation = generation;
        this.capacity = capacity;
    }

    static Surface open(Path directory, int window, int generation, int capacity) throws IOException {
        Path path = directory.resolve("frame_" + window + "_" + generation + ".bin");
        return new Surface(SharedFile.open(path, Protocol.FRAME_HEADER_SIZE + 3L * capacity), window, generation, capacity);
    }

    /** Takes the latest frame if there is a new one. Its pixels stay valid until the next call that returns true. */
    public boolean acquire() {
        if ((file.acquire(0) & Protocol.FRAME_FRESH) == 0) {
            return false;
        }
        front = file.exchange(0, front) & 3;
        sequence = file.get(header() + 12);
        return width() > 0 && height() > 0 && (long) width() * height() * 4 <= capacity;
    }

    private int header() {
        return 64 + front * 32;
    }

    public int width() {
        return file.get(header());
    }

    public int height() {
        return file.get(header() + 4);
    }

    /** Frames published by Blender so far. */
    public int sequence() {
        return sequence;
    }

    /** Which view of the player this frame shows (see {@link BlenderSession#view}), 0 for the other windows. */
    public int view() {
        return file.get(header() + 16);
    }

    /** RGBA8, bottom row first, no padding. */
    public ByteBuffer pixels() {
        return file.buffer.slice(Protocol.FRAME_HEADER_SIZE + front * capacity, width() * height() * 4);
    }
}
