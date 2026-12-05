package dev.chunkshift.worker;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import dev.chunkshift.core.RollingTickWindow;
import dev.chunkshift.core.WorkerStatus;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

/**
 * Collects main-thread tick telemetry and publishes an immutable-by-convention
 * WorkerStatus snapshot. HTTP threads only ever read the volatile snapshot;
 * they never touch Bukkit world state.
 */
final class TelemetryService {
    private static final int PUBLISH_EVERY_TICKS = 5;
    private static final int ARENA_REFRESH_EVERY_TICKS = 20;

    private final Plugin plugin;
    private final WorkerConfig config;
    private final ArenaManager arena;
    private final LoadController load;
    private final StateMirror mirror;
    private final RollingTickWindow window;
    private final long startedAtMs = System.currentTimeMillis();

    private final String minecraftVersion = Bukkit.getMinecraftVersion();
    private final String paperVersion = Bukkit.getServer().getVersion();
    private final String javaVersion = System.getProperty("java.version", "unknown");
    private final String os = System.getProperty("os.name", "unknown");
    private final String arch = System.getProperty("os.arch", "unknown");
    private final int availableProcessors = Runtime.getRuntime().availableProcessors();
    private final long maxMemoryMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);

    private volatile WorkerStatus latest;
    private int tickCounter;

    TelemetryService(Plugin plugin, WorkerConfig config, ArenaManager arena, LoadController load,
                     StateMirror mirror) {
        this.plugin = plugin;
        this.config = config;
        this.arena = arena;
        this.load = load;
        this.mirror = mirror;
        this.window = new RollingTickWindow(config.windowTicks);
    }

    void start() {
        Bukkit.getPluginManager().registerEvents(new Listener() {
            @EventHandler(priority = EventPriority.MONITOR)
            public void onTickEnd(ServerTickEndEvent event) {
                handleTickEnd(event);
            }
        }, plugin);
        publish();
    }

    private void handleTickEnd(ServerTickEndEvent event) {
        window.add(event.getTickDuration());
        tickCounter++;
        if (tickCounter % ARENA_REFRESH_EVERY_TICKS == 0) {
            arena.refreshChunkState();
        }
        if (tickCounter % PUBLISH_EVERY_TICKS == 0) {
            publish();
        }
    }

    /** Must be called on the server thread. */
    private void publish() {
        RollingTickWindow.Snapshot ticks = window.snapshot();
        LoadController.Snapshot loadSnapshot = load.snapshot();
        double[] tpsValues = Bukkit.getServer().getTPS();

        WorkerStatus status = new WorkerStatus();
        status.workerId = config.workerId;
        status.label = config.label;
        status.machine = config.machine;
        status.serverName = config.serverName;
        status.platform = config.platform;
        status.minecraftVersion = minecraftVersion;
        status.paperVersion = paperVersion;
        status.javaVersion = javaVersion;
        status.os = os;
        status.arch = arch;
        status.availableProcessors = availableProcessors;
        status.maxMemoryMb = maxMemoryMb;
        status.capacity = config.capacity;
        status.activeSessions = Bukkit.getOnlinePlayers().size();
        status.tps = tpsValues.length > 0 ? tpsValues[0] : 20.0;
        status.msptMean = ticks.mean();
        status.msptMedian = ticks.median();
        status.msptP95 = ticks.p95();
        status.windowTicks = ticks.samples();
        status.arenaLoaded = arena.isLoaded();
        status.arenaChunksLoaded = arena.loadedChunkCount();
        status.loadActive = loadSnapshot.active();
        status.loadEntityCount = loadSnapshot.entityCount();
        status.loadRemainingMs = loadSnapshot.remainingMs();
        StateMirror.Summary mirrorSummary = mirror.summary();
        status.mirrorEnabled = mirrorSummary.enabled();
        status.mirrorReady = mirrorSummary.ready();
        status.mirrorDecisionCount = mirrorSummary.decisionCount();
        status.mirrorLatestSeq = mirrorSummary.latestSeq();
        status.mirrorDbSizeBytes = mirrorSummary.dbSizeBytes();
        status.uptimeSec = (System.currentTimeMillis() - startedAtMs) / 1000L;
        status.reportedAtEpochMs = System.currentTimeMillis();

        latest = status;
    }

    WorkerStatus latest() {
        return latest;
    }
}
