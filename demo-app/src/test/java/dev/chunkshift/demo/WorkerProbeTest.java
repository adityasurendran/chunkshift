package dev.chunkshift.demo;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the real HTTP probe used when linking a device: it must accept a
 * worker that answers with the shared token and reject a wrong key.
 */
class WorkerProbeTest {

    @Test
    void probeAcceptsRealWorkerWithCorrectToken() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/status", exchange -> {
            String token = exchange.getRequestHeaders().getFirst("X-ChunkShift-Token");
            if (!"test-token-123456".equals(token)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            byte[] body = "{\"workerId\":\"worker-x\",\"msptMedian\":1.2}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            assertTrue(WorkerProbe.probe("127.0.0.1", port, "test-token-123456", Duration.ofSeconds(2)).ok());
            assertFalse(WorkerProbe.probe("127.0.0.1", port, "wrong-key", Duration.ofSeconds(2)).ok());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void probeFailsWhenNothingIsListening() {
        WorkerProbe.Result result = WorkerProbe.probe("127.0.0.1", 1, "key", Duration.ofMillis(800));
        assertFalse(result.ok());
    }

    @Test
    void fingerprintIsStableShortAndSensitive() {
        String a = WorkerProbe.fingerprint("hello");
        assertEquals(a, WorkerProbe.fingerprint("hello"));
        assertEquals(12, a.length());
        assertNotEquals(a, WorkerProbe.fingerprint("hell0"));
    }

    @Test
    void randomHexHasRequestedLength() {
        assertEquals(32, WorkerProbe.randomHex(16).length());
        assertEquals(64, WorkerProbe.randomHex(32).length());
    }
}
