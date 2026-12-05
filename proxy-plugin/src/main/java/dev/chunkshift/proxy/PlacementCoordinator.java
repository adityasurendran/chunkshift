package dev.chunkshift.proxy;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.chunkshift.core.Eligibility;
import dev.chunkshift.core.Placement;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlacementMode;
import dev.chunkshift.core.ReservationManager;
import dev.chunkshift.core.Scheduler;
import dev.chunkshift.core.WorkerState;
import dev.chunkshift.core.WorkerStatus;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns the atomic "select -> reserve -> redirect -> confirm" path. Initial
 * placement and the adaptive retry both use this coordinator; pinned modes
 * differ only in the policy choice.
 */
final class PlacementCoordinator {
    static final String RETRY_MESSAGE =
            "All dungeon workers are busy or unavailable right now. Please reconnect in a few seconds.";
    static final String TRANSFER_FAILED_MESSAGE =
            "The dungeon worker did not accept the session. Please reconnect and ChunkShift will try again.";
    static final String WORKER_LOST_MESSAGE =
            "Your dungeon worker went offline. Existing sessions are not migrated; reconnect to start a new session.";

    private final ProxyServer proxy;
    private final ProxyConfig config;
    private final WorkerRegistry workers;
    private final SessionRegistry sessions;
    private final ReservationManager reservations = new ReservationManager();
    private final DecisionLog decisionLog;
    private final Logger logger;
    private final Object lock = new Object();
    private final AtomicLong sessionCounter = new AtomicLong();

    PlacementCoordinator(ProxyServer proxy, ProxyConfig config, WorkerRegistry workers,
                         SessionRegistry sessions, DecisionLog decisionLog, Logger logger) {
        this.proxy = proxy;
        this.config = config;
        this.workers = workers;
        this.sessions = sessions;
        this.decisionLog = decisionLog;
        this.logger = logger;
    }

    /**
     * Called synchronously by PlayerChooseInitialServerEvent. The reservation is
     * taken before the event returns, so concurrent joins see the slot.
     */
    RegisteredServer placeInitial(Player player) {
        synchronized (lock) {
            long now = System.currentTimeMillis();
            List<WorkerState> states = usableStates();
            if (states.stream().noneMatch(state -> state.isFresh(now, config.staleAfterMs))) {
                workers.refreshAllBlocking(config.httpTimeoutMs * 2);
                states = usableStates();
            }
            if (states.isEmpty()) {
                PlacementDecision decision = emptyDecision(player, now);
                decision.reason = "no workers configured or registered on the proxy";
                logTerminal(decision, "NO_ELIGIBLE_WORKER", decision.reason);
                // Leave initialServer empty. Velocity then sends its standard
                // "no available servers" disconnect packet once, which is a
                // proper login-phase kick. Calling disconnect here as well
                // produced a second, conflicting disconnect and a bare reset.
                return null;
            }

            Attempt attempt = reserveAttempt(player, states, config.mode, now, 1,
                    new HashSet<>(), uniqueSessionId(), null);
            if (attempt == null) {
                // No slot is available. Do not leave the player with a bare TCP
                // reset: try a registered worker purely as a message-delivery
                // path. The probe never claims a slot and is removed immediately
                // when it connects or fails.
                RegisteredServer probe = failureProbe(player, states, now);
                if (probe != null) {
                    return probe;
                }
                return null;
            }
            sessions.put(attempt.record);
            logger.info("[place] mode={} session={} player={} -> {} reason={}",
                    attempt.record.mode.id(), attempt.record.sessionId, player.getUsername(),
                    attempt.record.workerId, attempt.record.decision.reason);
            return attempt.server;
        }
    }

    void onConnected(Player player, RegisteredServer server) {
        synchronized (lock) {
            SessionRecord record = sessions.get(player.getUniqueId());
            if (record == null) {
                return;
            }
            if (!record.serverName.equals(server.getServerInfo().getName())) {
                return;
            }
            if (record.probe) {
                sessions.remove(player.getUniqueId());
                player.disconnect(Component.text(RETRY_MESSAGE, NamedTextColor.RED));
                return;
            }
            long now = System.currentTimeMillis();
            if (record.state == SessionRecord.State.PENDING) {
                record.state = SessionRecord.State.ACTIVE;
                record.connectedAtMs = now;
                reservations.confirm(record.sessionId);
                record.decision.outcome = "CONNECTED";
                record.decision.outcomeDetail = "player confirmed on " + record.workerId;
                record.decision.handoffMs = now - record.createdAtMs;
                record.decision.connectedWorker = record.workerId;
                logTerminal(record.decision, "CONNECTED", record.decision.outcomeDetail);
                player.sendMessage(Component.text("[ChunkShift] ", NamedTextColor.AQUA)
                        .append(Component.text("Dungeon session on " + record.workerId
                                + " (" + record.mode.id() + ").", NamedTextColor.GRAY)));
            } else if (record.state == SessionRecord.State.FAILED) {
                sessions.remove(player.getUniqueId());
                player.disconnect(Component.text(TRANSFER_FAILED_MESSAGE, NamedTextColor.RED));
            }
        }
    }

