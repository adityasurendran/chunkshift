package dev.chunkshift.proxy;

import dev.chunkshift.core.PlacementMode;
import dev.chunkshift.core.SchedulerConfig;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class ProxyConfig {
    static final class WorkerConfig {
        final String id;
        final String serverName;
        final String adminUrl;
        final String token;

        WorkerConfig(String id, String serverName, String adminUrl, String token) {
            this.id = id;
            this.serverName = serverName;
            this.adminUrl = adminUrl.endsWith("/") ? adminUrl.substring(0, adminUrl.length() - 1) : adminUrl;
            this.token = token;
        }
    }

    volatile PlacementMode mode = PlacementMode.ADAPTIVE;
    long pollIntervalMs = 1000;
    long staleAfterMs = 4000;
    long httpTimeoutMs = 750;
    long reservationTtlMs = 10_000;
    long transferConfirmTimeoutMs = 12_000;
    boolean retryAlternativeOnFailedConnect = true;
    SchedulerConfig scheduler = SchedulerConfig.defaults();
    final List<WorkerConfig> workers = new ArrayList<>();
    String adminBind = "0.0.0.0";
    int adminPort = 8080;
    String adminToken = "";
    boolean dashboard = true;
    boolean publicStatus = true;
    String decisionLog = "decisions.jsonl";
    String exportDir = "exports";

    static ProxyConfig load(Path dataDirectory) throws IOException {
        Files.createDirectories(dataDirectory);
        Path file = dataDirectory.resolve("config.yml");
        if (Files.notExists(file)) {
            try (InputStream in = ProxyConfig.class.getClassLoader().getResourceAsStream("config.yml")) {
                if (in == null) {
                    throw new IOException("bundled config.yml is missing");
                }
                Files.writeString(file, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        Map<String, Object> root = new Yaml().load(Files.readString(file));
        ProxyConfig config = new ProxyConfig();
        if (root == null) {
            throw new IOException("empty config.yml");
        }

        String modeValue = str(root, "mode", "adaptive");
        config.mode = PlacementMode.parse(modeValue)
                .orElseThrow(() -> new IOException("mode must be adaptive, pinned-a, or pinned-b; got " + modeValue));
        config.pollIntervalMs = positiveLong(root, "pollIntervalMs", 1000);
        config.staleAfterMs = positiveLong(root, "staleAfterMs", 4000);
        config.httpTimeoutMs = positiveLong(root, "httpTimeoutMs", 750);
        config.reservationTtlMs = positiveLong(root, "reservationTtlMs", 15_000);
        config.transferConfirmTimeoutMs = positiveLong(root, "transferConfirmTimeoutMs", 12_000);
        if (config.reservationTtlMs <= config.transferConfirmTimeoutMs) {
            config.reservationTtlMs = config.transferConfirmTimeoutMs + 3_000;
        }
        config.retryAlternativeOnFailedConnect = bool(root, "retryAlternativeOnFailedConnect", true);

        config.scheduler.staleAfterMs = config.staleAfterMs;
        config.scheduler.minWindowTicks = (int) positiveLong(root, "minWindowTicks", 20);
        config.scheduler.maxMspt = positiveDouble(root, "maxMspt", 45.0);
        config.scheduler.utilizationWeight = nonNegativeDouble(root, "utilizationWeight", 0.65);
        config.scheduler.msptWeight = nonNegativeDouble(root, "msptWeight", 0.35);
        config.scheduler.pinnedAWorkerId = str(root, "pinnedAWorkerId", "worker-a");
        config.scheduler.pinnedBWorkerId = str(root, "pinnedBWorkerId", "worker-b");
        config.scheduler.validate();

        Map<String, Object> workerMap = map(root.get("workers"));
        String sharedWorkerToken = resolveSecret(str(root, "workerToken", "${CHUNKSHIFT_WORKER_TOKEN}"));
        for (Map.Entry<String, Object> entry : workerMap.entrySet()) {
            Map<String, Object> value = map(entry.getValue());
            String server = str(value, "server", entry.getKey());
            String adminUrl = str(value, "adminUrl", "http://127.0.0.1:8081");
            String token = resolveSecret(str(value, "token", sharedWorkerToken));
            config.workers.add(new WorkerConfig(entry.getKey(), server, adminUrl, token));
        }
        if (config.workers.isEmpty()) {
            throw new IOException("config.yml must define at least one worker");
        }
        if (!config.scheduler.pinnedAWorkerId.isBlank()
                && config.workers.stream().noneMatch(w -> w.id.equals(config.scheduler.pinnedAWorkerId))) {
            // Keep the default; the error will be clear if pinned-a is selected.
        }

        Map<String, Object> admin = map(root.get("admin"));
        config.adminBind = str(admin, "bind", "0.0.0.0");
        config.adminPort = (int) positiveLong(admin, "port", 8080);
        config.adminToken = resolveSecret(str(admin, "token", "${CHUNKSHIFT_ADMIN_TOKEN}"));
        config.dashboard = bool(admin, "dashboard", true);
        config.publicStatus = bool(admin, "publicStatus", true);
        config.decisionLog = str(root, "decisionLog", "decisions.jsonl");
        config.exportDir = str(root, "exportDir", "exports");
        return config;
    }

    String adminToken() {
        String env = System.getenv("CHUNKSHIFT_ADMIN_TOKEN");
        return env != null && !env.isBlank() ? env : adminToken;
    }

    Duration httpTimeout() {
        return Duration.ofMillis(httpTimeoutMs);
    }

    private static String resolveSecret(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("${") && trimmed.endsWith("}")) {
            String envName = trimmed.substring(2, trimmed.length() - 1);
            String env = System.getenv(envName);
            return env == null ? "" : env.trim();
        }
        if (trimmed.startsWith("env:")) {
            String env = System.getenv(trimmed.substring(4));
            return env == null ? "" : env.trim();
        }
        return trimmed;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> raw) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        return Map.of();
    }

    private static String str(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private static boolean bool(Map<String, Object> map, String key, boolean fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private static long positiveLong(Map<String, Object> map, String key, long fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        long parsed;
        try {
            parsed = Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
        return parsed > 0 ? parsed : fallback;
    }

    private static double positiveDouble(Map<String, Object> map, String key, double fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        try {
            double parsed = Double.parseDouble(String.valueOf(value));
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double nonNegativeDouble(Map<String, Object> map, String key, double fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        try {
            double parsed = Double.parseDouble(String.valueOf(value));
            return Math.max(0, parsed);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    void setMode(PlacementMode newMode) {
        this.mode = newMode;
    }

    String describe() {
        StringBuilder sb = new StringBuilder();
        for (WorkerConfig worker : workers) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(worker.id).append("->").append(worker.adminUrl);
        }
        return "mode=" + mode.id() + " workers=[" + sb + "] admin=" + adminBind + ":" + adminPort;
    }

    @Override
    public String toString() {
        return describe();
    }
}
