package dev.chunkshift.terraria;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Deterministic load-aware placement for Terraria workers.
 *
 * Rules, in order:
 * 1. Only fresh workers with a loaded arena and a free slot are eligible.
 * 2. Rank eligible workers by score (msptP95 + 0.5*msptMedian + 0.05*load).
 * 3. Tie-break by fewer active sessions, then by worker id.
 *
 * This mirrors the intent of the Minecraft proxy's adaptive scheduler without
 * pretending the two transports are identical: Terraria has no Velocity
 * handoff, so the adapter only chooses a worker; the router (Dimensions) moves
 * the connection.
 */
public final class PlacementEngine {

    public record Decision(
            String workerId,
            String url,
            String reason,
            List<Ranked> ranked) {
    }

    public record Ranked(String workerId, double score, boolean eligible, String why) {
    }

    public Optional<Decision> select(List<WorkerSample> workers) {
        List<WorkerSample> eligible = new ArrayList<>();
        List<Ranked> ranked = new ArrayList<>();
        for (WorkerSample worker : workers) {
            boolean ok = worker.eligible();
            ranked.add(new Ranked(worker.workerId(), worker.score(), ok,
                    reasonFor(worker)));
            if (ok) {
                eligible.add(worker);
            }
        }
        eligible.sort(Comparator
                .comparingDouble(WorkerSample::score)
                .thenComparingInt(WorkerSample::activeSessions)
                .thenComparing(WorkerSample::workerId));
        ranked.sort(Comparator
                .comparing(Ranked::eligible).reversed()
                .thenComparingDouble(Ranked::score));
        if (eligible.isEmpty()) {
            return Optional.empty();
        }
        WorkerSample best = eligible.get(0);
        String reason = String.format(
                "lowest score %.2f (p95 %.2f + 0.5*median %.2f + 0.05*load %d) "
                        + "among %d eligible; sessions %d/%d",
                best.score(), best.msptP95(), best.msptMedian(), best.loadEntityCount(),
                eligible.size(), best.activeSessions(), best.capacity());
        return Optional.of(new Decision(best.workerId(), best.url(), reason, ranked));
    }

    private static String reasonFor(WorkerSample worker) {
        if (!worker.fresh()) {
            return "stale telemetry (" + worker.ageMs() + " ms)";
        }
        if (!worker.arenaLoaded()) {
            return "arena not loaded";
        }
        if (worker.capacity() <= 0) {
            return "no capacity";
        }
        if (worker.activeSessions() >= worker.capacity()) {
            return "full (" + worker.activeSessions() + "/" + worker.capacity() + ")";
        }
        return "eligible";
    }
}
