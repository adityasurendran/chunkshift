package dev.chunkshift.demo.engine;

import dev.chunkshift.core.Eligibility;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlacementMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless tests for the demo engine. These exercise the real {@code core/}
 * scheduler through the simulated telemetry, so they verify the same placement
 * policy the Velocity proxy runs — without a display.
 */
class SimulationEngineTest {

    @Test
    void adaptiveAvoidsLoadedWorker() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        engine.startLoad("worker-a", 600, 60);
        runTicks(engine, 100); // fill the 100-tick window so the median reflects the load

        PlacementResult result = engine.place("Alice");
        assertEquals("worker-b", result.placement().selectedWorkerId);
        assertTrue(result.reserved());
    }

    @Test
    void pinnedALandsOnAEvenWhenLoaded() {
        SimulationEngine engine = new SimulationEngine();
        engine.setMode(PlacementMode.PINNED_A);
        warmUp(engine);
        engine.startLoad("worker-a", 600, 60);
        runTicks(engine, 100);

        PlacementResult result = engine.place("Bob");
        assertEquals("worker-a", result.placement().selectedWorkerId);
    }

    @Test
    void downWorkerIsIneligible() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        engine.toggleWorker("worker-b");

        PlacementResult result = engine.place("Cara");
        assertEquals("worker-a", result.placement().selectedWorkerId);
        assertFalse(eligibilityFor(result.placement().decision, "worker-b").eligible);
        assertTrue(eligibilityFor(result.placement().decision, "worker-b").reason
                .contains("worker down"));
    }

    @Test
    void fullWorkerIsIneligible() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        engine.setActiveSessions("worker-a", 4); // capacity 4

        PlacementResult result = engine.place("Dan");
        assertEquals("worker-b", result.placement().selectedWorkerId);
        assertFalse(eligibilityFor(result.placement().decision, "worker-a").eligible);
        assertTrue(eligibilityFor(result.placement().decision, "worker-a").reason
                .contains("full"));
    }

    @Test
    void confirmMovesReservationToActive() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);

        PlacementResult result = engine.place("Eve");
        assertEquals("worker-a", result.placement().selectedWorkerId);
        assertEquals(1, engine.pendingOn("worker-a"));
        assertEquals(0, engine.activeOn("worker-a"));

        engine.confirm(result.sessionId());
        assertEquals(0, engine.pendingOn("worker-a"));
        assertEquals(1, engine.activeOn("worker-a"));
    }

    @Test
    void noEligibleWorkerReturnsRetry() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        engine.toggleWorker("worker-a");
        engine.toggleWorker("worker-b");

        PlacementResult result = engine.place("Frank");
        assertFalse(result.reserved());
        assertNull(result.placement().selectedWorkerId);
        assertEquals("RETRY", result.placement().decision.outcome);
    }

    @Test
    void pinnedConcentratesSessionsOnOneWorker() {
        SimulationEngine engine = new SimulationEngine();
        engine.setMode(PlacementMode.PINNED_A);
        warmUp(engine);
        for (int i = 0; i < 4; i++) {
            PlacementResult result = engine.place("Pinned" + i);
            if (result.reserved()) {
                engine.confirm(result.sessionId());
            }
        }
        assertEquals(4, engine.activeOn("worker-a"));
        assertEquals(0, engine.activeOn("worker-b"));
    }

    @Test
    void canPinToAnAddedWorker() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        var workerC = engine.addLinkedWorker("Worker C", "host:8083", 3, "fp");
        runTicks(engine, 40);
        engine.setPinnedTarget(workerC.id);
        PlacementResult result = engine.place("PinC");
        assertEquals(workerC.id, result.placement().selectedWorkerId);
        engine.setAdaptive();
        assertNull(engine.pinnedTarget());
    }

    @Test
    void adaptiveSpreadsSessions() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        for (int i = 0; i < 4; i++) {
            PlacementResult result = engine.place("Adaptive" + i);
            if (result.reserved()) {
                engine.confirm(result.sessionId());
            }
        }
        assertTrue(engine.activeOn("worker-a") > 0);
        assertTrue(engine.activeOn("worker-b") > 0);
    }

    @Test
    void sessionsAddTickLoad() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        engine.setActiveSessions("worker-a", 4);
        runTicks(engine, 60);
        assertTrue(engine.worker("worker-a").median() > 3.0,
                "active players should raise the worker's median MSPT");
    }

    @Test
    void addedWorkerJoinsAdaptivePool() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        var workerC = engine.addWorker();
        assertEquals("worker-c", workerC.id);
        assertEquals(3, engine.workers().size());
    }

    @Test
    void removesAddedDeviceButKeepsBaseWorkers() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        var workerC = engine.addLinkedWorker("C", "10.0.0.5:8083", 3, "fp");
        assertEquals(3, engine.workers().size());
        assertFalse(engine.removeWorker("worker-a"));
        assertFalse(engine.removeWorker("worker-b"));
        assertTrue(engine.removeWorker(workerC.id));
        assertEquals(2, engine.workers().size());
    }

    @Test
    void clearAndRemoveSessions() {
        SimulationEngine engine = new SimulationEngine();
        warmUp(engine);
        PlacementResult a = engine.place("A");
        engine.confirm(a.sessionId());
        PlacementResult b = engine.place("B");
        engine.confirm(b.sessionId());
        assertEquals(1, engine.activeOn("worker-a"));
        assertEquals(1, engine.activeOn("worker-b"));
        assertEquals(1, engine.sessionIdsOn("worker-a").size());

        assertTrue(engine.removeSession(a.sessionId()));
        assertEquals(0, engine.activeOn("worker-a"));

        assertEquals(1, engine.clearSessions());
        assertEquals(0, engine.activeOn("worker-b"));
        assertEquals(0, engine.sessionIdsOn("worker-b").size());
    }

    private static Eligibility eligibilityFor(PlacementDecision decision, String workerId) {
        for (Eligibility eligibility : decision.workers) {
            if (workerId.equals(eligibility.workerId)) {
                return eligibility;
            }
        }
        throw new AssertionError("no eligibility record for " + workerId);
    }

    private static void warmUp(SimulationEngine engine) {
        runTicks(engine, 40);
    }

    private static void runTicks(SimulationEngine engine, int ticks) {
        for (int i = 0; i < ticks; i++) {
            engine.advanceTick();
        }
    }
}