    void onKicked(Player player, KickedFromServerEvent event) {
        synchronized (lock) {
            SessionRecord record = sessions.get(player.getUniqueId());
            if (record == null) {
                return;
            }
            if (!record.serverName.equals(event.getServer().getServerInfo().getName())) {
                return;
            }
            String kickReason = event.getServerKickReason()
                    .map(Component::toString)
                    .orElse("no reason supplied");
            long now = System.currentTimeMillis();

            if (record.probe) {
                sessions.remove(player.getUniqueId());
                event.setResult(KickedFromServerEvent.DisconnectPlayer.create(
                        Component.text(RETRY_MESSAGE, NamedTextColor.RED)));
                return;
            }

            // Velocity 3.5 reports kickedDuringServerConnect() == false for the
            // very first backend connection (connectedServer is still null), so
            // handle any PENDING transfer failure here, not only the flag.
            if (record.state == SessionRecord.State.PENDING) {
                record.state = SessionRecord.State.FAILED;
                reservations.release(record.sessionId);
                record.decision.outcome = "TRANSFER_FAILED";
                record.decision.outcomeDetail = "kicked while connecting from " + record.workerId + ": " + kickReason;
                record.decision.handoffMs = now - record.createdAtMs;
                logTerminal(record.decision, "TRANSFER_FAILED", record.decision.outcomeDetail);

                boolean canRetry = record.mode == PlacementMode.ADAPTIVE
                        && config.retryAlternativeOnFailedConnect
                        && record.attempt < 2;
                if (canRetry) {
                    Set<String> excluded = new HashSet<>();
                    excluded.add(record.workerId);
                    Attempt retry = reserveAttempt(player, usableStates(), PlacementMode.ADAPTIVE, now,
                            record.attempt + 1, excluded, record.sessionId, record);
                    if (retry != null) {
                        sessions.put(retry.record);
                        logger.warn("[place] session={} retry -> {} after {} failed: {}",
                                retry.record.sessionId, retry.record.workerId, record.workerId, kickReason);
                        event.setResult(KickedFromServerEvent.RedirectPlayer.create(retry.server,
                                Component.text("Worker unavailable; retrying on another worker...",
                                        NamedTextColor.YELLOW)));
                        return;
                    }
                }
                sessions.remove(player.getUniqueId());
                event.setResult(KickedFromServerEvent.DisconnectPlayer.create(
                        Component.text(TRANSFER_FAILED_MESSAGE, NamedTextColor.RED)));
                return;
            }

            if (record.state == SessionRecord.State.ACTIVE) {
                record.state = SessionRecord.State.FAILED;
                record.decision.outcome = "WORKER_DISCONNECT";
                record.decision.outcomeDetail = "session ended because worker " + record.workerId
                        + " kicked the player: " + kickReason;
                logTerminal(record.decision, "WORKER_DISCONNECT", record.decision.outcomeDetail);
                sessions.remove(player.getUniqueId());
                event.setResult(KickedFromServerEvent.DisconnectPlayer.create(
                        Component.text(WORKER_LOST_MESSAGE, NamedTextColor.RED)));
            }
        }
    }

    void onDisconnect(Player player) {
        synchronized (lock) {
            SessionRecord record = sessions.remove(player.getUniqueId());
            if (record == null) {
                return;
            }
            reservations.release(record.sessionId);
            if (record.probe) {
                return;
            }
            if (record.state == SessionRecord.State.PENDING && !record.outcomeLogged) {
                record.state = SessionRecord.State.FAILED;
                record.decision.outcome = "PLAYER_LEFT_BEFORE_CONNECT";
                record.decision.outcomeDetail = "player disconnected before the transfer confirmed";
                record.decision.handoffMs = System.currentTimeMillis() - record.createdAtMs;
                logTerminal(record.decision, "PLAYER_LEFT_BEFORE_CONNECT", record.decision.outcomeDetail);
            }
        }
    }

