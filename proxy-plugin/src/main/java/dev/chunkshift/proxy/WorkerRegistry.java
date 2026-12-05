package dev.chunkshift.proxy;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.WorkerState;
import dev.chunkshift.core.WorkerStatus;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Polls the Paper workers' embedded status endpoints. HTTP is used instead of
 * plugin messaging so idle workers are observable even when no player is on
 * them. Worker endpoints must stay on the trusted LAN / private overlay.
 */
final class WorkerRegistry implements AutoCloseable {
    private final ProxyConfig config;
    private final Gson gson;
    private final Logger logger;
    private final HttpClient client;
    private final ExecutorService ioPool;
    private final ScheduledExecutorService poller;
    private final Map<String, WorkerState> states = new ConcurrentHashMap<>();
    private final Map<String, Long> lastReportEpochMs = new ConcurrentHashMap<>();
    private final Map<String, Long> lastReportChangeAtMs = new ConcurrentHashMap<>();
    private final AtomicBoolean pollRunning = new AtomicBoolean();

    WorkerRegistry(ProxyConfig config, Gson gson, Logger logger) {
        this.config = config;
        this.gson = gson;
        this.logger = logger;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(250, config.httpTimeoutMs)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.ioPool = Executors.newFixedThreadPool(Math.max(2, Math.min(8, config.workers.size() * 2)),
                r -> daemon(r, "ChunkShift-worker-io"));
        this.poller = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "ChunkShift-poller"));
    }

    void start() {
        for (ProxyConfig.WorkerConfig worker : config.workers) {
            states.putIfAbsent(worker.id, WorkerState.failed(worker.id, worker.serverName, null,
                    System.currentTimeMillis(), "waiting for first poll"));
        }
        refreshAllBlocking(config.httpTimeoutMs * 2);
        poller.scheduleWithFixedDelay(this::pollSafe, config.pollIntervalMs, config.pollIntervalMs,
                TimeUnit.MILLISECONDS);
    }

    private void pollSafe() {
        if (!pollRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (ProxyConfig.WorkerConfig worker : config.workers) {
                futures.add(CompletableFuture.runAsync(() -> refreshOne(worker), ioPool));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                    .get(config.httpTimeoutMs + 250, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // Individual workers already carry their error state.
        } finally {
            pollRunning.set(false);
        }
    }

    /** Used once at startup and on the rare join before the first poll lands. */
    boolean refreshAllBlocking(long timeoutMs) {
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (ProxyConfig.WorkerConfig worker : config.workers) {
            futures.add(CompletableFuture.runAsync(() -> refreshOne(worker), ioPool));
        }
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                    .get(timeoutMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void refreshOne(ProxyConfig.WorkerConfig worker) {
        long now = System.currentTimeMillis();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(worker.adminUrl + "/status"))
                    .timeout(config.httpTimeout())
                    .GET();
            if (!worker.token.isBlank()) {
                builder.header("X-ChunkShift-Token", worker.token);
            }
            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode() + " from " + worker.adminUrl + "/status");
            }
            WorkerStatus status = gson.fromJson(response.body(), WorkerStatus.class);
            if (status == null || !status.hasIdentity()) {
                throw new IOException("invalid status payload");
            }
            if (!worker.id.equals(status.workerId)) {
                throw new IOException("worker id mismatch: expected " + worker.id + ", got " + status.workerId);
            }
            if (!worker.serverName.equals(status.serverName)) {
                throw new IOException("server name mismatch: expected " + worker.serverName + ", got " + status.serverName);
            }

            // A worker can answer HTTP while its main thread is wedged. If the
            // reported snapshot timestamp stops advancing, treat the telemetry
            // as stale even though the socket is still alive.
            Long previousReport = lastReportEpochMs.get(worker.id);
            long changedAt;
            if (previousReport == null || previousReport != status.reportedAtEpochMs) {
                lastReportEpochMs.put(worker.id, status.reportedAtEpochMs);
                changedAt = now;
                lastReportChangeAtMs.put(worker.id, changedAt);
            } else {
                changedAt = lastReportChangeAtMs.getOrDefault(worker.id, now);
            }
            long unchangedFor = now - changedAt;
            if (unchangedFor > config.staleAfterMs) {
                states.put(worker.id, WorkerState.failed(worker.id, worker.serverName, status, now,
                        "telemetry snapshot has not advanced for " + unchangedFor + " ms"));
                return;
            }

            states.put(worker.id, WorkerState.fresh(worker.id, worker.serverName, status, now));
        } catch (Exception e) {
            WorkerState previous = states.get(worker.id);
            WorkerStatus lastKnown = previous == null ? null : previous.status();
            String message = e.getClass().getSimpleName() + ": " + e.getMessage();
            states.put(worker.id, WorkerState.failed(worker.id, worker.serverName, lastKnown, now, message));
        }
    }

    List<WorkerState> list() {
        List<WorkerState> copy = new ArrayList<>(states.values());
        copy.sort(Comparator.comparing(s -> s.workerId));
        return copy;
    }

    Optional<WorkerState> find(String workerId) {
        return Optional.ofNullable(states.get(workerId));
    }

    Map<String, WorkerStatus> statuses() {
        Map<String, WorkerStatus> result = new LinkedHashMap<>();
        list().forEach(state -> {
            if (state.status() != null) {
                result.put(state.workerId, state.status());
            }
        });
        return result;
    }

    HttpResponse<String> postJson(String workerId, String path, JsonObject body) throws IOException, InterruptedException {
        ProxyConfig.WorkerConfig worker = config.workers.stream()
                .filter(w -> w.id.equals(workerId))
                .findFirst()
                .orElseThrow(() -> new IOException("unknown worker " + workerId));
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(worker.adminUrl + path))
                .timeout(Duration.ofMillis(Math.max(1500, config.httpTimeoutMs * 3)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body)));
        if (!worker.token.isBlank()) {
            builder.header("X-ChunkShift-Token", worker.token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> load(String workerId, int mobs, int seconds) throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("mobs", mobs);
        body.addProperty("seconds", seconds);
        return postJson(workerId, "/admin/load", body);
    }

    HttpResponse<String> reset(String workerId) throws IOException, InterruptedException {
        return postJson(workerId, "/admin/reset", new JsonObject());
    }

    MirrorSummary mirrorSummary(String workerId) throws IOException, InterruptedException {
        JsonObject body = getJson(workerId, "/mirror/summary");
        return new MirrorSummary(
                body.has("enabled") && body.get("enabled").getAsBoolean(),
                body.has("ready") && body.get("ready").getAsBoolean(),
                body.has("decisionCount") ? body.get("decisionCount").getAsInt() : 0,
                body.has("latestSeq") ? body.get("latestSeq").getAsLong() : 0,
                body.has("dbSizeBytes") ? body.get("dbSizeBytes").getAsLong() : 0);
    }

    List<PlacementDecision> mirrorFetch(String workerId, long afterSeq, int limit)
            throws IOException, InterruptedException {
        JsonObject body = getJson(workerId, "/mirror/decisions?after=" + Math.max(0, afterSeq)
                + "&limit=" + Math.max(1, Math.min(5000, limit)));
        List<PlacementDecision> result = new ArrayList<>();
        JsonElement element = body.get("decisions");
        if (element != null && element.isJsonArray()) {
            for (JsonElement row : element.getAsJsonArray()) {
                PlacementDecision decision = gson.fromJson(row, PlacementDecision.class);
                if (decision != null) {
                    result.add(decision);
                }
            }
        }
        return result;
    }

    HttpResponse<String> mirrorPush(String workerId, List<PlacementDecision> decisions)
            throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.add("decisions", gson.toJsonTree(decisions));
        return postJson(workerId, "/mirror/decisions", body);
    }

    JsonObject checkpointCapture(String workerId, String playerName, String sessionId)
            throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("action", "capture");
        body.addProperty("player", playerName);
        body.addProperty("sessionId", sessionId);
        JsonObject response = gson.fromJson(postJson(workerId, "/admin/checkpoint", body).body(),
                JsonObject.class);
        if (response == null || !response.has("checkpoint")) {
            throw new IOException("worker " + workerId + " returned no checkpoint");
        }
        return response.getAsJsonObject("checkpoint");
    }

    JsonObject checkpointStage(String workerId, JsonObject checkpoint)
            throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("action", "stage");
        body.add("checkpoint", checkpoint);
        HttpResponse<String> response = postJson(workerId, "/admin/checkpoint", body);
        if (response.statusCode() != 200) {
            throw new IOException("stage on " + workerId + " returned HTTP " + response.statusCode()
                    + ": " + response.body());
        }
        return gson.fromJson(response.body(), JsonObject.class);
    }

    void checkpointClear(String workerId, String playerUuid) throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("action", "clear");
        body.addProperty("playerUuid", playerUuid);
        postJson(workerId, "/admin/checkpoint", body);
    }

    private JsonObject getJson(String workerId, String path) throws IOException, InterruptedException {
        ProxyConfig.WorkerConfig worker = config.workers.stream()
                .filter(w -> w.id.equals(workerId))
                .findFirst()
                .orElseThrow(() -> new IOException("unknown worker " + workerId));
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(worker.adminUrl + path))
                .timeout(config.httpTimeout())
                .GET();
        if (!worker.token.isBlank()) {
            builder.header("X-ChunkShift-Token", worker.token);
        }
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + " from " + worker.adminUrl + path);
        }
        return gson.fromJson(response.body(), JsonObject.class);
    }

    record MirrorSummary(boolean enabled, boolean ready, int decisionCount, long latestSeq,
                         long dbSizeBytes) {
    }

    @Override
    public void close() {
        poller.shutdownNow();
        ioPool.shutdownNow();
    }

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }
}
