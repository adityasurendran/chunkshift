package dev.chunkshift.worker;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlayerCheckpoint;
import dev.chunkshift.core.WorkerStatus;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Small embedded operator API for the proxy poller and local testing.
 *
 * Endpoints:
 *   GET  /health       -> {"ok":true} (no token)
 *   GET  /status       -> WorkerStatus JSON
 *   POST /admin/load   -> {"mobs":N,"seconds":S}; 202 when scheduled, 409 when busy
 *   POST /admin/reset  -> {"ok":true}; arena cleanup/rebuild is scheduled on the main thread
 *
 * All endpoints except /health require X-ChunkShift-Token when the configured
 * token is non-empty. CORS is open because the endpoints are intended for the
 * trusted LAN / private overlay.
 */
final class WorkerHttpServer {
    // Admin payloads are small, but a full decision-row mirror batch can be
    // tens of KB (each row includes every worker's eligibility snapshot).
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;

    private final Plugin plugin;
    private final WorkerConfig config;
    private final TelemetryService telemetry;
    private final LoadController load;
    private final StateMirror mirror;
    private final CheckpointController checkpoints;
    private final Gson gson = new Gson();

    private HttpServer server;
    private ExecutorService executor;

    WorkerHttpServer(Plugin plugin, WorkerConfig config, TelemetryService telemetry, LoadController load,
                     StateMirror mirror, CheckpointController checkpoints) {
        this.plugin = plugin;
        this.config = config;
        this.telemetry = telemetry;
        this.load = load;
        this.mirror = mirror;
        this.checkpoints = checkpoints;
    }

