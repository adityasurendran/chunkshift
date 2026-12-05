package dev.chunkshift.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Proxy-side slot reservations. A reservation is taken before the player is
 * redirected, so concurrent session starts cannot all claim the last slot.
 * Reservations are intentionally short-lived; if a transfer stalls, the slot
 * returns to the pool.
 */
public final class ReservationManager {
    public static final class Reservation {
        public final String sessionId;
        public final String workerId;
        public final long createdAtMs;
        public final long expiresAtMs;

        Reservation(String sessionId, String workerId, long createdAtMs, long expiresAtMs) {
            this.sessionId = sessionId;
            this.workerId = workerId;
            this.createdAtMs = createdAtMs;
            this.expiresAtMs = expiresAtMs;
        }

        public boolean expired(long nowMs) {
            return nowMs >= expiresAtMs;
        }
    }

    private final Map<String, Reservation> bySession = new HashMap<>();

    public synchronized Optional<Reservation> reserve(String sessionId, String workerId, int capacity,
                                                      int activeSessions, long ttlMs, long nowMs) {
        sweep(nowMs);
        Reservation existing = bySession.get(sessionId);
        if (existing != null) {
            if (existing.workerId.equals(workerId)) {
                return Optional.of(existing);
            }
            return Optional.empty();
        }
        int pending = pendingCountLocked(workerId);
        if (capacity <= 0 || activeSessions + pending >= capacity) {
            return Optional.empty();
        }
        Reservation reservation = new Reservation(sessionId, workerId, nowMs, nowMs + Math.max(250, ttlMs));
        bySession.put(sessionId, reservation);
        return Optional.of(reservation);
    }

    public synchronized Optional<Reservation> release(String sessionId) {
        return Optional.ofNullable(bySession.remove(sessionId));
    }

    /** Removes the reservation after the player is confirmed on the worker. */
    public synchronized boolean confirm(String sessionId) {
        return bySession.remove(sessionId) != null;
    }

    public synchronized int pendingCount(String workerId, long nowMs) {
        sweep(nowMs);
        return pendingCountLocked(workerId);
    }

    public synchronized Map<String, Integer> pendingByWorker(long nowMs) {
        sweep(nowMs);
        Map<String, Integer> result = new HashMap<>();
        for (Reservation reservation : bySession.values()) {
            result.merge(reservation.workerId, 1, Integer::sum);
        }
        return result;
    }

    public synchronized List<Reservation> sweep(long nowMs) {
        List<Reservation> expired = new ArrayList<>();
        Iterator<Map.Entry<String, Reservation>> it = bySession.entrySet().iterator();
        while (it.hasNext()) {
            Reservation reservation = it.next().getValue();
            if (reservation.expired(nowMs)) {
                expired.add(reservation);
                it.remove();
            }
        }
        return expired;
    }

    public synchronized List<Reservation> snapshot() {
        return new ArrayList<>(bySession.values());
    }

    public synchronized int size() {
        return bySession.size();
    }

    private int pendingCountLocked(String workerId) {
        int count = 0;
        for (Reservation reservation : bySession.values()) {
            if (reservation.workerId.equals(workerId)) {
                count++;
            }
        }
        return count;
    }
}
