package dev.chunkshift.terraria;

/**
 * One polled Terraria worker snapshot, reduced to the fields placement needs.
 * Kept free of Terraria/TShock types so the selection logic is unit-testable.
 */
public record WorkerSample(
        String workerId,
        String url,
        boolean fresh,
        boolean arenaLoaded,
        int capacity,
        int activeSessions,
        double msptMedian,
        double msptP95,
        int loadEntityCount,
        long reportedAtEpochMs,
        long ageMs) {

    /** True when the worker may receive a new session right now. */
    public boolean eligible() {
        return fresh && arenaLoaded && capacity > 0 && activeSessions < capacity;
    }

    /**
     * Lower is better. P95 dominates because a single slow tick is what
     * players feel; median and active synthetic load break ties toward the
     * quieter worker.
     */
    public double score() {
        return msptP95 + 0.5 * msptMedian + 0.05 * loadEntityCount;
    }
}
