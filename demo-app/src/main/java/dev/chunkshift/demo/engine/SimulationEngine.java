package dev.chunkshift.demo.engine;

import dev.chunkshift.core.Placement;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlacementMode;
import dev.chunkshift.core.ReservationManager;
import dev.chunkshift.core.Scheduler;
import dev.chunkshift.core.SchedulerConfig;
import dev.chunkshift.core.WorkerState;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Drives the demo: a simulated tick loop for two workers plus the real
 * {@link Scheduler} and {@link ReservationManager} from {@code core/}. All
 * mutating methods are synchronized; the JavaFX thread reads through the
 * snapshot accessors, and the tick loop runs on a background thread.
 */
public final class SimulationEngine {

    private static final long RESERVATION_TTL_MS = 15_000;

    private final LinkedHashMap<String, SimulatedWorker> workers = new LinkedHashMap<>();
    private final SchedulerConfig config = SchedulerConfig.defaults().validate();
    private final ReservationManager reservations = new ReservationManager();
    private final Map<String, Integer> activeByWorker = new HashMap<>();
    private final Map<String, String> activeSessions = new LinkedHashMap<>();
    private final Map<String, Long> startedAt = new HashMap<>();
    private final List<PlacementDecision> decisions = new ArrayList<>();
    private final AtomicInteger seq = new AtomicInteger();

    private volatile String pinnedTarget = null;

    public SimulationEngine() {
        add(new SimulatedWorker("worker-a", "Worker A (laptop)", "laptop-nucbox-k10", 4, 0.55, 0.10, 8192));
        add(new SimulatedWorker("worker-b", "Worker B (Raspberry Pi 5)", "raspberry-pi-5-8gb", 3, 0.95, 0.18, 4096));
    }

    public void add(SimulatedWorker worker) {
        workers.put(worker.id, worker);
        activeByWorker.put(worker.id, 0);
    }

    /** Adds a device linked by address + access key, and returns it. */
    public synchronized SimulatedWorker addLinkedWorker(String label, String address, int capacity,
                                                        String keyFingerprint) {
        String id = nextWorkerId();
        double baseMspt = 1.0 + Math.random() * 0.6;
        SimulatedWorker worker = new SimulatedWorker(id, label, address, capacity, baseMspt, 0.18, 4096);
        worker.keyFingerprint = keyFingerprint;
        add(worker);
        return worker;
    }

    /** Adds a new worker to the running cluster and returns it. */
    public synchronized SimulatedWorker addWorker() {
        String id = nextWorkerId();
        String tag = id.substring("worker-".length()).toUpperCase();
        double baseMspt = 1.05 + Math.random() * 0.5;
        SimulatedWorker worker = new SimulatedWorker(id, "Worker " + tag + " (added)",
                "added-device-" + id, 3, baseMspt, 0.20, 4096);
        add(worker);
        return worker;
    }

    /**
     * Removes an added worker entirely. The two built-in workers (a/b) are kept
     * so the pinned modes always have a valid target.
     */
    public synchronized boolean removeWorker(String id) {
        if (id == null || "worker-a".equals(id) || "worker-b".equals(id)) {
            return false;
        }
        if (workers.remove(id) == null) {
            return false;
        }
        activeByWorker.remove(id);
        if (id.equals(pinnedTarget)) {
            pinnedTarget = null;
        }
        return true;
    }

    /** A copy of the scheduler config that pins to an arbitrary worker id. */
    private SchedulerConfig configFor(String pinnedId) {
        SchedulerConfig c = SchedulerConfig.defaults();
        c.staleAfterMs = config.staleAfterMs;
        c.minWindowTicks = config.minWindowTicks;
        c.maxMspt = config.maxMspt;
        c.utilizationWeight = config.utilizationWeight;
        c.msptWeight = config.msptWeight;
        c.msptScoreCap = config.msptScoreCap;
        c.pinnedAWorkerId = pinnedId;
        c.pinnedBWorkerId = config.pinnedBWorkerId;
        return c.validate();
    }

    private String nextWorkerId() {
        for (int i = 0; ; i++) {
            String tag = i < 26 ? String.valueOf((char) ('a' + i)) : String.valueOf(i + 1);
            String id = "worker-" + tag;
            if (!workers.containsKey(id)) {
                return id;
            }
        }
    }

    public synchronized void advanceTick() {
        for (SimulatedWorker worker : workers.values()) {
            worker.tick(activeByWorker.getOrDefault(worker.id, 0));
        }
    }

    public String pinnedTarget() {
        return pinnedTarget;
    }

    public String modeLabel() {
        return pinnedTarget == null ? "adaptive" : "pinned-" + pinnedTarget.replace("worker-", "");
    }

    public synchronized void setAdaptive() {
        pinnedTarget = null;
    }

    public synchronized void setPinnedTarget(String workerId) {
        pinnedTarget = (workerId == null || workerId.isBlank()) ? null : workerId;
    }

    /** Convenience for the classic modes; maps onto the general pinned target. */
    public synchronized void setMode(PlacementMode mode) {
        if (mode == PlacementMode.PINNED_A) {
            pinnedTarget = config.pinnedAWorkerId;
        } else if (mode == PlacementMode.PINNED_B) {
            pinnedTarget = config.pinnedBWorkerId;
        } else {
            pinnedTarget = null;
        }
    }

    public SchedulerConfig config() {
        return config;
    }

    public Collection<SimulatedWorker> workers() {
        return workers.values();
    }

    public SimulatedWorker worker(String id) {
        return workers.get(id);
    }

