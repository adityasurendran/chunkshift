package dev.chunkshift.core;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Pure, deterministic placement policy. All mutable coordination (reservations)
 * lives outside this class; the caller passes in current counts.
 */
public final class Scheduler {
    private Scheduler() {
    }

    public static Placement choose(String sessionId, String playerName, PlacementMode mode,
                                   List<WorkerState> workers,
                                   Map<String, Integer> activeByWorker,
                                   Map<String, Integer> pendingByWorker,
                                   SchedulerConfig config,
                                   long nowMs) {
        PlacementDecision decision = new PlacementDecision();
        decision.timestamp = Instant.ofEpochMilli(nowMs).toString();
        decision.sessionId = sessionId;
        decision.player = playerName;
        decision.mode = mode.id();

        List<Eligibility> measured = new ArrayList<>();
        Eligibility pinnedCandidate = null;
        String pinnedTarget = null;

        if (mode == PlacementMode.PINNED_A) {
            pinnedTarget = config.pinnedAWorkerId;
        } else if (mode == PlacementMode.PINNED_B) {
            pinnedTarget = config.pinnedBWorkerId;
        }

        for (WorkerState state : workers) {
            Eligibility e = measure(state, activeByWorker, pendingByWorker, config, nowMs, mode);
            measured.add(e);
            if (pinnedTarget != null && pinnedTarget.equals(state.workerId)) {
                pinnedCandidate = e;
            }
        }
        decision.workers = measured;

        if (pinnedTarget != null) {
            decision.selectedWorker = pinnedTarget;
            if (pinnedCandidate == null) {
                decision.reason = "pinned target " + pinnedTarget + " is not configured on the proxy";
                return Placement.none(decision, decision.reason);
            }
            decision.selectedServer = pinnedCandidate.serverName;
            if (!pinnedCandidate.eligible) {
                decision.reason = "pinned target " + pinnedTarget + " is unavailable: " + pinnedCandidate.reason;
                return Placement.none(decision, decision.reason);
            }
            decision.eligibleCount = 1;
            decision.reason = String.format(
                    "pinned to %s (same path as adaptive; median MSPT %.2f ms, %d/%d slots used)",
                    pinnedTarget, pinnedCandidate.msptMedian, pinnedCandidate.usedSlots, pinnedCandidate.capacity);
            return Placement.selected(decision, pinnedCandidate.workerId, pinnedCandidate.serverName,
                    decision.reason);
        }

        List<Eligibility> eligible = new ArrayList<>();
        for (Eligibility e : measured) {
            if (e.eligible) {
                eligible.add(e);
            }
        }
        decision.eligibleCount = eligible.size();

        if (eligible.isEmpty()) {
            StringJoiner joined = new StringJoiner("; ");
            for (Eligibility e : measured) {
                joined.add(e.workerId + ": " + e.reason);
            }
            decision.reason = "no eligible worker (" + (joined.length() == 0 ? "none configured" : joined) + ")";
            return Placement.none(decision, decision.reason);
        }

        eligible.sort(Comparator
                .comparingDouble((Eligibility e) -> e.score == null ? Double.MAX_VALUE : e.score)
                .thenComparingDouble(e -> e.capacity <= 0 ? 1.0 : (double) e.usedSlots / e.capacity)
                .thenComparing(e -> e.workerId));

        Eligibility winner = eligible.get(0);
        decision.selectedWorker = winner.workerId;
        decision.selectedServer = winner.serverName;
        decision.reason = String.format(
                "lowest pressure %.4f (%.2f ms median MSPT, %d/%d slots, %d pending) among %d eligible; "
                        + "ties resolve by utilisation then worker id",
                winner.score, winner.msptMedian, winner.usedSlots, winner.capacity,
                winner.pendingReservations, eligible.size());

        return Placement.selected(decision, winner.workerId, winner.serverName, decision.reason);
    }

    private static Eligibility measure(WorkerState state, Map<String, Integer> activeByWorker,
                                       Map<String, Integer> pendingByWorker,
                                       SchedulerConfig config, long nowMs, PlacementMode mode) {
        Eligibility e = new Eligibility();
        e.workerId = state.workerId;
        e.serverName = state.serverName;
        e.activeSessions = activeByWorker.getOrDefault(state.workerId, 0);
        e.pendingReservations = pendingByWorker.getOrDefault(state.workerId, 0);
        e.usedSlots = e.activeSessions + e.pendingReservations;
        e.fresh = state.isFresh(nowMs, config.staleAfterMs);
        e.staleForMs = state.hasStatus() ? Math.max(0, nowMs - state.receivedAtMs()) : Long.MAX_VALUE;

        WorkerStatus status = state.status();
        if (status != null) {
            e.label = status.label;
            e.machine = status.machine;
            e.capacity = status.capacity;
            e.paperSessions = status.activeSessions;
            e.msptMedian = status.msptMedian;
            e.msptP95 = status.msptP95;
            e.msptMean = status.msptMean;
            e.tps = status.tps;
            e.loadActive = status.loadActive;
            e.loadEntityCount = status.loadEntityCount;
        }

        if (status == null) {
            e.eligible = false;
            e.reason = "no telemetry yet";
            return e;
        }
        if (!e.fresh) {
            e.eligible = false;
            if (state.lastError() != null) {
                e.reason = "telemetry poll failed: " + state.lastError();
            } else {
                e.reason = "stale telemetry (" + e.staleForMs + " ms old)";
            }
            return e;
        }
        if (e.capacity <= 0) {
            e.eligible = false;
            e.reason = "capacity is 0";
            return e;
        }
        if (status.windowTicks < config.minWindowTicks) {
            e.eligible = false;
            e.reason = "warming up (" + status.windowTicks + "/" + config.minWindowTicks + " ticks)";
            return e;
        }
        if (e.usedSlots >= e.capacity) {
            e.eligible = false;
            e.reason = "full (" + e.usedSlots + "/" + e.capacity + " slots)";
            return e;
        }

        boolean pinned = mode != PlacementMode.ADAPTIVE;
        if (!pinned && e.msptMedian > config.maxMspt) {
            e.eligible = false;
            e.reason = String.format("median MSPT %.2f > cap %.2f", e.msptMedian, config.maxMspt);
            return e;
        }

        e.eligible = true;
        double utilization = e.capacity <= 0 ? 1.0 : (double) e.usedSlots / e.capacity;
        double msptTerm = Math.min(config.msptScoreCap, Math.max(0.0, e.msptMedian / config.maxMspt));
        e.score = config.utilizationWeight * utilization + config.msptWeight * msptTerm;
        e.reason = String.format("eligible: %.2f ms median MSPT, %d/%d slots, pressure %.4f",
                e.msptMedian, e.usedSlots, e.capacity, e.score);
        return e;
    }
}
