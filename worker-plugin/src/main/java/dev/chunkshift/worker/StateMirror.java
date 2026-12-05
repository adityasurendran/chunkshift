package dev.chunkshift.worker;

import com.google.gson.Gson;
import dev.chunkshift.core.PlacementDecision;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Every worker keeps a full local SQLite copy of the proxy's decision/evidence
 * stream. This is intentionally not a central database: the proxy pushes rows
 * to all workers, and any worker can hand a fresh proxy its history after the
 * leader laptop is lost.
 *
 * No Bukkit objects are touched here. HTTP threads may call insert/fetch/
 * summary; operations are synchronized on one SQLite connection.
 */
final class StateMirror implements AutoCloseable {
    private final Path dbPath;
    private final Gson gson;
    private final boolean enabled;

    private Connection connection;
    private volatile int decisionCount;
    private volatile long latestSeq;
    private volatile long dbSizeBytes;
    private volatile boolean ready;

    StateMirror(Path dataDirectory, WorkerConfig config, Gson gson) {
        this(dataDirectory.resolve(config.mirrorPath).normalize(), config.mirrorEnabled, gson);
    }

    StateMirror(Path dbPath, boolean enabled, Gson gson) {
        this.dbPath = dbPath.normalize();
        this.gson = gson;
        this.enabled = enabled;
    }

    synchronized void start() {
        if (!enabled) {
            return;
        }
        try {
            Files.createDirectories(dbPath.getParent());
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=NORMAL");
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS decisions (
                            event_id TEXT PRIMARY KEY,
                            seq INTEGER NOT NULL,
                            received_at INTEGER NOT NULL,
                            payload TEXT NOT NULL
                        )
                        """);
                statement.execute("CREATE INDEX IF NOT EXISTS idx_decisions_seq ON decisions(seq)");
            }
            refreshCountersLocked();
            ready = true;
        } catch (Exception e) {
            ready = false;
            System.err.println("[ChunkShiftWorker] state mirror disabled: " + e.getMessage());
        }
    }

    boolean isReady() {
        return enabled && ready;
    }

    boolean isEnabled() {
        return enabled;
    }

    /**
     * Idempotent upsert. The proxy assigns seq; if an old row has no seq, the
     * worker assigns one above the local maximum.
     */
    synchronized int insert(List<PlacementDecision> decisions) {
        if (!isReady() || decisions == null || decisions.isEmpty()) {
            return 0;
        }
        int changed = 0;
        try {
            connection.setAutoCommit(false);
            long next = latestSeq + 1;
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO decisions(event_id, seq, received_at, payload)
                    VALUES(?, ?, ?, ?)
                    ON CONFLICT(event_id) DO UPDATE SET
                        seq = excluded.seq,
                        received_at = excluded.received_at,
                        payload = excluded.payload
                    """)) {
                long now = System.currentTimeMillis();
                for (PlacementDecision decision : decisions) {
                    if (decision == null) {
                        continue;
                    }
                    if (decision.eventId == null || decision.eventId.isBlank()) {
                        decision.eventId = eventIdOf(decision);
                    }
                    if (decision.seq <= 0) {
                        decision.seq = next++;
                    }
                    ps.setString(1, decision.eventId);
                    ps.setLong(2, decision.seq);
                    ps.setLong(3, now);
                    ps.setString(4, gson.toJson(decision));
                    ps.addBatch();
                    changed++;
                }
                ps.executeBatch();
            }
            connection.commit();
            refreshCountersLocked();
            return changed;
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
                // Keep the original error.
            }
            System.err.println("[ChunkShiftWorker] state mirror insert failed: " + e.getMessage());
            return 0;
        } finally {
            try {
                connection.setAutoCommit(true);
            } catch (SQLException ignored) {
                // Connection may be closing.
            }
        }
    }

    synchronized List<PlacementDecision> fetchAfter(long afterSeq, int limit) {
        List<PlacementDecision> result = new ArrayList<>();
        if (!isReady()) {
            return result;
        }
        int max = Math.max(1, Math.min(5000, limit));
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT payload FROM decisions WHERE seq > ? ORDER BY seq ASC LIMIT ?
                """)) {
            ps.setLong(1, Math.max(0, afterSeq));
            ps.setInt(2, max);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        PlacementDecision decision = gson.fromJson(rs.getString(1), PlacementDecision.class);
                        if (decision != null) {
                            result.add(decision);
                        }
                    } catch (Exception ignored) {
                        // Skip a corrupt payload but keep serving the rest.
                    }
                }
            }
        } catch (SQLException e) {
            System.err.println("[ChunkShiftWorker] state mirror fetch failed: " + e.getMessage());
        }
        return result;
    }

    synchronized Summary summary() {
        if (!isReady()) {
            return new Summary(enabled, false, 0, 0, dbPath.toString(), 0L);
        }
        return new Summary(true, true, decisionCount, latestSeq, dbPath.toString(), dbSizeBytes);
    }

    private void refreshCountersLocked() {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT COUNT(*), COALESCE(MAX(seq), 0) FROM decisions")) {
            if (rs.next()) {
                decisionCount = rs.getInt(1);
                latestSeq = rs.getLong(2);
            }
        } catch (SQLException e) {
            System.err.println("[ChunkShiftWorker] state mirror counter refresh failed: " + e.getMessage());
        }
        try {
            dbSizeBytes = Files.exists(dbPath) ? Files.size(dbPath) : 0L;
        } catch (IOException ignored) {
            dbSizeBytes = 0L;
        }
    }

    private static String eventIdOf(PlacementDecision decision) {
        String session = decision.sessionId == null ? "unknown" : decision.sessionId;
        String outcome = decision.outcome == null ? "UNKNOWN" : decision.outcome;
        String stamp = decision.timestamp == null ? "" : decision.timestamp;
        return session + "#" + decision.attempt + "#" + stamp + "#" + outcome;
    }

    @Override
    public synchronized void close() {
        ready = false;
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // Shutdown is best effort.
            }
            connection = null;
        }
    }

    record Summary(
            boolean enabled,
            boolean ready,
            int decisionCount,
            long latestSeq,
            String dbPath,
            long dbSizeBytes
    ) {
    }
}
