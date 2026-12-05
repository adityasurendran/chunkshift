package dev.chunkshift.proxy;

import com.google.gson.JsonObject;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlacementMode;

import java.util.UUID;

final class SessionRecord {
    enum State {
        PENDING,
        ACTIVE,
        MIGRATING,
        FAILED,
        /** A message-delivery connection that never claims a dungeon slot. */
        PROBE
    }

    final String sessionId;
    final UUID playerId;
    final String playerName;
    final PlacementMode mode;
    final int attempt;
    final PlacementDecision decision;
    volatile String workerId;
    volatile String serverName;
    final long createdAtMs;
    final long deadlineMs;
    final boolean probe;

    volatile State state = State.PENDING;
    volatile long connectedAtMs;
    volatile boolean outcomeLogged;

    // Operator migration: stage on destination, transfer, apply on join.
    volatile String migrationTargetWorker;
    volatile String migrationTargetServer;
    volatile String migrationCheckpointId;
    volatile String migrationReservationKey;
    volatile long migrationStartedMs;
    volatile long migrationDeadlineMs;
    volatile JsonObject migrationCheckpoint;
    volatile PlacementDecision migrationDecision;

    SessionRecord(String sessionId, UUID playerId, String playerName, PlacementMode mode, int attempt,
                  PlacementDecision decision, String workerId, String serverName, long createdAtMs, long deadlineMs,
                  boolean probe) {
        this.sessionId = sessionId;
        this.playerId = playerId;
        this.playerName = playerName;
        this.mode = mode;
        this.attempt = attempt;
        this.decision = decision;
        this.workerId = workerId;
        this.serverName = serverName;
        this.createdAtMs = createdAtMs;
        this.deadlineMs = deadlineMs;
        this.probe = probe;
    }
}
