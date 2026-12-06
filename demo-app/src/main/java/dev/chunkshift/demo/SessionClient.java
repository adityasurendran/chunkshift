package dev.chunkshift.demo;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Polls a hosting Aether app's {@code /cluster} endpoint once a second. */
public final class SessionClient implements AutoCloseable {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final String url;
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "aether-session-client");
        t.setDaemon(true);
        return t;
    });

    private volatile String latest = "";
    private volatile String error = "connecting…";

    public SessionClient(String host, int port) {
        this.url = "http://" + host + ":" + port + "/cluster";
        exec.scheduleWithFixedDelay(this::pollOnce, 0, 1, TimeUnit.SECONDS);
    }

    public void pollOnce() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                latest = response.body();
                error = null;
            } else {
                error = "HTTP " + response.statusCode();
            }
        } catch (Exception e) {
            error = "not reachable (" + e.getClass().getSimpleName() + ")";
        }
    }

    public String latest() {
        return latest;
    }

    public String error() {
        return error;
    }

    @Override
    public void close() {
        exec.shutdownNow();
    }
}