    void sweepTimeouts() {
        synchronized (lock) {
            long now = System.currentTimeMillis();
            for (SessionRecord record : sessions.all()) {
                if (record.probe && now >= record.deadlineMs) {
                    sessions.remove(record.playerId);
                    proxy.getPlayer(record.playerId).ifPresent(p -> p.disconnect(
                            Component.text(RETRY_MESSAGE, NamedTextColor.RED)));
                } else if (record.state == SessionRecord.State.PENDING && now >= record.deadlineMs) {
                    reservations.release(record.sessionId);
                    record.state = SessionRecord.State.FAILED;
                    record.decision.outcome = "TRANSFER_TIMEOUT";
                    record.decision.outcomeDetail = "no connection confirmation within "
                            + config.transferConfirmTimeoutMs + " ms";
                    record.decision.handoffMs = now - record.createdAtMs;
                    logTerminal(record.decision, "TRANSFER_TIMEOUT", record.decision.outcomeDetail);
                    sessions.remove(record.playerId);
                    proxy.getPlayer(record.playerId).ifPresent(p -> p.disconnect(
                            Component.text(TRANSFER_FAILED_MESSAGE, NamedTextColor.RED)));
                }
            }
            List<ReservationManager.Reservation> expired = reservations.sweep(now);
            if (!expired.isEmpty()) {
                logger.warn("[reserve] swept {} orphaned/expired reservation(s)", expired.size());
            }
        }
    }

    private Attempt reserveAttempt(Player player, List<WorkerState> states, PlacementMode mode,
                                   long now, int attemptNumber, Set<String> excluded,
                                   String sessionId, SessionRecord previous) {
        List<WorkerState> candidates = new ArrayList<>();
        for (WorkerState state : states) {
            if (!excluded.contains(state.workerId)) {
                candidates.add(state);
            }
        }
        if (candidates.isEmpty()) {
            PlacementDecision decision = emptyDecision(player, now);
            decision.reason = "no workers left after excluding failed worker(s)";
            logTerminal(decision, "NO_ELIGIBLE_WORKER", decision.reason);
            return null;
        }

        for (int reserveTry = 0; reserveTry < 2; reserveTry++) {
            Map<String, Integer> active = sessions.activeByWorker();
            Map<String, Integer> pending = reservations.pendingByWorker(now);
            Placement placement = Scheduler.choose(sessionId, player.getUsername(), mode, candidates,
                    active, pending, config.scheduler, now);
            if (!placement.hasWorker()) {
                logTerminal(placement.decision, "NO_ELIGIBLE_WORKER", placement.decision.reason);
                return null;
            }
            WorkerState selected = candidates.stream()
                    .filter(s -> s.workerId.equals(placement.selectedWorkerId))
                    .findFirst()
                    .orElse(null);
            if (selected == null || selected.status() == null) {
                logTerminal(placement.decision, "NO_ELIGIBLE_WORKER", "selected worker disappeared");
                return null;
            }
            WorkerStatus status = selected.status();
            int activeHere = active.getOrDefault(selected.workerId, 0);
            Optional<ReservationManager.Reservation> reservation = reservations.reserve(
                    sessionId, selected.workerId, status.capacity, activeHere,
                    config.reservationTtlMs, now);
            if (reservation.isEmpty()) {
                // A status refresh changed capacity between selection and reservation.
                // Re-run the policy once with fresh counts.
                now = System.currentTimeMillis();
                continue;
            }
            RegisteredServer server = proxy.getServer(placement.selectedServerName).orElse(null);
            if (server == null) {
                reservations.release(sessionId);
                placement.decision.outcome = "SERVER_NOT_REGISTERED";
                placement.decision.outcomeDetail = "velocity.toml has no server named "
                        + placement.selectedServerName;
                logTerminal(placement.decision, "SERVER_NOT_REGISTERED", placement.decision.outcomeDetail);
                return null;
            }
            SessionRecord record = new SessionRecord(sessionId, player.getUniqueId(), player.getUsername(),
                    mode, attemptNumber, placement.decision, placement.selectedWorkerId,
                    placement.selectedServerName, now, now + config.transferConfirmTimeoutMs, false);
            if (previous != null) {
                record.decision.outcomeDetail = "retry attempt " + attemptNumber
                        + " after " + previous.workerId;
            }
            return new Attempt(record, server);
        }
        PlacementDecision decision = emptyDecision(player, now);
        decision.reason = "could not reserve a slot after a capacity refresh; retry";
        logTerminal(decision, "RESERVATION_RACE", decision.reason);
        return null;
    }