    void start() throws IOException {
        InetSocketAddress address = config.httpBind == null || config.httpBind.isBlank()
                ? new InetSocketAddress(config.httpPort)
                : new InetSocketAddress(config.httpBind, config.httpPort);
        server = HttpServer.create(address, 0);
        executor = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "ChunkShift-worker-http");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", this::route);
        server.start();
        plugin.getLogger().info("Worker HTTP listening on " + config.httpBind + ":"
                + server.getAddress().getPort()
                + " (token " + (config.httpToken.isBlank() ? "NOT SET — dev mode" : "configured") + ")");
    }

    private void route(HttpExchange exchange) {
        try {
            addCors(exchange);
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            String path = exchange.getRequestURI().getPath();
            switch (path) {
                case "/health" -> handleHealth(exchange);
                case "/status" -> handleStatus(exchange);
                case "/admin/load" -> handleLoad(exchange);
                case "/admin/reset" -> handleReset(exchange);
                case "/mirror/summary" -> handleMirrorSummary(exchange);
                case "/mirror/decisions" -> handleMirrorDecisions(exchange);
                case "/admin/checkpoint" -> handleCheckpoint(exchange);
                default -> sendJson(exchange, 404, error("not found: " + path));
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Worker HTTP request failed: "
                    + exchange.getRequestMethod() + " " + exchange.getRequestURI(), e);
            try {
                sendJson(exchange, 500, error("internal error"));
            } catch (IOException ignored) {
                // Client may already have gone away.
            }
        } finally {
            exchange.close();
        }
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("ok", true);
        sendJson(exchange, 200, body);
    }

    private void handleStatus(HttpExchange exchange) throws IOException {
        if (!requireToken(exchange)) {
            return;
        }
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        WorkerStatus status = telemetry.latest();
        if (status == null) {
            sendJson(exchange, 503, error("telemetry is not ready yet"));
            return;
        }
        sendJson(exchange, 200, gson.toJsonTree(status));
    }

    private void handleLoad(HttpExchange exchange) throws IOException {
        if (!requireToken(exchange)) {
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }

        int mobs = config.loadDefaultMobs;
        int seconds = config.loadDefaultSeconds;
        try {
            JsonObject body = readObject(exchange);
            if (body.has("mobs")) {
                mobs = integerField(body.get("mobs"), "mobs");
            }
            if (body.has("seconds")) {
                seconds = integerField(body.get("seconds"), "seconds");
            }
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, error(e.getMessage()));
            return;
        }

        LoadController.RequestResult result = load.requestLoad(mobs, seconds);
        if (result.accepted()) {
            JsonObject body = new JsonObject();
            body.addProperty("scheduled", true);
            body.addProperty("mobs", mobs);
            body.addProperty("seconds", seconds);
            body.addProperty("message", result.message());
            body.addProperty("acceptedAtEpochMs", System.currentTimeMillis());
            sendJson(exchange, 202, body);
            return;
        }

        JsonObject body = error(result.message());
        body.addProperty("scheduled", false);
        body.addProperty("busy", result.busy());
        body.addProperty("loadActive", load.isActive());
        sendJson(exchange, result.busy() ? 409 : 400, body);
    }

    private void handleReset(HttpExchange exchange) throws IOException {
        if (!requireToken(exchange)) {
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        if (!load.requestReset()) {
            sendJson(exchange, 503, error("worker is shutting down"));
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("ok", true);
        body.addProperty("scheduled", true);
        body.addProperty("message", "arena reset scheduled on the main thread");
        sendJson(exchange, 202, body);
    }

    private void handleCheckpoint(HttpExchange exchange) throws IOException {
        if (!requireToken(exchange)) {
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        JsonObject body = readObject(exchange);
        String action = body.has("action") ? body.get("action").getAsString() : "status";
        try {
            switch (action) {
                case "capture" -> {
                    String playerName = body.has("player") ? body.get("player").getAsString() : "";
                    String sessionId = body.has("sessionId") ? body.get("sessionId").getAsString() : "unknown";
                    CompletableFuture<PlayerCheckpoint> future = new CompletableFuture<>();
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        Player player = Bukkit.getPlayerExact(playerName);
                        if (player == null) {
                            future.completeExceptionally(new IllegalStateException("player not online: " + playerName));
                            return;
                        }
                        try {
                            future.complete(checkpoints.capture(player, sessionId));
                        } catch (RuntimeException e) {
                            future.completeExceptionally(e);
                        }
                    });
                    PlayerCheckpoint checkpoint = future.get(5, TimeUnit.SECONDS);
                    JsonObject response = new JsonObject();
                    response.addProperty("ok", true);
                    response.add("checkpoint", gson.toJsonTree(checkpoint));
                    sendJson(exchange, 200, response);
                }
                case "stage" -> {
                    JsonElement element = body.get("checkpoint");
                    if (element == null || !element.isJsonObject()) {
                        sendJson(exchange, 400, error("checkpoint object required"));
                        return;
                    }
                    PlayerCheckpoint checkpoint = gson.fromJson(element, PlayerCheckpoint.class);
                    CompletableFuture<Boolean> future = new CompletableFuture<>();
                    Bukkit.getScheduler().runTask(plugin, () -> future.complete(checkpoints.stage(checkpoint)));
                    boolean staged = future.get(5, TimeUnit.SECONDS);
                    JsonObject response = new JsonObject();
                    response.addProperty("ok", staged);
                    response.addProperty("staged", staged);
                    response.addProperty("checkpointId", checkpoint == null ? null : checkpoint.checkpointId);
                    response.addProperty("player", checkpoint == null ? null : checkpoint.playerName);
                    sendJson(exchange, staged ? 200 : 400, response);
                }
                case "clear" -> {
                    String raw = body.has("playerUuid") ? body.get("playerUuid").getAsString() : "";
                    UUID uuid;
                    try {
                        uuid = UUID.fromString(raw);
                    } catch (IllegalArgumentException e) {
                        sendJson(exchange, 400, error("valid playerUuid required"));
                        return;
                    }
                    CompletableFuture<Boolean> future = new CompletableFuture<>();
                    Bukkit.getScheduler().runTask(plugin, () -> future.complete(checkpoints.clear(uuid)));
                    boolean cleared = future.get(5, TimeUnit.SECONDS);
                    JsonObject response = new JsonObject();
                    response.addProperty("ok", cleared);
                    response.addProperty("cleared", cleared);
                    sendJson(exchange, 200, response);
                }
                default -> {
                    JsonObject response = new JsonObject();
                    response.addProperty("ok", true);
                    response.addProperty("pendingCheckpoints", checkpoints.pendingCount());
                    sendJson(exchange, 200, response);
                }
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Checkpoint request failed", e);
            sendJson(exchange, 409, error(e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    private void handleMirrorSummary(HttpExchange exchange) throws IOException {
        if (!requireToken(exchange)) {
            return;
        }
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        StateMirror.Summary summary = mirror.summary();
        JsonObject body = new JsonObject();
        body.addProperty("enabled", summary.enabled());
        body.addProperty("ready", summary.ready());
        body.addProperty("decisionCount", summary.decisionCount());
        body.addProperty("latestSeq", summary.latestSeq());
        body.addProperty("dbPath", summary.dbPath());
        body.addProperty("dbSizeBytes", summary.dbSizeBytes());
        sendJson(exchange, 200, body);
    }

    private void handleMirrorDecisions(HttpExchange exchange) throws IOException {
        if (!requireToken(exchange)) {
            return;
        }
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            long after = queryLong(exchange, "after", 0);
            int limit = (int) queryLong(exchange, "limit", 500);
            JsonArray rows = new JsonArray();
            for (PlacementDecision decision : mirror.fetchAfter(after, limit)) {
                rows.add(gson.toJsonTree(decision));
            }
            JsonObject body = new JsonObject();
            body.add("decisions", rows);
            body.addProperty("count", rows.size());
            sendJson(exchange, 200, body);
            return;
        }
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, error("GET or POST required"));
            return;
        }
        JsonObject body = readObject(exchange);
        JsonElement element = body.get("decisions");
        if (element == null || !element.isJsonArray()) {
            sendJson(exchange, 400, error("body must contain a decisions array"));
            return;
        }
        List<PlacementDecision> decisions = new ArrayList<>();
        for (JsonElement row : element.getAsJsonArray()) {
            if (row != null && row.isJsonObject()) {
                PlacementDecision decision = gson.fromJson(row, PlacementDecision.class);
                if (decision != null) {
                    decisions.add(decision);
                }
            }
        }
        int inserted = mirror.insert(decisions);
        StateMirror.Summary summary = mirror.summary();
        JsonObject response = new JsonObject();
        response.addProperty("inserted", inserted);
        response.addProperty("decisionCount", summary.decisionCount());
        response.addProperty("latestSeq", summary.latestSeq());
        sendJson(exchange, 200, response);
    }

    private long queryLong(HttpExchange exchange, String key, long fallback) {
        String query = exchange.getRequestURI().getQuery();
        if (query == null) {
            return fallback;
        }
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && pair[0].equals(key)) {
                try {
                    return Long.parseLong(pair[1]);
                } catch (NumberFormatException ignored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private boolean requireToken(HttpExchange exchange) throws IOException {
        if (authorized(exchange)) {
            return true;
        }
        sendJson(exchange, 401, error("missing or invalid X-ChunkShift-Token"));
        return false;
    }

    private boolean authorized(HttpExchange exchange) {
        if (config.httpToken == null || config.httpToken.isBlank()) {
            return true;
        }
        String provided = exchange.getRequestHeaders().getFirst("X-ChunkShift-Token");
        if (provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                config.httpToken.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private boolean requireMethod(HttpExchange exchange, String method) throws IOException {
        if (method.equalsIgnoreCase(exchange.getRequestMethod())) {
            return true;
        }
        sendJson(exchange, 405, error(method + " required"));
        return false;
    }

    private JsonObject readObject(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        if (bytes.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("request body is too large");
        }
        if (bytes.length == 0) {
            return new JsonObject();
        }
        try {
            JsonElement element = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!element.isJsonObject()) {
                throw new IllegalArgumentException("request body must be a JSON object");
            }
            return element.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid JSON: " + e.getMessage(), e);
        }
    }

    private static int integerField(JsonElement element, String name) {
        if (element == null || element.isJsonNull()
                || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
        try {
            double value = element.getAsDouble();
            if (!Double.isFinite(value) || value != Math.rint(value)) {
                throw new IllegalArgumentException(name + " must be an integer");
            }
            return (int) value;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(name + " must be an integer", e);
        }
    }

    private void addCors(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, X-ChunkShift-Token");
        exchange.getResponseHeaders().set("Access-Control-Max-Age", "86400");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
    }

    private void sendJson(HttpExchange exchange, int statusCode, JsonElement body) throws IOException {
        byte[] bytes = gson.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static JsonObject error(String message) {
        JsonObject body = new JsonObject();
        body.addProperty("error", message == null ? "unknown error" : message);
        return body;
    }

    void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }
}
