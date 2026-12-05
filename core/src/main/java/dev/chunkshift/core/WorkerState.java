package dev.chunkshift.core;

/**
 * Proxy-side view of one worker: the last good status plus poll health.
 * receivedAtMs is a local monotonic-ish epoch timestamp, not the worker clock.
 */
public final class WorkerState {
    public final String workerId;
    public final String serverName;
    private final WorkerStatus status;
    private final long receivedAtMs;
    private final String lastError;

    private WorkerState(String workerId, String serverName, WorkerStatus status,
                        long receivedAtMs, String lastError) {
        this.workerId = workerId;
        this.serverName = serverName;
        this.status = status;
        this.receivedAtMs = receivedAtMs;
        this.lastError = lastError;
    }

    public static WorkerState fresh(String workerId, String serverName, WorkerStatus status, long receivedAtMs) {
        return new WorkerState(workerId, serverName, status, receivedAtMs, null);
    }

    public static WorkerState failed(String workerId, String serverName, WorkerStatus lastKnown, long receivedAtMs,
                                     String error) {
        return new WorkerState(workerId, serverName, lastKnown, receivedAtMs, error);
    }

    public WorkerStatus status() {
        return status;
    }

    public long receivedAtMs() {
        return receivedAtMs;
    }

    public String lastError() {
        return lastError;
    }

    public boolean hasStatus() {
        return status != null;
    }

    public boolean isFresh(long nowMs, long staleAfterMs) {
        return status != null && lastError == null && (nowMs - receivedAtMs) <= staleAfterMs;
    }
}