    /**
     * Uses an existing (possibly stale) worker only to make Velocity send a
     * normal backend-kick/disconnect packet. No reservation is taken and the
     * session is marked PROBE, so it is never counted as a dungeon session.
     */
    private RegisteredServer failureProbe(Player player, List<WorkerState> states, long now) {
        WorkerState candidate = null;
        for (WorkerState state : states) {
            if (state.status() != null && proxy.getServer(state.serverName).isPresent()) {
                candidate = state;
                break;
            }
        }
        if (candidate == null) {
            return null;
        }
        RegisteredServer server = proxy.getServer(candidate.serverName).orElse(null);
        if (server == null) {
            return null;
        }
        PlacementDecision decision = emptyDecision(player, now);
        decision.reason = "no eligible worker; using " + candidate.workerId
                + " only to deliver the retry message";
        decision.outcome = "NO_ELIGIBLE_WORKER";
        String probeId = uniqueSessionId();
        SessionRecord record = new SessionRecord(probeId, player.getUniqueId(), player.getUsername(),
                config.mode, 0, decision, candidate.workerId, candidate.serverName,
                now, now + Math.min(6_000, config.transferConfirmTimeoutMs), true);
        record.state = SessionRecord.State.PROBE;
        record.outcomeLogged = true;
        sessions.put(record);
        return server;
    }

    private List<WorkerState> usableStates() {
        List<WorkerState> result = new ArrayList<>();
        for (WorkerState state : workers.list()) {
            boolean registered = proxy.getServer(state.serverName).isPresent();
            if (registered) {
                result.add(state);
            } else {
                WorkerStatus status = state.status();
                state = WorkerState.failed(state.workerId, state.serverName, status,
                        state.receivedAtMs(), "server '" + state.serverName + "' missing from velocity.toml");
                result.add(state);
            }
        }
        return result;
    }

    private PlacementDecision emptyDecision(Player player, long now) {
        PlacementDecision decision = new PlacementDecision();
        decision.timestamp = java.time.Instant.ofEpochMilli(now).toString();
        decision.sessionId = uniqueSessionId();
        decision.player = player.getUsername();
        decision.mode = config.mode.id();
        decision.attempt = 1;
        decision.workers = new ArrayList<>();
        for (WorkerState state : workers.list()) {
            Eligibility e = new Eligibility();
            e.workerId = state.workerId;
            e.serverName = state.serverName;
            if (state.status() != null) {
                e.label = state.status().label;
                e.machine = state.status().machine;
                e.capacity = state.status().capacity;
                e.msptMedian = state.status().msptMedian;
                e.msptP95 = state.status().msptP95;
                e.activeSessions = state.status().activeSessions;
            }
            e.fresh = state.isFresh(now, config.staleAfterMs);
            e.eligible = false;
            e.reason = state.lastError() == null ? "unavailable" : state.lastError();
            decision.workers.add(e);
        }
        return decision;
    }

    private void logTerminal(PlacementDecision decision, String outcome, String detail) {
        decision.outcome = outcome;
        decision.outcomeDetail = detail;
        decisionLog.append(decision);
        logger.info("[decision] {} session={} worker={} outcome={} detail={}",
                decision.mode, decision.sessionId, decision.selectedWorker, outcome, detail);
    }

    private static void disconnect(Player player, String message) {
        player.disconnect(Component.text(message, NamedTextColor.RED));
    }

    private String uniqueSessionId() {
        return "ses-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                + "-" + sessionCounter.incrementAndGet();
    }

    Map<String, Integer> pendingByWorker() {
        synchronized (lock) {
            return reservations.pendingByWorker(System.currentTimeMillis());
        }
    }

    List<ReservationManager.Reservation> reservations() {
        synchronized (lock) {
            return reservations.snapshot();
        }
    }

    List<SessionRecord> sessionSnapshot() {
        synchronized (lock) {
            return sessions.all();
        }
    }

    int activeSessionCount() {
        synchronized (lock) {
            return sessions.activeTotal();
        }
    }

    Map<String, Integer> activeByWorker() {
        synchronized (lock) {
            return sessions.activeByWorker();
        }
    }

    private record Attempt(SessionRecord record, RegisteredServer server) {
    }
}
