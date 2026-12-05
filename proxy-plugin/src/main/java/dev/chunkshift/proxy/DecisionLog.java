package dev.chunkshift.proxy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.chunkshift.core.Eligibility;
import dev.chunkshift.core.PlacementDecision;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Append-only JSONL evidence log plus in-memory tail for the dashboard.
 * Every row is terminal: it contains the transfer outcome, not just the intent.
 *
 * seq/eventId make the log safe to replicate to every worker and merge back
 * after the proxy machine is lost. Recovered rows are written into the local
 * JSONL as well, so a fresh proxy can rebuild from any worker snapshot.
 */
final class DecisionLog {
    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final int MEMORY_LIMIT = 300;

    private final Path logFile;
    private final Path exportDir;
    private final Gson gson;
    private final Gson prettyGson;
    private final Deque<PlacementDecision> recent = new ArrayDeque<>();
    private final Set<String> eventIds = new HashSet<>();
    private final AtomicLong sequence = new AtomicLong();

    DecisionLog(Path dataDirectory, ProxyConfig config, Gson gson) throws IOException {
        this.logFile = dataDirectory.resolve(config.decisionLog).normalize();
        this.exportDir = dataDirectory.resolve(config.exportDir).normalize();
        this.gson = gson;
        this.prettyGson = new GsonBuilder().setPrettyPrinting().create();
        Files.createDirectories(logFile.getParent());
        Files.createDirectories(exportDir);
        loadExisting();
    }

    synchronized void append(PlacementDecision decision) {
        prepare(decision);
        if (!eventIds.add(decision.eventId)) {
            return;
        }
        appendToMemory(decision);
        writeLine(decision);
    }

    /**
     * Merges rows fetched from a worker mirror. Used at proxy startup when the
     * local JSONL is missing or behind. Idempotent by eventId.
     */
    synchronized int merge(List<PlacementDecision> recovered) {
        int added = 0;
        for (PlacementDecision decision : recovered) {
            if (decision == null) {
                continue;
            }
            prepare(decision);
            if (!eventIds.add(decision.eventId)) {
                continue;
            }
            appendToMemory(decision);
            writeLine(decision);
            added++;
        }
        return added;
    }

