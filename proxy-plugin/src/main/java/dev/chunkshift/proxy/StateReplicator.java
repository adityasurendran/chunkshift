package dev.chunkshift.proxy;

import dev.chunkshift.core.PlacementDecision;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps a full decision-history copy on every worker and recovers the local
 * history from any worker at startup. This is deliberately not a central
 * database: the data lives on every machine, and the leader laptop is
 * replaceable for evidence recovery.
 *
 * Live player sessions are not migrated; only the decision/evidence stream and
 * its sequence numbers are replicated. A new proxy rebuilds its audit history
 * from the workers, then accepts new sessions.
 */
final class StateReplicator implements AutoCloseable {
    private final ProxyConfig config;
    private final WorkerRegistry workers;
    private final DecisionLog decisions;
    private final Logger logger;
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "ChunkShift-state-replicator");
                thread.setDaemon(true);
                return thread;
            });
    private final AtomicBoolean running = new AtomicBoolean();

    StateReplicator(ProxyConfig config, WorkerRegistry workers, DecisionLog decisions, Logger logger) {
        this.config = config;
        this.workers = workers;
        this.decisions = decisions;
        this.logger = logger;
    }

    void start() {
        // Recover before the admin API starts serving, so the dashboard opens
        // with history even if the leader's local JSONL was lost.
        recoverBlocking();
        scheduler.scheduleWithFixedDelay(this::syncSafe, 2, 2, TimeUnit.SECONDS);
    }

    private void recoverBlocking() {
        for (ProxyConfig.WorkerConfig worker : config.workers) {
            try {
                List<PlacementDecision> rows = fetchAll(worker);
                int added = decisions.merge(rows);
                if (added > 0) {
                    logger.info("[state] recovered {} decision row(s) from {}", added, worker.id);
                }
            } catch (Exception e) {
                logger.debug("[state] no recovery from {} yet: {}", worker.id, e.toString());
            }
        }
    }

    private List<PlacementDecision> fetchAll(ProxyConfig.WorkerConfig worker) throws Exception {
        List<PlacementDecision> all = new ArrayList<>();
        long after = 0;
        while (true) {
            List<PlacementDecision> batch = workers.mirrorFetch(worker.id, after, 1000);
            if (batch.isEmpty()) {
                break;
            }
            all.addAll(batch);
            long max = after;
            for (PlacementDecision decision : batch) {
                max = Math.max(max, decision.seq);
            }
            if (max <= after || batch.size() < 1000) {
                break;
            }
            after = max;
        }
        return all;
    }

    private void syncSafe() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            for (ProxyConfig.WorkerConfig worker : config.workers) {
                syncOne(worker);
            }
        } catch (Exception e) {
            logger.debug("[state] replication pass failed: {}", e.toString());
        } finally {
            running.set(false);
        }
    }

    private void syncOne(ProxyConfig.WorkerConfig worker) {
        try {
            WorkerRegistry.MirrorSummary summary = workers.mirrorSummary(worker.id);
            if (!summary.enabled() || !summary.ready()) {
                return;
            }

            // If the worker somehow has rows newer than the local log (local
            // JSONL lost), pull them back in first.
            long localLatest = decisions.latestSeq();
            if (summary.latestSeq() > localLatest) {
                List<PlacementDecision> recovered = workers.mirrorFetch(worker.id, localLatest, 1000);
                int added = decisions.merge(recovered);
                if (added > 0) {
                    logger.info("[state] pulled {} newer row(s) from {}", added, worker.id);
                }
                localLatest = decisions.latestSeq();
            }

            // Then push anything the worker is missing.
            if (localLatest > summary.latestSeq()) {
                // Keep a batch below the worker's 2 MB request-body guard.
                // Rows include every worker's eligibility snapshot, so 200 is
                // a deliberately conservative batch.
                List<PlacementDecision> pending = decisions.since(summary.latestSeq(), 200);
                if (!pending.isEmpty()) {
                    var response = workers.mirrorPush(worker.id, pending);
                    if (response.statusCode() != 200) {
                        logger.warn("[state] push to {} returned HTTP {}: {}",
                                worker.id, response.statusCode(), response.body());
                    } else {
                        logger.info("[state] replicated {} row(s) to {} (worker now has seq {})",
                                pending.size(), worker.id, summary.latestSeq() + pending.size());
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("[state] {} replication unavailable: {}", worker.id, e.toString());
        }
    }

    /** Operator-triggered recovery, also exposed through the admin API. */
    int recoverNow() {
        List<PlacementDecision> combined = new ArrayList<>();
        for (ProxyConfig.WorkerConfig worker : config.workers) {
            try {
                combined.addAll(fetchAll(worker));
            } catch (Exception e) {
                logger.debug("[state] recovery fetch from {} failed: {}", worker.id, e.toString());
            }
        }
        if (combined.isEmpty()) {
            return 0;
        }
        int rebuilt = decisions.rebuild(combined);
        logger.info("[state] explicit recovery rebuilt {} row(s) from worker mirrors", rebuilt);
        return rebuilt;
    }

    int localSequence() {
        return (int) Math.min(Integer.MAX_VALUE, decisions.latestSeq());
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
