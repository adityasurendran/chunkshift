package dev.chunkshift.core;

import java.util.Arrays;

/**
 * Fixed-size ring buffer of main-thread tick durations. Median is the scheduler
 * input (one slow tick cannot dominate); p95 and mean are reported for evidence.
 *
 * Not thread-safe: call addTick on the server thread, read snapshot under
 * lock/synchronization from the telemetry thread.
 */
public final class RollingTickWindow {
    private final double[] samples;
    private int next;
    private int count;

    public RollingTickWindow(int size) {
        if (size < 20) {
            throw new IllegalArgumentException("window must hold at least 20 ticks");
        }
        this.samples = new double[size];
    }

    public synchronized void add(double ms) {
        samples[next] = Math.max(0.0, ms);
        next = (next + 1) % samples.length;
        if (count < samples.length) {
            count++;
        }
    }

    public synchronized Snapshot snapshot() {
        if (count == 0) {
            return new Snapshot(0, 0, 0, 0);
        }
        double[] copy = new double[count];
        System.arraycopy(samples, 0, copy, 0, count);
        Arrays.sort(copy);
        double sum = 0;
        for (double v : copy) {
            sum += v;
        }
        double median = percentileSorted(copy, 0.50);
        double p95 = percentileSorted(copy, 0.95);
        return new Snapshot(sum / count, median, p95, count);
    }

    public synchronized int size() {
        return count;
    }

    public static double percentileSorted(double[] sorted, double percentile) {
        if (sorted.length == 0) {
            return 0;
        }
        if (sorted.length == 1) {
            return sorted[0];
        }
        double rank = percentile * (sorted.length - 1);
        int lower = (int) Math.floor(rank);
        int upper = (int) Math.ceil(rank);
        if (lower == upper) {
            return sorted[lower];
        }
        double fraction = rank - lower;
        return sorted[lower] + fraction * (sorted[upper] - sorted[lower]);
    }

    public record Snapshot(double mean, double median, double p95, int samples) {
    }
}
