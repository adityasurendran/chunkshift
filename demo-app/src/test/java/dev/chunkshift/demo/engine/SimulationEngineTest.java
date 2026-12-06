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
