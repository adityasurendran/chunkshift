package dev.chunkshift.worker;

import org.bukkit.GameMode;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable worker configuration loaded from plugins/ChunkShiftWorker/config.yml.
 * The bundled resource is copied on first run so teammates never start from an
 * empty file. Secrets support ${ENV_NAME} and env:ENV_NAME with the dedicated
 * CHUNKSHIFT_WORKER_TOKEN variable taking priority over the file value.
 */
final class WorkerConfig {
    final String workerId;
    final String label;
    final String machine;
    final String serverName;
    final String platform;
    final int capacity;

    final String httpBind;
    final int httpPort;
    final String httpToken;

    final int windowTicks;

    final String arenaWorld;
    final int arenaCenterX;
    final int arenaCenterY;
    final int arenaCenterZ;
    final GameMode arenaGameMode;

    final int loadMaxMobs;
    final int loadDefaultMobs;
    final int loadDefaultSeconds;

    final boolean mirrorEnabled;
    final String mirrorPath;

    private WorkerConfig(String workerId, String label, String machine, String serverName, String platform,
                         int capacity, String httpBind, int httpPort, String httpToken, int windowTicks,
                         String arenaWorld, int arenaCenterX, int arenaCenterY, int arenaCenterZ,
                         GameMode arenaGameMode, int loadMaxMobs, int loadDefaultMobs, int loadDefaultSeconds,
                         boolean mirrorEnabled, String mirrorPath) {
        this.workerId = workerId;
        this.label = label;
        this.machine = machine;
        this.serverName = serverName;
        this.platform = platform;
        this.capacity = capacity;
        this.httpBind = httpBind;
        this.httpPort = httpPort;
        this.httpToken = httpToken;
        this.windowTicks = windowTicks;
        this.arenaWorld = arenaWorld;
        this.arenaCenterX = arenaCenterX;
        this.arenaCenterY = arenaCenterY;
        this.arenaCenterZ = arenaCenterZ;
        this.arenaGameMode = arenaGameMode;
        this.loadMaxMobs = loadMaxMobs;
        this.loadDefaultMobs = loadDefaultMobs;
        this.loadDefaultSeconds = loadDefaultSeconds;
        this.mirrorEnabled = mirrorEnabled;
        this.mirrorPath = mirrorPath;
    }

    static WorkerConfig load(Path dataDirectory) throws IOException {
        Files.createDirectories(dataDirectory);
        Path file = dataDirectory.resolve("config.yml");
        if (Files.notExists(file)) {
            try (InputStream in = WorkerConfig.class.getClassLoader().getResourceAsStream("config.yml")) {
                if (in == null) {
                    throw new IOException("bundled config.yml is missing");
                }
                Files.writeString(file, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }

        Map<String, Object> root;
        try {
            Object parsed = new Yaml().load(Files.readString(file));
            if (!(parsed instanceof Map<?, ?> raw)) {
                throw new IOException("config.yml must be a YAML mapping");
            }
            root = normalize(raw);
        } catch (RuntimeException e) {
            throw new IOException("could not parse " + file + ": " + e.getMessage(), e);
        }

        Map<String, Object> http = map(root.get("http"));
        Map<String, Object> telemetry = map(root.get("telemetry"));
        Map<String, Object> arena = map(root.get("arena"));
        Map<String, Object> load = map(root.get("load"));
        Map<String, Object> mirror = map(root.get("mirror"));

        int loadMaxMobs = Math.max(1, integer(load, "maxMobs", 5000));
        int loadDefaultMobs = Math.min(loadMaxMobs, Math.max(1, integer(load, "defaultMobs", 600)));
        int loadDefaultSeconds = Math.min(3600, Math.max(1, integer(load, "defaultSeconds", 60)));

        String httpToken = resolveEnv(string(http, "token", "${CHUNKSHIFT_WORKER_TOKEN}"));
        String envToken = System.getenv("CHUNKSHIFT_WORKER_TOKEN");
        if (envToken != null && !envToken.isBlank()) {
            httpToken = envToken.trim();
        }

        return new WorkerConfig(
                resolveEnv(string(root, "workerId", "worker-a")),
                resolveEnv(string(root, "label", "Laptop A")),
                resolveEnv(string(root, "machine", "laptop")),
                resolveEnv(string(root, "serverName", "worker-a")),
                resolveEnv(string(root, "platform", "minecraft-paper")),
                Math.max(1, integer(root, "capacity", 4)),
                resolveEnv(string(http, "bind", "0.0.0.0")),
                clamp(integer(http, "port", 8081), 1, 65535),
                httpToken,
                Math.max(20, integer(telemetry, "windowTicks", 100)),
                resolveEnv(string(arena, "world", "chunkshift_arena")),
                integer(arena, "centerX", 0),
                integer(arena, "centerY", 70),
                integer(arena, "centerZ", 0),
                parseGameMode(string(arena, "gamemode", "survival")),
                loadMaxMobs,
                loadDefaultMobs,
                loadDefaultSeconds,
                bool(mirror, "enabled", true),
                resolveEnv(string(mirror, "path", "chunkshift-state.db")));
    }

    private static GameMode parseGameMode(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "ADVENTURE" -> GameMode.ADVENTURE;
            case "SURVIVAL", "" -> GameMode.SURVIVAL;
            default -> GameMode.SURVIVAL;
        };
    }

    /** Resolves a whole-value environment reference; plain values pass through. */
    static String resolveEnv(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("${") && trimmed.endsWith("}")) {
            String env = System.getenv(trimmed.substring(2, trimmed.length() - 1));
            return env == null ? "" : env.trim();
        }
        if (trimmed.startsWith("env:")) {
            String env = System.getenv(trimmed.substring(4));
            return env == null ? "" : env.trim();
        }
        return trimmed;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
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

    private static Map<String, Object> normalize(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private static String string(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private static int integer(Map<String, Object> map, String key, int fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    String describe() {
        return "workerId=" + workerId
                + " serverName=" + serverName
                + " platform=" + platform
                + " capacity=" + capacity
                + " http=" + httpBind + ":" + httpPort
                + " arena=" + arenaWorld + " (" + arenaCenterX + "," + arenaCenterY + "," + arenaCenterZ + ")"
                + " mirror=" + (mirrorEnabled ? mirrorPath : "disabled")
                + " token=" + (httpToken.isBlank() ? "<unset>" : "<set>");
    }
}
