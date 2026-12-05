package dev.chunkshift.core;

/**
 * Tunable placement policy. Defaults are deliberately conservative and easy to
 * explain on stage:
 *
 *   eligible = fresh telemetry + free slot + rolling median MSPT under the cap
 *   score    = 0.65 * slot utilisation + 0.35 * (median MSPT / MSPT cap)
 *   winner   = lowest score, then lowest utilisation, then worker id
 *
 * A loaded worker therefore loses on two independent signals: it fills slots
 * and its rolling tick time rises. Comparing utilisation (rather than raw
 * session count) is what lets the 8 GB Pi and the laptop have different
 * capacities without pretending they are equal machines.
 */
public final class SchedulerConfig {
    public long staleAfterMs = 4_000;
    /** A worker that has not filled a minimum tick window is still warming up. */
    public int minWindowTicks = 20;
    public double maxMspt = 45.0;
    public double utilizationWeight = 0.65;
    public double msptWeight = 0.35;
    /** Cap the MSPT term so a wedged worker does not produce an infinite score. */
    public double msptScoreCap = 2.0;
    public String pinnedAWorkerId = "worker-a";
    public String pinnedBWorkerId = "worker-b";

    public static SchedulerConfig defaults() {
        return new SchedulerConfig();
    }

    public SchedulerConfig validate() {
        if (staleAfterMs < 500) {
            throw new IllegalArgumentException("staleAfterMs must be >= 500");
        }
        if (maxMspt <= 1.0) {
            throw new IllegalArgumentException("maxMspt must be > 1");
        }
        if (utilizationWeight < 0 || msptWeight < 0 || utilizationWeight + msptWeight <= 0) {
            throw new IllegalArgumentException("score weights must be non-negative and not both zero");
        }
        return this;
    }
}
