package dev.chunkshift.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SchedulerTieBreakTest {
    private static final long NOW = 1_800_000_000_000L;

    private static WorkerState state(String id, int capacity, double mspt) {
        WorkerStatus status = new WorkerStatus();
        status.workerId = id;
        status.serverName = id;
        status.label = id;
        status.capacity = capacity;
        status.msptMedian = mspt;
        status.msptP95 = mspt;
        status.msptMean = mspt;
        status.windowTicks = 100;
        status.tps = 20;
        return WorkerState.fresh(id, id, status, NOW);
    }

    @Test
    void equalPressureResolvesByWorkerIdNotInsertionOrder() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(state("worker-c", 4, 1.0), state("worker-a", 4, 1.0),
                state("worker-b", 4, 1.0));
        Placement placement = Scheduler.choose("s", "p", PlacementMode.ADAPTIVE, workers,
                Map.of(), Map.of(), cfg, NOW);
        assertEquals("worker-a", placement.selectedWorkerId);
    }

    @Test
    void lowerUtilisationWinsWhenMsptTermsAreEqual() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(state("worker-a", 4, 10.0), state("worker-b", 4, 10.0));
        Map<String, Integer> active = Map.of("worker-a", 2, "worker-b", 0);
        Placement placement = Scheduler.choose("s", "p", PlacementMode.ADAPTIVE, workers,
                active, Map.of(), cfg, NOW);
        assertEquals("worker-b", placement.selectedWorkerId);
    }

    @Test
    void pinnedBUsesTheConfiguredTarget() {
        SchedulerConfig cfg = SchedulerConfig.defaults();
        List<WorkerState> workers = List.of(state("worker-a", 4, 1.0), state("worker-b", 3, 30.0));
        Placement placement = Scheduler.choose("s", "p", PlacementMode.PINNED_B, workers,
                Map.of(), Map.of(), cfg, NOW);
        assertEquals("worker-b", placement.selectedWorkerId);
    }
}
