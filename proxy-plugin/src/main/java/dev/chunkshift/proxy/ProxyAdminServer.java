package dev.chunkshift.proxy;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlacementMode;
import dev.chunkshift.core.ReservationManager;
import dev.chunkshift.core.WorkerState;
import dev.chunkshift.core.WorkerStatus;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Embedded operator API + status page. Read-only status is intentionally public
 * on the trusted LAN so a judge can watch; every mutation requires the admin
 * bearer token.
 */
final class ProxyAdminServer implements AutoCloseable {
    private final ProxyConfig config;
    private final WorkerRegistry workers;
    private final PlacementCoordinator coordinator;
    private final SessionRegistry sessions;
    private final DecisionLog decisionLog;
    private final StateReplicator stateReplicator;
    private final Gson gson;
    private final Logger logger;
    private HttpServer server;
    private ExecutorService executor;

    ProxyAdminServer(ProxyConfig config, WorkerRegistry workers, PlacementCoordinator coordinator,
                     SessionRegistry sessions, DecisionLog decisionLog, StateReplicator stateReplicator,
                     Gson gson, Logger logger) {
        this.config = config;
        this.workers = workers;
        this.coordinator = coordinator;
        this.sessions = sessions;
        this.decisionLog = decisionLog;
        this.stateReplicator = stateReplicator;
        this.gson = gson;
        this.logger = logger;
    }

    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(config.adminBind, config.adminPort), 0);
        executor = Executors.newFixedThreadPool(4, r -> {
            Thread thread = new Thread(r, "ChunkShift-admin-http");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", this::route);
        server.start();
        logger.info("[admin] status page http://{}:{}/ (control token {})",
                config.adminBind, config.adminPort,
                config.adminToken().isBlank() ? "NOT SET — mutations disabled" : "configured");
    }

    private void route(HttpExchange exchange) throws IOException {
        addCors(exchange);
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        String path = exchange.getRequestURI().getPath();
        try {
            switch (path) {
                case "/", "/dashboard" -> serveDashboard(exchange);
                case "/health" -> sendJson(exchange, 200, Map.of("ok", true, "service", "chunkshift-proxy"));
                case "/api/status" -> {
                    if (!config.publicStatus && !authorized(exchange)) {
                        sendJson(exchange, 401, Map.of("error", "status requires admin token"));
                        return;
                    }
                    sendJson(exchange, 200, status());
                }
                case "/api/decisions" -> {
                    int limit = queryInt(exchange, "limit", 50);
                    sendJson(exchange, 200, decisionLog.recent(limit));
                }
                case "/api/decisions.csv" -> sendText(exchange, 200, "text/csv; charset=utf-8",
                        decisionLog.csvText());
                case "/api/export" -> {
                    if (!requireAuth(exchange)) return;
                    if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                        sendJson(exchange, 405, Map.of("error", "POST required"));
                        return;
                    }
                    DecisionLog.ExportResult result = decisionLog.export();
                    sendJson(exchange, 200, Map.of(
                            "rows", result.rows(),
                            "json", result.json().toAbsolutePath().toString(),
                            "csv", result.csv().toAbsolutePath().toString()));
                }
                case "/api/mode" -> handleMode(exchange);
                case "/api/load" -> handleLoad(exchange);
                case "/api/reset" -> handleReset(exchange);
                case "/api/state/recover" -> handleStateRecover(exchange);
                case "/api/migrate" -> handleMigrate(exchange);
                default -> sendJson(exchange, 404, Map.of("error", "not found", "path", path));
            }
        } catch (Exception e) {
            logger.warn("[admin] {} failed: {}", path, e.toString());
            sendJson(exchange, 500, Map.of("error", e.getClass().getSimpleName(),
                    "detail", e.getMessage() == null ? "" : e.getMessage()));
        }
    }

    private void handleMigrate(HttpExchange exchange) throws IOException {
        if (!requireAuth(exchange)) return;
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "POST required"));
            return;
        }
        JsonObject body = body(exchange);
        String player = body.has("player") ? body.get("player").getAsString() : "";
        String worker = body.has("worker") ? body.get("worker").getAsString() : "";
        String result = coordinator.migrateByName(player, worker);
        sendJson(exchange, 200, Map.of("ok", true, "result", result, "player", player, "target", worker));
    }

    private void handleStateRecover(HttpExchange exchange) throws IOException {
        if (!requireAuth(exchange)) return;
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "POST required"));
            return;
        }
        int rebuilt = stateReplicator.recoverNow();
        logger.info("[state] operator recovery rebuilt {} row(s)", rebuilt);
        sendJson(exchange, 200, Map.of(
                "ok", true,
                "rebuilt", rebuilt,
                "localDecisionCount", decisionLog.totalCount(),
                "localLatestSeq", decisionLog.latestSeq()));
    }

    private void handleMode(HttpExchange exchange) throws IOException {
        if (!requireAuth(exchange)) return;
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "POST required"));
            return;
        }
        JsonObject body = body(exchange);
        String value = body.has("mode") ? body.get("mode").getAsString() : "";
        PlacementMode mode = PlacementMode.parse(value).orElse(null);
        if (mode == null) {
            sendJson(exchange, 400, Map.of("error", "mode must be adaptive, pinned-a, or pinned-b"));
            return;
        }
        PlacementMode previous = config.mode;
        config.setMode(mode);
        logger.info("[mode] {} -> {}", previous.id(), mode.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("previous", previous.id());
        result.put("mode", mode.id());
        result.put("note", "existing sessions stay on their worker; only new session starts are affected");
        sendJson(exchange, 200, result);
    }

    private void handleLoad(HttpExchange exchange) throws IOException {
        if (!requireAuth(exchange)) return;
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "POST required"));
            return;
        }
        JsonObject body = body(exchange);
        String worker = body.has("worker") ? body.get("worker").getAsString() : "";
        int mobs = body.has("mobs") ? body.get("mobs").getAsInt() : 600;
        int seconds = body.has("seconds") ? body.get("seconds").getAsInt() : 60;
        if (worker.isBlank()) {
            sendJson(exchange, 400, Map.of("error", "worker is required (worker-a, worker-b, or all)"));
            return;
        }
        if (mobs < 1 || mobs > 10_000 || seconds < 1 || seconds > 3600) {
            sendJson(exchange, 400, Map.of("error", "mobs must be 1..10000 and seconds 1..3600"));
            return;
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (String id : expandWorker(worker)) {
            try {
                var response = workers.load(id, mobs, seconds);
                results.add(Map.of("worker", id, "status", response.statusCode(), "body", response.body()));
                logger.info("[load] {} mobs={} seconds={} -> HTTP {}", id, mobs, seconds, response.statusCode());
            } catch (Exception e) {
                results.add(Map.of("worker", id, "status", 0, "error", String.valueOf(e.getMessage())));
            }
        }
        sendJson(exchange, 200, Map.of("ok", true, "results", results));
    }

    private void handleReset(HttpExchange exchange) throws IOException {
        if (!requireAuth(exchange)) return;
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "POST required"));
            return;
        }
        JsonObject body = body(exchange);
        String worker = body.has("worker") ? body.get("worker").getAsString() : "all";
        List<Map<String, Object>> results = new ArrayList<>();
        for (String id : expandWorker(worker)) {
            try {
                var response = workers.reset(id);
                results.add(Map.of("worker", id, "status", response.statusCode(), "body", response.body()));
                logger.info("[reset] {} -> HTTP {}", id, response.statusCode());
            } catch (Exception e) {
                results.add(Map.of("worker", id, "status", 0, "error", String.valueOf(e.getMessage())));
            }
        }
        sendJson(exchange, 200, Map.of("ok", true, "results", results));
    }

    private List<String> expandWorker(String worker) {
        if (worker.equalsIgnoreCase("all")) {
            return config.workers.stream().map(w -> w.id).toList();
        }
        return List.of(worker);
    }

    Map<String, Object> status() {
        long now = System.currentTimeMillis();
        Map<String, Integer> active = coordinator.activeByWorker();
        Map<String, Integer> pending = coordinator.pendingByWorker();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("service", "ChunkShift");
        root.put("timestamp", now);
        root.put("mode", config.mode.id());
        root.put("activeSessions", coordinator.activeSessionCount());
        root.put("controlEnabled", !config.adminToken().isBlank());
        Map<String, Object> replicated = new LinkedHashMap<>();
        replicated.put("mode", "full-copy-on-every-worker");
        replicated.put("localLatestSeq", decisionLog.latestSeq());
        replicated.put("localDecisionCount", decisionLog.totalCount());
        replicated.put("recovery", "proxy startup pulls the history from any reachable worker mirror");
        replicated.put("note", "live sessions are not migrated; decision/evidence history is");
        root.put("stateReplication", replicated);

        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("staleAfterMs", config.staleAfterMs);
        policy.put("minWindowTicks", config.scheduler.minWindowTicks);
        policy.put("maxMspt", config.scheduler.maxMspt);
        policy.put("utilizationWeight", config.scheduler.utilizationWeight);
        policy.put("msptWeight", config.scheduler.msptWeight);
        policy.put("reservationTtlMs", config.reservationTtlMs);
        policy.put("transferConfirmTimeoutMs", config.transferConfirmTimeoutMs);
        policy.put("tieBreak", "pressure, then utilisation, then worker id");
        root.put("policy", policy);

        List<Map<String, Object>> workerViews = new ArrayList<>();
        for (WorkerState state : workers.list()) {
            WorkerStatus status = state.status();
            int activeHere = active.getOrDefault(state.workerId, 0);
            int pendingHere = pending.getOrDefault(state.workerId, 0);
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("workerId", state.workerId);
            view.put("serverName", state.serverName);
            view.put("label", status == null ? state.workerId : status.label);
            view.put("machine", status == null ? "" : status.machine);
            view.put("platform", status == null ? "" : status.platform);
            view.put("fresh", state.isFresh(now, config.staleAfterMs));
            view.put("lastError", state.lastError());
            view.put("lastPollAgeMs", Math.max(0, now - state.receivedAtMs()));
            view.put("capacity", status == null ? 0 : status.capacity);
            view.put("activeSessions", activeHere);
            view.put("paperSessions", status == null ? 0 : status.activeSessions);
            view.put("pendingReservations", pendingHere);
            view.put("usedSlots", activeHere + pendingHere);
            view.put("msptMedian", status == null ? 0 : round(status.msptMedian));
            view.put("msptP95", status == null ? 0 : round(status.msptP95));
            view.put("msptMean", status == null ? 0 : round(status.msptMean));
            view.put("tps", status == null ? 0 : round(status.tps));
            view.put("windowTicks", status == null ? 0 : status.windowTicks);
            view.put("arenaLoaded", status != null && status.arenaLoaded);
            view.put("arenaChunksLoaded", status == null ? 0 : status.arenaChunksLoaded);
            view.put("loadActive", status != null && status.loadActive);
            view.put("loadEntityCount", status == null ? 0 : status.loadEntityCount);
            view.put("loadRemainingMs", status == null ? 0 : status.loadRemainingMs);
            view.put("availableProcessors", status == null ? 0 : status.availableProcessors);
            view.put("maxMemoryMb", status == null ? 0 : status.maxMemoryMb);
            view.put("os", status == null ? "" : status.os);
            view.put("arch", status == null ? "" : status.arch);
            view.put("mirrorEnabled", status != null && status.mirrorEnabled);
            view.put("mirrorReady", status != null && status.mirrorReady);
            view.put("mirrorDecisionCount", status == null ? 0 : status.mirrorDecisionCount);
            view.put("mirrorLatestSeq", status == null ? 0 : status.mirrorLatestSeq);
            view.put("mirrorDbSizeBytes", status == null ? 0 : status.mirrorDbSizeBytes);
            double util = (status == null || status.capacity <= 0) ? 1.0
                    : (double) (activeHere + pendingHere) / status.capacity;
            double msptTerm = status == null ? 1.0
                    : Math.min(2.0, Math.max(0, status.msptMedian / config.scheduler.maxMspt));
            view.put("pressure", round(config.scheduler.utilizationWeight * util
                    + config.scheduler.msptWeight * msptTerm));
            workerViews.add(view);
        }
        root.put("workers", workerViews);

        List<Map<String, Object>> sessionViews = new ArrayList<>();
        for (SessionRecord record : coordinator.sessionSnapshot()) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("sessionId", record.sessionId);
            view.put("player", record.playerName);
            view.put("workerId", record.workerId);
            view.put("serverName", record.serverName);
            view.put("state", record.state.name());
            view.put("mode", record.mode.id());
            view.put("attempt", record.attempt);
            view.put("ageMs", Math.max(0, now - record.createdAtMs));
            view.put("connectedAgeMs", record.connectedAtMs == 0 ? null : Math.max(0, now - record.connectedAtMs));
            sessionViews.add(view);
        }
        root.put("sessions", sessionViews);

        List<Map<String, Object>> reservationViews = new ArrayList<>();
        for (ReservationManager.Reservation reservation : coordinator.reservations()) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("sessionId", reservation.sessionId);
            view.put("workerId", reservation.workerId);
            view.put("expiresInMs", Math.max(0, reservation.expiresAtMs - now));
            reservationViews.add(view);
        }
        root.put("reservations", reservationViews);

        List<PlacementDecision> recent = decisionLog.recent(1);
        root.put("lastDecision", recent.isEmpty() ? null : recent.get(0));
        root.put("decisionCount", decisionLog.recent(Integer.MAX_VALUE).size());
        return root;
    }

    private void serveDashboard(HttpExchange exchange) throws IOException {
        if (!config.dashboard) {
            sendJson(exchange, 404, Map.of("error", "dashboard disabled"));
            return;
        }
        try (InputStream in = ProxyAdminServer.class.getResourceAsStream("/dashboard.html")) {
            if (in == null) {
                sendText(exchange, 500, "text/plain; charset=utf-8", "dashboard.html missing from jar");
                return;
            }
            byte[] bytes = in.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }

    private boolean requireAuth(HttpExchange exchange) throws IOException {
        if (config.adminToken().isBlank()) {
            sendJson(exchange, 503, Map.of("error", "admin token is not configured; set CHUNKSHIFT_ADMIN_TOKEN"));
            return false;
        }
        if (!authorized(exchange)) {
            sendJson(exchange, 401, Map.of("error", "invalid admin token"));
            return false;
        }
        return true;
    }

    private boolean authorized(HttpExchange exchange) {
        String expected = config.adminToken();
        if (expected == null || expected.isBlank()) {
            return false;
        }
        String provided = exchange.getRequestHeaders().getFirst("X-Admin-Token");
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if ((provided == null || provided.isBlank()) && auth != null && auth.startsWith("Bearer ")) {
            provided = auth.substring("Bearer ".length());
        }
        return expected.equals(provided);
    }

    private JsonObject body(HttpExchange exchange) throws IOException {
        String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (raw.isBlank()) {
            return new JsonObject();
        }
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    private int queryInt(HttpExchange exchange, String key, int fallback) {
        String query = exchange.getRequestURI().getQuery();
        if (query == null) {
            return fallback;
        }
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && pair[0].equals(key)) {
                try {
                    return Math.max(1, Math.min(500, Integer.parseInt(pair[1])));
                } catch (NumberFormatException ignored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private void addCors(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, X-Admin-Token, Authorization");
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        sendText(exchange, status, "application/json; charset=utf-8", gson.toJson(body));
    }

    private void sendText(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }
}
