package dev.chunkshift.worker;

import com.google.gson.Gson;
import dev.chunkshift.core.PlacementDecision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateMirrorTest {
    @TempDir
    Path tempDir;

    private static PlacementDecision decision(String eventId, long seq, String outcome) {
        PlacementDecision d = new PlacementDecision();
        d.eventId = eventId;
        d.seq = seq;
        d.timestamp = "2026-12-05T14:00:00Z";
        d.sessionId = "ses-test";
        d.player = "TestPlayer";
        d.mode = "adaptive";
        d.attempt = 1;
        d.selectedWorker = "worker-a";
        d.outcome = outcome;
        return d;
    }

    @Test
    void persistsAndFetchesRowsIdempotently() {
        Path db = tempDir.resolve("state.db");
        StateMirror mirror = new StateMirror(db, true, new Gson());
        mirror.start();
        assertTrue(mirror.isReady());

        assertEquals(2, mirror.insert(List.of(decision("e1", 1, "CONNECTED"),
                decision("e2", 2, "TRANSFER_FAILED"))));
        StateMirror.Summary summary = mirror.summary();
        assertEquals(2, summary.decisionCount());
        assertEquals(2, summary.latestSeq());

        assertEquals(1, mirror.insert(List.of(decision("e1", 1, "CONNECTED"))));
        assertEquals(2, mirror.summary().decisionCount());

        List<PlacementDecision> after = mirror.fetchAfter(1, 10);
        assertEquals(1, after.size());
        assertEquals("e2", after.getFirst().eventId);
        mirror.close();

        StateMirror reopened = new StateMirror(db, true, new Gson());
        reopened.start();
        assertEquals(2, reopened.summary().decisionCount());
        assertEquals(2, reopened.summary().latestSeq());
        reopened.close();
    }

    @Test
    void disabledMirrorReportsNotReady() {
        StateMirror mirror = new StateMirror(tempDir.resolve("off.db"), false, new Gson());
        mirror.start();
        assertFalse(mirror.isReady());
        assertFalse(mirror.summary().enabled());
        assertEquals(0, mirror.insert(List.of(decision("e", 1, "CONNECTED"))));
        mirror.close();
    }
}
