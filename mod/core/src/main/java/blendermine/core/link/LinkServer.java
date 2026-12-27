package blendermine.core.link;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The data link with the Blender that Minecraft started: scene, files, commands. Loopback only, one client,
 * which proves with a random token (given through its environment) that it is ours.
 */
public final class LinkServer implements AutoCloseable {
    private final ServerSocket server;
    private final String token;
    private final ConcurrentLinkedQueue<Message> incoming = new ConcurrentLinkedQueue<>();
    private final BlockingQueue<Message> outgoing = new LinkedBlockingQueue<>();
    private volatile Socket socket;
    private volatile boolean connected, closed;

    public LinkServer() throws IOException {
        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        token = HexFormat.of().formatHex(secret);
        server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
        Thread thread = new Thread(this::acceptLoop, "Blenmine link");
        thread.setDaemon(true);
        thread.start();
    }

    public int port() {
        return server.getLocalPort();
    }

    public String token() {
        return token;
    }

    public boolean connected() {
        return connected;
    }

    /** The next message of Blender, or null. Any thread. */
    public Message poll() {
        return incoming.poll();
    }

    /** Queued until Blender connects. */
    public void send(Message message) {
        outgoing.add(message);
    }

    private void acceptLoop() {
        while (!closed) {
            try (Socket client = server.accept()) {
                client.setTcpNoDelay(true);
                client.setSoTimeout(10000);
                InputStream in = new BufferedInputStream(client.getInputStream(), 1 << 18);
                Message hello = Message.read(in);
                if (hello == null || !hello.type().equals("hello") || !hello.string("token").equals(token)) {
                    continue; // some other program of this computer
                }
                client.setSoTimeout(0);
                socket = client;
                connected = true;
                incoming.add(hello);
                Thread writer = new Thread(() -> writeLoop(client), "Blenmine link writer");
                writer.setDaemon(true);
                writer.start();
                for (Message message = Message.read(in); message != null; message = Message.read(in)) {
                    incoming.add(message.type().equals("texture") ? Packer.keep(message) : message);
                }
                writer.interrupt();
            } catch (IOException e) {
                // the connection or the session ended
            }
            connected = false;
            if (socket != null) {
                return;
            }
        }
    }

    private void writeLoop(Socket client) {
        try {
            OutputStream out = new BufferedOutputStream(client.getOutputStream(), 1 << 16);
            while (!closed) {
                outgoing.take().write(out);
                if (outgoing.isEmpty()) {
                    out.flush();
                }
            }
        } catch (IOException | InterruptedException e) {
            // the reader notices
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            server.close();
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
            // closing
        }
    }
}