    public synchronized int activeOn(String id) {
        return activeByWorker.getOrDefault(id, 0);
    }

    public synchronized int pendingOn(String id) {
        return reservations.pendingCount(id, System.currentTimeMillis());
    }

    /** Session ids currently active on a worker, in join order. */
    public synchronized List<String> sessionIdsOn(String workerId) {
        List<String> ids = new ArrayList<>();
        for (Map.Entry<String, String> e : activeSessions.entrySet()) {
            if (e.getValue().equals(workerId)) {
                ids.add(e.getKey());
            }
        }
        return ids;
    }

    /** Disconnects one active session; returns false if it wasn't active. */
    public synchronized boolean removeSession(String sessionId) {
        String workerId = activeSessions.remove(sessionId);
        if (workerId == null) {
            return false;
        }
        activeByWorker.computeIfPresent(workerId, (k, v) -> Math.max(0, v - 1));
        return true;
    }

    /** Disconnects every active session and drops pending reservations. */
    public synchronized int clearSessions() {
        int count = activeSessions.size();
        activeSessions.clear();
        for (String id : activeByWorker.keySet()) {
            activeByWorker.put(id, 0);
        }
        for (ReservationManager.Reservation r : reservations.snapshot()) {
            reservations.release(r.sessionId);
        }
        return count;
    }

    public synchronized void startLoad(String id, int mobs, long seconds) {
        SimulatedWorker worker = workers.get(id);
        if (worker != null && !worker.isDown()) {
            worker.startLoad(mobs, seconds);
        }
    }

    public synchronized void resetArenas() {
        for (SimulatedWorker worker : workers.values()) {
            worker.resetLoad();
        }
    }

    /** Sessions on a worker that goes down are disconnected (not migrated). */
    public synchronized void toggleWorker(String id) {
        SimulatedWorker worker = workers.get(id);
        if (worker == null) {
            return;
        }
        boolean down = !worker.isDown();
        worker.setDown(down);
        if (down) {
            activeByWorker.put(id, 0);
            activeSessions.values().removeIf(w -> w.equals(id));
        }
    }

    public synchronized void setActiveSessions(String id, int count) {
        if (workers.containsKey(id)) {
            activeByWorker.put(id, Math.max(0, count));
        }
    }

    /** Runs the real placement policy for one new session and reserves its slot. */
    public synchronized PlacementResult place(String player) {
        long now = System.currentTimeMillis();
        String sessionId = "Dist" + seq.incrementAndGet();

        List<WorkerState> states = new ArrayList<>();
        for (SimulatedWorker worker : workers.values()) {
            if (worker.isDown()) {
                states.add(WorkerState.failed(worker.id, worker.id,
                        worker.snapshotStatus(activeOn(worker.id)), now, "worker down"));
            } else {
                states.add(WorkerState.fresh(worker.id, worker.id,
                        worker.snapshotStatus(activeOn(worker.id)), now));
            }
        }

        Map<String, Integer> pending = reservations.pendingByWorker(now);
        String pin = pinnedTarget;
        PlacementMode effectiveMode = pin != null ? PlacementMode.PINNED_A : PlacementMode.ADAPTIVE;
        SchedulerConfig effectiveConfig = pin != null ? configFor(pin) : config;
        Placement placement = Scheduler.choose(sessionId, player, effectiveMode, states,
                activeByWorker, pending, effectiveConfig, now);

        PlacementDecision decision = placement.decision;
        decision.seq = seq.get();
        decision.eventId = UUID.randomUUID().toString();
        decision.attempt = 1;

        boolean reserved = false;
        if (placement.hasWorker()) {
            SimulatedWorker target = workers.get(placement.selectedWorkerId);
            int capacity = target != null ? target.capacity : 0;
            int active = activeByWorker.getOrDefault(placement.selectedWorkerId, 0);
            reserved = reservations
                    .reserve(sessionId, placement.selectedWorkerId, capacity, active,
                            RESERVATION_TTL_MS, now)
                    .isPresent();
            if (reserved) {
                decision.outcome = "PENDING";
                startedAt.put(sessionId, now);
            } else {
                decision.outcome = "RETRY";
                decision.reason = "reservation race: " + placement.selectedWorkerId
                        + " reached capacity";
            }
        } else {
            decision.outcome = "RETRY";
        }

        decisions.add(0, decision);
        if (decisions.size() > 200) {
            decisions.remove(decisions.size() - 1);
        }
        return new PlacementResult(sessionId, placement, reserved);
    }

    /** Completes a reserved handoff: pending -> active, outcome ACTIVE. */
    public synchronized PlacementDecision confirm(String sessionId) {
        PlacementDecision decision = find(sessionId);
        if (decision == null) {
            return null;
        }
        if (!reservations.confirm(sessionId)) {
            return decision; // already confirmed or released
        }
        String workerId = decision.selectedWorker;
        activeByWorker.merge(workerId, 1, Integer::sum);
        activeSessions.put(sessionId, workerId);
        decision.outcome = "ACTIVE";
        decision.connectedWorker = workerId;
        Long start = startedAt.remove(sessionId);
        decision.handoffMs = start == null ? null : System.currentTimeMillis() - start;
        return decision;
    }

    public synchronized List<PlacementDecision> decisions() {
        return new ArrayList<>(decisions);
    }

    public synchronized int decisionCount() {
        return decisions.size();
    }

    private PlacementDecision find(String sessionId) {
        for (PlacementDecision decision : decisions) {
            if (sessionId.equals(decision.sessionId)) {
                return decision;
            }
        }
        return null;
    }
}
