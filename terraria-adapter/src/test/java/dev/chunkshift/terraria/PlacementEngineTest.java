package dev.chunkshift.terraria;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacementEngineTest {

    private final PlacementEngine engine = new PlacementEngine();

    private static WorkerSample worker(String id, boolean fresh, boolean loaded,
                                       int capacity, int sessions,
                                       double median, double p95, int load) {
        return new WorkerSample(id, "http://127.0.0.1", fresh, loaded, capacity,
                sessions, median, p95, load, System.currentTimeMillis(), 10);
    }

    @Test
    void picksLowestScoreAmongEligible() {
        WorkerSample a = worker("terraria-a", true, true, 8, 0, 1.0, 2.0, 0);
        WorkerSample b = worker("terraria-b", true, true, 8, 0, 3.0, 6.0, 0);
        var decision = engine.select(List.of(a, b));
        assertTrue(decision.isPresent());
        assertEquals("terraria-a", decision.get().workerId());
    }

    @Test
    void excludesStaleFullAndUnloadedWorkers() {
        WorkerSample stale = worker("stale", false, true, 8, 0, 0.1, 0.1, 0);
        WorkerSample full = worker("full", true, true, 2, 2, 0.1, 0.1, 0);
        WorkerSample unloaded = worker("unloaded", true, false, 8, 0, 0.1, 0.1, 0);
        WorkerSample good = worker("good", true, true, 8, 0, 5.0, 5.0, 0);
        var decision = engine.select(List.of(stale, full, unloaded, good));
        assertTrue(decision.isPresent());
        assertEquals("good", decision.get().workerId());
    }

    @Test
    void shiftsToQuieterWorkerWhenOneIsLoaded() {
        // Idle A would win, but A now has a heavy synthetic load and higher MSPT.
        WorkerSample loadedA = worker("terraria-a", true, true, 8, 0, 2.8, 5.6, 190);
        WorkerSample idleB = worker("terraria-b", true, true, 8, 0, 1.2, 2.1, 0);
        var decision = engine.select(List.of(loadedA, idleB));
        assertTrue(decision.isPresent());
        assertEquals("terraria-b", decision.get().workerId());
    }

    @Test
    void tieBreaksByFewerSessionsThenId() {
        WorkerSample a = worker("terraria-a", true, true, 8, 2, 1.0, 1.0, 0);
        WorkerSample b = worker("terraria-b", true, true, 8, 1, 1.0, 1.0, 0);
        var decision = engine.select(List.of(a, b));
        assertTrue(decision.isPresent());
        assertEquals("terraria-b", decision.get().workerId());
    }

    @Test
    void noEligibleWorkerReturnsEmpty() {
        WorkerSample a = worker("terraria-a", false, true, 8, 0, 1.0, 1.0, 0);
        WorkerSample b = worker("terraria-b", true, true, 1, 1, 1.0, 1.0, 0);
        var decision = engine.select(List.of(a, b));
        assertTrue(decision.isEmpty());
        assertFalse(decision.isPresent());
    }
}
