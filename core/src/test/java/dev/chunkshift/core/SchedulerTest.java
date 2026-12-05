package dev.chunkshift.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchedulerTest {
    private static final long NOW = 1_800_000_000_000L;

    private static WorkerState state(String id, int capacity, int sessions, double medianMspt, long ageMs) {
        WorkerStatus status = new WorkerStatus();
        status.workerId = id;
        status.label = id.equals("worker-a") ? "Laptop A" : "Pi B";
        status.machine = id;
        status.capacity = capacity;
        status.activeSessions = sessions;
        status.msptMedian = medianMspt;
        status.msptMean = medianMspt;
        status.msptP95 = medianMspt * 1.5;
        status.windowTicks = 100;
        status.tps = Math.min(20.0, 1000.0 / Math.max(1.0, medianMspt));
        status.reportedAtEpochMs = NOW - ageMs;
        return WorkerState.fresh(id, id, status, NOW - ageMs);
    }

    @Test
    void idleWorkersTieBreakByWorkerId() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(
                state("worker-b", 3, 0, 1.0, 0),
                state("worker-a", 4, 0, 1.0, 0));
        Placement placement = Scheduler.choose("s1", "alice", PlacementMode.ADAPTIVE, workers,
                Map.of(), Map.of(), cfg, NOW);
        assertTrue(placement.hasWorker());
        assertEquals("worker-a", placement.selectedWorkerId);
    }

    @Test
    void secondSessionGoesToLessLoadedWorker() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(
                state("worker-a", 4, 1, 1.0, 0),
                state("worker-b", 3, 0, 1.0, 0));
        Placement placement = Scheduler.choose("s2", "bob", PlacementMode.ADAPTIVE, workers,
                Map.of("worker-a", 1), Map.of(), cfg, NOW);
        assertEquals("worker-b", placement.selectedWorkerId);
    }

    @Test
    void adaptiveAvoidsHighMsptButPinnedStillUsesTarget() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(
                state("worker-a", 4, 0, 70.0, 0),
                state("worker-b", 3, 0, 1.0, 0));

        Placement adaptive = Scheduler.choose("s1", "alice", PlacementMode.ADAPTIVE, workers,
                Map.of(), Map.of(), cfg, NOW);
        assertEquals("worker-b", adaptive.selectedWorkerId);

        Placement pinned = Scheduler.choose("s1", "alice", PlacementMode.PINNED_A, workers,
                Map.of(), Map.of(), cfg, NOW);
        assertEquals("worker-a", pinned.selectedWorkerId);
        assertTrue(pinned.decision.reason.contains("pinned"));
    }

    @Test
    void staleTelemetryIsUnavailable() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(
                state("worker-a", 4, 0, 1.0, cfg.staleAfterMs + 1),
                state("worker-b", 3, 0, 1.0, 0));
        Placement adaptive = Scheduler.choose("s1", "alice", PlacementMode.ADAPTIVE, workers,
                Map.of(), Map.of(), cfg, NOW);
        assertEquals("worker-b", adaptive.selectedWorkerId);
        Eligibility a = adaptive.decision.workers.stream()
                .filter(e -> e.workerId.equals("worker-a")).findFirst().orElseThrow();
        assertFalse(a.fresh);
        assertFalse(a.eligible);
        assertTrue(a.reason.contains("stale"));
    }

    @Test
    void fullAndStaleWorkersProduceRetryReason() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(
                state("worker-a", 2, 0, 1.0, 0),
                state("worker-b", 3, 0, 1.0, cfg.staleAfterMs + 10));
        Map<String, Integer> active = Map.of("worker-a", 2);
        Placement placement = Scheduler.choose("s1", "alice", PlacementMode.ADAPTIVE, workers,
                active, Map.of(), cfg, NOW);
        assertFalse(placement.hasWorker());
        assertTrue(placement.decision.reason.contains("full"));
        assertTrue(placement.decision.reason.contains("stale"));
    }

    @Test
    void pendingReservationsCountAgainstCapacity() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(
                state("worker-a", 2, 0, 1.0, 0),
                state("worker-b", 2, 0, 1.0, 0));
        Map<String, Integer> pending = Map.of("worker-a", 2);
        Placement placement = Scheduler.choose("s3", "carol", PlacementMode.ADAPTIVE, workers,
                Map.of(), pending, cfg, NOW);
        assertEquals("worker-b", placement.selectedWorkerId);
        Eligibility a = placement.decision.workers.stream()
                .filter(e -> e.workerId.equals("worker-a")).findFirst().orElseThrow();
        assertTrue(a.reason.contains("full"));
    }

    @Test
    void workerStillWarmingUpIsNotEligible() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        WorkerState cold = state("worker-a", 4, 0, 0.0, 0);
        cold.status().windowTicks = 0;
        WorkerState warm = state("worker-b", 3, 0, 1.0, 0);
        Placement placement = Scheduler.choose("s1", "alice", PlacementMode.ADAPTIVE, List.of(cold, warm),
                Map.of(), Map.of(), cfg, NOW);
        assertEquals("worker-b", placement.selectedWorkerId);
        Eligibility a = placement.decision.workers.stream()
                .filter(e -> e.workerId.equals("worker-a")).findFirst().orElseThrow();
        assertFalse(a.eligible);
        assertTrue(a.reason.contains("warming up"));
    }

    @Test
    void pinnedTargetMissingIsClearError() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(state("worker-b", 3, 0, 1.0, 0));
        Placement placement = Scheduler.choose("s1", "alice", PlacementMode.PINNED_A, workers,
                Map.of(), Map.of(), cfg, NOW);
        assertFalse(placement.hasWorker());
        assertTrue(placement.decision.reason.contains("not configured"));
    }

    @Test
    void pinnedFullTargetDoesNotFallBack() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(
                state("worker-a", 2, 2, 1.0, 0),
                state("worker-b", 3, 0, 1.0, 0));
        Placement placement = Scheduler.choose("s1", "alice", PlacementMode.PINNED_A, workers,
                Map.of("worker-a", 2), Map.of(), cfg, NOW);
        assertFalse(placement.hasWorker());
        assertTrue(placement.decision.reason.contains("unavailable"));
    }
}
