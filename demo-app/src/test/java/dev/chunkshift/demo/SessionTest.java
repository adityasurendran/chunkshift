package dev.chunkshift.demo;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the demo "session": a hosting app serves its cluster snapshot and a
 * joining app reads it back over HTTP.
 */
class SessionTest {

    @Test
    void hostServesClusterAndClientReadsIt() throws Exception {
        SessionServer server = new SessionServer(0, () -> "{\"host\":\"test\",\"workers\":[]}");
        SessionClient client = new SessionClient("127.0.0.1", server.port());
        try {
            client.pollOnce();
            assertNull(client.error());
            assertTrue(client.latest().contains("\"host\":\"test\""));
        } finally {
            client.close();
            server.close();
        }
    }
}
