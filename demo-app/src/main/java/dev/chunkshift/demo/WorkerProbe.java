package dev.chunkshift.demo;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;

/**
 * Real HTTP probe + key helpers for the "link device" flow.
 *
 * <p>In the actual ChunkShift project the Velocity proxy polls every worker's
 * {@code /status} endpoint once a second with the shared worker token
 * ({@code X-ChunkShift-Token}). This mirrors that contract so the demo can
 * genuinely test whether a real worker answers at a given address/key.
 */
public final class WorkerProbe {

    public record Result(boolean ok, String message) {
    }

    private static final SecureRandom RNG = new SecureRandom();

    private WorkerProbe() {
    }

    public static Result probe(String host, int port, String token, Duration timeout) {
        if (host == null || host.isBlank()) {
            return new Result(false, "Enter a host or IP address.");
        }
        if (port < 1 || port > 65535) {
            return new Result(false, "Status port must be 1–65535.");
        }
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(timeout).build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + host + ":" + port + "/status"))
                    .timeout(timeout)
                    .header("X-ChunkShift-Token", token == null ? "" : token)
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            int code = response.statusCode();
            if (code == 200) {
                String body = response.body() == null ? "" : response.body();
                boolean looksLikeWorker = body.contains("workerId") || body.contains("msptMedian");
                return new Result(true, "Reachable — HTTP 200"
                        + (looksLikeWorker ? " · a ChunkShift worker answered" : ""));
            }
            if (code == 401 || code == 403) {
                return new Result(false, "Reached the device but the access key was rejected (HTTP " + code + ").");
            }
            return new Result(false, "Reached the device but it returned HTTP " + code + ".");
        } catch (Exception ex) {
            return new Result(false, "No ChunkShift worker at http://" + host + ":" + port
                    + " (" + ex.getClass().getSimpleName() + ").");
        }
    }

    /** Short, stable SHA-256 fingerprint of an access key (never store the raw key). */
    public static String fingerprint(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest((token == null ? "" : token).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "unknown";
        }
    }

    public static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        RNG.nextBytes(buffer);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte b : buffer) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
