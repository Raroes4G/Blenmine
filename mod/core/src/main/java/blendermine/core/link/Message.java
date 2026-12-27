package blendermine.core.link;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * A message between Minecraft and Blender, also the unit of a saved scene: {@code [total][json size][json][blob]},
 * little endian. {@code total} counts what follows it.
 */
public final class Message {
    private static final int MAX_SIZE = 1 << 30;

    public final JsonObject json;
    private final int blobStart, length;
    /** One of the two is there: as it is, or compressed (see {@link Packer}). */
    private volatile byte[] body, packed;
    private volatile java.lang.ref.WeakReference<byte[]> opened;

    private Message(JsonObject json, byte[] body, int blobStart) {
        this.json = json;
        this.body = body;
        this.blobStart = blobStart;
        this.length = body.length;
    }

    /** As it is, or null once it is compressed. */
    byte[] raw() {
        return body;
    }

    void pack() {
        byte[] all = body;
        byte[] small = all == null ? null : Packer.deflate(all);
        if (small != null) {
            packed = small;
            body = null;
        }
    }

    public static Message of(JsonObject json, byte[] blob) {
        byte[] head = json.toString().getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[4 + head.length + blob.length];
        ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).putInt(head.length);
        System.arraycopy(head, 0, body, 4, head.length);
        System.arraycopy(blob, 0, body, 4 + head.length, blob.length);
        return new Message(json, body, 4 + head.length);
    }

    public static Message of(JsonObject json) {
        return of(json, new byte[0]);
    }

    public static JsonObject json(String type) {
        JsonObject json = new JsonObject();
        json.addProperty("type", type);
        return json;
    }

    /** The next message, or null at the end of the stream. */
    public static Message read(InputStream in) throws IOException {
        byte[] size = in.readNBytes(4);
        if (size.length == 0) {
            return null;
        }
        if (size.length < 4) {
            throw new EOFException();
        }
        int total = ByteBuffer.wrap(size).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (total < 4 || total > MAX_SIZE) {
            throw new IOException("Bad message size " + total);
        }
        byte[] body = new byte[total];
        new DataInputStream(in).readFully(body);
        return parse(body);
    }

    /** A message without its leading size. */
    public static Message parse(byte[] body) throws IOException {
        int total = body.length;
        if (total < 6) {
            throw new IOException("Bad message size " + total);
        }
        int head = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (head < 2 || head > total - 4) {
            throw new IOException("Bad message header " + head);
        }
        try {
            JsonObject json = JsonParser.parseString(new String(body, 4, head, StandardCharsets.UTF_8)).getAsJsonObject();
            return new Message(json, body, 4 + head);
        } catch (RuntimeException e) {
            throw new IOException("Bad message", e);
        }
    }

    /** What {@link #parse} reads. Not a copy: do not change it. */
    public byte[] body() {
        byte[] all = body;
        if (all != null) {
            return all;
        }
        java.lang.ref.WeakReference<byte[]> known = opened;
        all = known == null ? null : known.get();
        if (all == null) {
            all = Packer.inflate(packed, length);
            opened = new java.lang.ref.WeakReference<>(all); // while someone reads it
        }
        return all;
    }

    /** What it takes in memory. */
    public long held() {
        byte[] small = packed;
        return small == null ? length : small.length;
    }

    public void write(OutputStream out) throws IOException {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(length).array());
        out.write(body());
    }

    public String type() {
        return string("type");
    }

    public String string(String name) {
        return json.has(name) && !json.get(name).isJsonNull() ? json.get(name).getAsString() : "";
    }

    public int integer(String name) {
        return json.has(name) ? json.get(name).getAsInt() : 0;
    }

    public float number(String name, float missing) {
        return json.has(name) ? json.get(name).getAsFloat() : missing;
    }

    public double real(String name) {
        return json.has(name) ? json.get(name).getAsDouble() : 0;
    }

    public boolean flag(String name) {
        return json.has(name) && json.get(name).getAsBoolean();
    }

    public ByteBuffer blob() {
        return ByteBuffer.wrap(body(), blobStart, length - blobStart).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    public int blobSize() {
        return length - blobStart;
    }

    /** A copy of the blob. */
    public byte[] bytes() {
        return java.util.Arrays.copyOfRange(body(), blobStart, length);
    }

    public int size() {
        return length + 4;
    }
}
