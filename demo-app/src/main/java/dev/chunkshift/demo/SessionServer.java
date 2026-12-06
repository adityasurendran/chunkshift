package dev.chunkshift.demo;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Tiny LAN host for the demo "session": serves the current cluster snapshot as
 * JSON on {@code GET /cluster}. Two copies of the app can then share a session
 * over the local network. This is a demo link, not a Minecraft server.
 */
public final class SessionServer implements AutoCloseable {

    private final ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "aether-session-host");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean running = true;

    public SessionServer(int port, Supplier<String> snapshotJson) throws IOException {
        this.server = new ServerSocket(port);
        pool.submit(() -> acceptLoop(snapshotJson));
    }

    public int port() {
        return server.getLocalPort();
    }

    /** Best-guess LAN IPv4 for this machine (falls back to loopback). */
    public static String localIPv4() {
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
            // fall through
        }
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

    /** All usable non-loopback IPv4 addresses (includes Tailscale 100.x, excludes 169.254). */
    public static java.util.List<String> localAddresses() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        out.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
            // fall through
        }
        if (out.isEmpty()) {
            out.add("127.0.0.1");
        }
        return out;
    }

    private void acceptLoop(Supplier<String> snapshotJson) {
        while (running) {
            try {
                Socket socket = server.accept();
                pool.submit(() -> handle(socket, snapshotJson));
            } catch (IOException e) {
                // Closed socket on shutdown; otherwise keep serving.
            }
        }
    }

    private void handle(Socket socket, Supplier<String> snapshotJson) {
        try (socket) {
            // Consume the request line; we always answer with the snapshot.
            socket.getInputStream().read(new byte[4096]);
            byte[] body = snapshotJson.get().getBytes(StandardCharsets.UTF_8);
            String header = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write(body);
            out.flush();
        } catch (IOException ignored) {
            // client went away
        }
    }

    @Override
    public synchronized void close() {
        running = false;
        try {
            server.close();
        } catch (IOException ignored) {
            // already closed
        }
        pool.shutdownNow();
    }
}
