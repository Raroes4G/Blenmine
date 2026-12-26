package blendermine.core.session;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A file mapped in memory by Minecraft and Blender at once. */
final class SharedFile {
    private static final VarHandle INT = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    final ByteBuffer buffer;

    private SharedFile(ByteBuffer buffer) {
        this.buffer = buffer.order(ByteOrder.LITTLE_ENDIAN);
    }

    static SharedFile create(Path path, int size) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            return new SharedFile(channel.map(FileChannel.MapMode.READ_WRITE, 0, size));
        }
    }

    static SharedFile open(Path path, long size) throws IOException {
        if (Files.size(path) < size) {
            throw new IOException("Surface too small: " + path);
        }
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            return new SharedFile(channel.map(FileChannel.MapMode.READ_WRITE, 0, size));
        }
    }

    int get(int offset) {
        return buffer.getInt(offset);
    }

    void put(int offset, int value) {
        buffer.putInt(offset, value);
    }

    int acquire(int offset) {
        return (int) INT.getVolatile(buffer, offset);
    }

    void release(int offset, int value) {
        INT.setVolatile(buffer, offset, value);
    }

    int exchange(int offset, int value) {
        return (int) INT.getAndSet(buffer, offset, value);
    }
}
