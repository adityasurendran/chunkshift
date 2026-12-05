package dev.chunkshift.terraria;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.chunkshift.core.WorkerStatus;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Terraria placement adapter.
 *
 * Polls each TShock worker's ChunkShift /status endpoint (token protected),
 * applies the shared load-aware selection rules, and exposes:
 *   GET  /health   -> liveness
 *   GET  /workers  -> last polled status, freshness, score
 *   POST /place    -> choose a worker for a new session
 *
 * It does not proxy Terraria packets. Routing a chosen client is Dimensions'
 * job; this adapter is the scheduler/telemetry bridge that ChunkShift adds on
 * top of it.
 */
public final class TerrariaAdapterMain {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Map<String, WorkerEndpoint> endpoints = new LinkedHashMap<>();
    private final Map<String, Polled> polled = new ConcurrentHashMap<>();
    private final PlacementEngine engine = new PlacementEngine();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private final long staleMs;
    private final String token;

    private record WorkerEndpoint(String workerId, String url) {
    }

    private record Polled(WorkerStatus status, long fetchedAtEpochMs, String error) {
    }

    private TerrariaAdapterMain(List<WorkerEndpoint> workers, String token, long staleMs) {
        this.token = token;
        this.staleMs = staleMs;
        for (WorkerEndpoint worker : workers) {
            endpoints.put(worker.workerId(), worker);
        }
    }

    public static void main(String[] args) throws Exception {
        String spec = envOr("CHUNKSHIFT_TERRARIA_WORKERS",
                "terraria-a=http://127.0.0.1:7781,terraria-b=http://127.0.0.1:7782");
        List<WorkerEndpoint> workers = parseWorkers(spec);
        String token = resolveToken();
        long staleMs = Long.parseLong(envOr("CHUNKSHIFT_STALE_MS", "6000"));
        int port = Integer.parseInt(envOr("CHUNKSHIFT_TERRARIA_ADAPTER_PORT", "7790"));

        TerrariaAdapterMain adapter = new TerrariaAdapterMain(workers, token, staleMs);
        ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "terraria-poll");
            t.setDaemon(true);
            return t;
        });
        poller.scheduleWithFixedDelay(adapter::pollAll, 0, 1, TimeUnit.SECONDS);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/health", adapter::handleHealth);
        server.createContext("/workers", adapter::handleWorkers);
        server.createContext("/place", adapter::handlePlace);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "terraria-adapter-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        System.out.printf("[terraria-adapter] listening on :%d; workers=%s; token=%s%n",
                port, workers, token.isBlank() ? "off" : "set");
    }

    private void pollAll() {
        long now = System.currentTimeMillis();
        for (WorkerEndpoint worker : endpoints.values()) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder()
                        .uri(URI.create(worker.url() + "/status"))
                        .timeout(Duration.ofSeconds(3))
                        .GET();
                if (!token.isBlank()) {
                    builder.header("X-ChunkShift-Token", token);
                }
                HttpResponse<String> response = http.send(builder.build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    polled.put(worker.workerId(), new Polled(null, now,
                            "HTTP " + response.statusCode()));
                    continue;
                }
                WorkerStatus status = GSON.fromJson(response.body(), WorkerStatus.class);
                polled.put(worker.workerId(), new Polled(status, now, null));
            } catch (Exception e) {
                polled.put(worker.workerId(), new Polled(null, now, e.toString()));
            }
        }
    }

    private List<WorkerSample> samples() {
        long now = System.currentTimeMillis();
        List<WorkerSample> samples = new ArrayList<>();
        for (WorkerEndpoint worker : endpoints.values()) {
            Polled p = polled.get(worker.workerId());
            if (p == null || p.status() == null) {
                samples.add(new WorkerSample(worker.workerId(), worker.url(), false, false,
                        0, 0, 0, 0, 0, 0, p == null ? now : now - p.fetchedAtEpochMs()));
                continue;
            }
            WorkerStatus s = p.status();
            long age = Math.max(now - p.fetchedAtEpochMs(), now - s.reportedAtEpochMs);
            boolean fresh = age <= staleMs;
            samples.add(new WorkerSample(worker.workerId(), worker.url(), fresh,
                    s.arenaLoaded, s.capacity, s.activeSessions,
                    s.msptMedian, s.msptP95, s.loadEntityCount,
                    s.reportedAtEpochMs, age));
        }
        return samples;
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("ok", true);
        body.addProperty("workers", endpoints.size());
        send(exchange, 200, body);
    }

    private void handleWorkers(HttpExchange exchange) throws IOException {
        List<WorkerSample> samples = samples();
        JsonObject root = new JsonObject();
        root.addProperty("count", samples.size());
        JsonArray array = new JsonArray();
        for (WorkerSample sample : samples) {
            JsonObject o = new JsonObject();
            o.addProperty("workerId", sample.workerId());
            o.addProperty("url", sample.url());
            o.addProperty("fresh", sample.fresh());
            o.addProperty("arenaLoaded", sample.arenaLoaded());
            o.addProperty("capacity", sample.capacity());
            o.addProperty("activeSessions", sample.activeSessions());
            o.addProperty("msptMedian", sample.msptMedian());
            o.addProperty("msptP95", sample.msptP95());
            o.addProperty("loadEntityCount", sample.loadEntityCount());
            o.addProperty("score", round(sample.score()));
            o.addProperty("eligible", sample.eligible());
            o.addProperty("ageMs", sample.ageMs());
            array.add(o);
        }
        root.add("workers", array);
        send(exchange, 200, root);
    }

    private void handlePlace(HttpExchange exchange) throws IOException {
        Optional<PlacementEngine.Decision> decision = engine.select(samples());
        JsonObject root = new JsonObject();
        if (decision.isEmpty()) {
            root.addProperty("ok", false);
            root.addProperty("reason", "no eligible Terraria worker");
            send(exchange, 503, root);
            return;
        }
        PlacementEngine.Decision d = decision.get();
        root.addProperty("ok", true);
        root.addProperty("workerId", d.workerId());
        root.addProperty("url", d.url());
        root.addProperty("reason", d.reason());
        JsonArray ranked = new JsonArray();
        for (PlacementEngine.Ranked r : d.ranked()) {
            JsonObject o = new JsonObject();
            o.addProperty("workerId", r.workerId());
            o.addProperty("score", round(r.score()));
            o.addProperty("eligible", r.eligible());
            o.addProperty("why", r.why());
            ranked.add(o);
        }
        root.add("ranked", ranked);
        send(exchange, 200, root);
    }

    private void send(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private static List<WorkerEndpoint> parseWorkers(String spec) {
        List<WorkerEndpoint> workers = new ArrayList<>();
        for (String part : spec.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq < 0) {
                throw new IllegalArgumentException(
                        "worker must be id=url, got: " + trimmed);
            }
            workers.add(new WorkerEndpoint(trimmed.substring(0, eq).trim(),
                    trimmed.substring(eq + 1).trim()));
        }
        if (workers.isEmpty()) {
            throw new IllegalArgumentException("no Terraria workers configured");
        }
        return workers;
    }

    private static String resolveToken() throws IOException {
        String token = System.getenv("CHUNKSHIFT_WORKER_TOKEN");
        if (token != null && !token.isBlank()) {
            return token.trim();
        }
        String file = System.getenv("CHUNKSHIFT_WORKER_TOKEN_FILE");
        if (file != null && !file.isBlank()) {
            Path path = Path.of(file);
            if (Files.exists(path)) {
                return Files.readString(path, StandardCharsets.UTF_8).trim();
            }
        }
        return "";
    }

    private static String envOr(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
