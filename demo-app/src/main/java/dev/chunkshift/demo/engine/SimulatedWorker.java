package dev.chunkshift.demo.engine;

import dev.chunkshift.core.RollingTickWindow;
import dev.chunkshift.core.WorkerStatus;

import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * A simulated Paper worker: it feeds {@link RollingTickWindow} (the same class
 * the real worker plugin uses) with tick durations and can produce a
 * {@link WorkerStatus} snapshot that the real scheduler reads. There is no
 * Minecraft here — just deterministic-enough telemetry so the desktop app can
 * exercise the actual placement policy.
 */
public final class SimulatedWorker {

    /** Extra tick cost per active player, so more sessions means more load. */
    private static final double PER_SESSION_MSPT = 1.5;

    public final String id;
    public final String label;
    public final String machine;
    public final int capacity;
    public final int maxRamMb;

    /** Non-empty for devices linked via address + key (demo identity shown on the card). */
    public String keyFingerprint = "";

    private final double baseMspt;
    private final double noise;
    private final RollingTickWindow window = new RollingTickWindow(100);
    // Weakly-consistent iteration, safe to read from the JavaFX thread while tick() adds.
    private final Deque<Double> history = new ConcurrentLinkedDeque<>();

    private volatile boolean down;
    private volatile boolean loadActive;
    private volatile int loadMobs;
    private volatile long loadRemainingMs;
    private volatile long receivedAtMs;

    public SimulatedWorker(String id, String label, String machine, int capacity,
                           double baseMspt, double noise, int maxRamMb) {
        this.id = id;
        this.label = label;
        this.machine = machine;
        this.capacity = capacity;
        this.baseMspt = baseMspt;
        this.noise = noise;
        this.maxRamMb = maxRamMb;
    }

    public boolean isDown() {
        return down;
    }

    public void setDown(boolean down) {
        this.down = down;
        if (down) {
            loadActive = false;
            loadMobs = 0;
            loadRemainingMs = 0;
        }
    }

    public void startLoad(int mobs, long seconds) {
        this.loadActive = true;
        this.loadMobs = mobs;
        this.loadRemainingMs = seconds * 1000L;
    }

    public void resetLoad() {
        this.loadActive = false;
        this.loadMobs = 0;
        this.loadRemainingMs = 0;
    }

    /** Simulates one 50 ms server tick. Active players add real tick load. */
    public void tick(int activeSessions) {
        if (down) {
            receivedAtMs = 0;
            return;
        }
        double mspt = baseMspt + activeSessions * PER_SESSION_MSPT;
        if (loadActive) {
            // 600 mobs -> ~10 ms, matching the recorded single-machine run.
            mspt += loadMobs / 60.0;
        }
        double amplitude = 0.20 + (loadActive ? 1.4 : 0.35);
        mspt += (Math.random() * 2.0 - 1.0) * noise * amplitude;
        mspt = Math.max(0.04, mspt);

        window.add(mspt);
        history.addLast(mspt);
        while (history.size() > 140) {
            history.removeFirst();
        }

        if (loadActive) {
            loadRemainingMs -= 50;
            if (loadRemainingMs <= 0) {
                loadActive = false;
                loadMobs = 0;
                loadRemainingMs = 0;
            }
        }
        receivedAtMs = System.currentTimeMillis();
    }

    public WorkerStatus snapshotStatus(int activeSessions) {
        RollingTickWindow.Snapshot s = window.snapshot();
        WorkerStatus status = new WorkerStatus();
        status.workerId = id;
        status.label = label;
        status.machine = machine;
        status.serverName = id;
        status.platform = "minecraft-paper";
        status.capacity = capacity;
        status.activeSessions = activeSessions;
        status.tps = s.median() > 0 ? Math.min(20.0, 1000.0 / s.median()) : 20.0;
        status.msptMean = s.mean();
        status.msptMedian = s.median();
        status.msptP95 = s.p95();
        status.windowTicks = s.samples();
        status.arenaLoaded = true;
        status.arenaChunksLoaded = 25;
        status.loadActive = loadActive;
        status.loadEntityCount = loadMobs;
        status.loadRemainingMs = Math.max(0, loadRemainingMs);
        status.reportedAtEpochMs = receivedAtMs;
        status.mirrorEnabled = true;
        status.mirrorReady = true;
        return status;
    }

    public double median() {
        return window.snapshot().median();
    }

    public double p95() {
        return window.snapshot().p95();
    }

    public int windowTicks() {
        return window.size();
    }

    public boolean loadActive() {
        return loadActive;
    }

    public int loadMobs() {
        return loadMobs;
    }

    public long loadRemainingMs() {
        return Math.max(0, loadRemainingMs);
    }

    public long receivedAtMs() {
        return receivedAtMs;
    }

    /** Copy of the recent MSPT history, oldest first, for the sparkline. */
    public double[] historySnapshot() {
        double[] out = new double[history.size()];
        int i = 0;
        for (double v : history) {
            out[i++] = v;
        }
        return out;
    }

    /** Simulated resident memory: idle baseline + injected load + per-session overhead. */
    public double usedRamMb(int activeSessions) {
        double base = maxRamMb * 0.28;
        double load = loadActive ? loadMobs * 1.6 : 0.0;
        double sessions = activeSessions * 160.0;
        return Math.min(maxRamMb, base + load + sessions);
    }

    /** Percentage of this worker's memory in use (0–100). */
    public double ramPercent(int activeSessions) {
        return usedRamMb(activeSessions) / maxRamMb * 100.0;
    }
}