    /**
     * Replaces the local log with a snapshot recovered from worker mirrors.
     * Used by the explicit operator recovery endpoint when the local JSONL was
     * deleted while the proxy stayed up.
     */
    synchronized int rebuild(List<PlacementDecision> recovered) {
        if (recovered == null || recovered.isEmpty()) {
            return 0;
        }
        Map<String, PlacementDecision> unique = new LinkedHashMap<>();
        for (PlacementDecision decision : recovered) {
            if (decision == null) {
                continue;
            }
            if (decision.eventId == null || decision.eventId.isBlank()) {
                decision.eventId = eventIdOf(decision);
            }
            unique.putIfAbsent(decision.eventId, decision);
        }
        if (unique.isEmpty()) {
            return 0;
        }
        recent.clear();
        eventIds.clear();
        sequence.set(0);
        StringBuilder sb = new StringBuilder();
        for (PlacementDecision decision : unique.values()) {
            prepare(decision);
            eventIds.add(decision.eventId);
            appendToMemory(decision);
            sb.append(gson.toJson(decision)).append(System.lineSeparator());
        }
        try {
            Files.writeString(logFile, sb.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            System.err.println("[ChunkShift] could not rebuild decision log: " + e.getMessage());
        }
        return unique.size();
    }

    synchronized List<PlacementDecision> recent(int limit) {
        int skip = Math.max(0, recent.size() - Math.max(0, limit));
        List<PlacementDecision> result = new ArrayList<>();
        int i = 0;
        for (PlacementDecision decision : recent) {
            if (i++ >= skip) {
                result.add(decision);
            }
        }
        return result;
    }

    synchronized List<PlacementDecision> all() {
        return new ArrayList<>(recent);
    }

    /** Reads rows after a replication sequence, for backfilling a worker. */
    synchronized List<PlacementDecision> since(long afterSeq, int limit) {
        List<PlacementDecision> result = new ArrayList<>();
        if (Files.notExists(logFile)) {
            return result;
        }
        int max = Math.max(1, limit);
        try (Stream<String> lines = Files.lines(logFile, StandardCharsets.UTF_8)) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    PlacementDecision decision = gson.fromJson(line, PlacementDecision.class);
                    if (decision != null && decision.seq > afterSeq) {
                        result.add(decision);
                        if (result.size() >= max) {
                            break;
                        }
                    }
                } catch (Exception ignored) {
                    // Skip a partial/corrupt line.
                }
            }
        } catch (IOException ignored) {
            // Treat an unreadable log as empty; the worker copy can recover it.
        }
        return result;
    }

    synchronized long latestSeq() {
        return sequence.get();
    }

    synchronized int totalCount() {
        return eventIds.size();
    }

    synchronized ExportResult export() throws IOException {
        String stamp = FILE_STAMP.format(Instant.now());
        Path json = exportDir.resolve("decisions-" + stamp + ".json");
        Path csv = exportDir.resolve("decisions-" + stamp + ".csv");
        List<PlacementDecision> snapshot = since(0, 100_000);
        Files.writeString(json, prettyGson.toJson(snapshot), StandardCharsets.UTF_8);
        Files.writeString(csv, csvText(snapshot), StandardCharsets.UTF_8);
        return new ExportResult(json, csv, snapshot.size());
    }

    synchronized String csvText() {
        return csvText(since(0, 100_000));
    }

    private String csvText(List<PlacementDecision> decisions) {
        StringBuilder sb = new StringBuilder();
        sb.append("seq,timestamp,sessionId,player,mode,attempt,selectedWorker,selectedServer,outcome,handoffMs,")
                .append("eligibleCount,reason,workerMetrics\n");
        for (PlacementDecision d : decisions) {
            sb.append(d.seq).append(',')
                    .append(csv(d.timestamp)).append(',')
                    .append(csv(d.sessionId)).append(',')
                    .append(csv(d.player)).append(',')
                    .append(csv(d.mode)).append(',')
                    .append(d.attempt).append(',')
                    .append(csv(d.selectedWorker)).append(',')
                    .append(csv(d.selectedServer)).append(',')
                    .append(csv(d.outcome)).append(',')
                    .append(d.handoffMs == null ? "" : d.handoffMs).append(',')
                    .append(d.eligibleCount).append(',')
                    .append(csv(d.reason)).append(',')
                    .append(csv(workerMetrics(d))).append('\n');
        }
        return sb.toString();
    }

    private void prepare(PlacementDecision decision) {
        if (decision.eventId == null || decision.eventId.isBlank()) {
            decision.eventId = eventIdOf(decision);
        }
        if (decision.seq <= 0) {
            decision.seq = sequence.incrementAndGet();
        } else {
            sequence.accumulateAndGet(decision.seq, Math::max);
        }
    }

    private static String eventIdOf(PlacementDecision decision) {
        String session = decision.sessionId == null ? "unknown" : decision.sessionId;
        String outcome = decision.outcome == null ? "UNKNOWN" : decision.outcome;
        String stamp = decision.timestamp == null ? "" : decision.timestamp;
        return session + "#" + decision.attempt + "#" + stamp + "#" + outcome;
    }

    private void appendToMemory(PlacementDecision decision) {
        recent.addLast(decision);
        while (recent.size() > MEMORY_LIMIT) {
            recent.removeFirst();
        }
    }

    private void writeLine(PlacementDecision decision) {
        try {
            Files.writeString(logFile, gson.toJson(decision) + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("[ChunkShift] could not append decision log: " + e.getMessage());
        }
    }

    private static String workerMetrics(PlacementDecision d) {
        StringBuilder sb = new StringBuilder();
        for (Eligibility e : d.workers) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            sb.append(e.workerId)
                    .append(":median=").append(String.format(Locale.ROOT, "%.2f", e.msptMedian))
                    .append(",p95=").append(String.format(Locale.ROOT, "%.2f", e.msptP95))
                    .append(",used=").append(e.usedSlots).append('/').append(e.capacity)
                    .append(",eligible=").append(e.eligible)
                    .append(",reason=").append(e.reason);
        }
        return sb.toString();
    }

    private static String csv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private void loadExisting() {
        if (Files.notExists(logFile)) {
            return;
        }
        List<PlacementDecision> allLoaded = new ArrayList<>();
        boolean needsRewrite = false;
        try (Stream<String> lines = Files.lines(logFile, StandardCharsets.UTF_8)) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    PlacementDecision decision = gson.fromJson(line, PlacementDecision.class);
                    if (decision == null) {
                        continue;
                    }
                    if (decision.seq <= 0 || decision.eventId == null || decision.eventId.isBlank()) {
                        needsRewrite = true;
                    }
                    prepare(decision);
                    eventIds.add(decision.eventId);
                    appendToMemory(decision);
                    allLoaded.add(decision);
                } catch (Exception ignored) {
                    // Skip a partial/corrupt line from an abrupt stop.
                }
            }
        } catch (IOException ignored) {
            // A missing/unreadable history is not fatal.
        }
        if (needsRewrite && !allLoaded.isEmpty()) {
            // Migrate the pre-replication JSONL in place so every row has a
            // stable seq/eventId. This also makes future syncs idempotent.
            StringBuilder sb = new StringBuilder();
            for (PlacementDecision decision : allLoaded) {
                sb.append(gson.toJson(decision)).append(System.lineSeparator());
            }
            try {
                Files.writeString(logFile, sb.toString(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } catch (IOException e) {
                System.err.println("[ChunkShift] could not migrate decision log: " + e.getMessage());
            }
        }
    }

    record ExportResult(Path json, Path csv, int rows) {
    }
}
