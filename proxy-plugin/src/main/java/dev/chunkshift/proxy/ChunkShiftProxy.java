package dev.chunkshift.proxy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.time.Duration;

@Plugin(
        id = "chunkshift",
        name = "ChunkShift",
        version = "0.1.0",
        description = "Capacity-aware dungeon session placement across Minecraft workers behind one address.",
        authors = {"ChunkShift"}
)
public final class ChunkShiftProxy {
    private static final String RETRY_MESSAGE =
            "All dungeon workers are busy or unavailable right now. Please reconnect in a few seconds.";

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    private ProxyConfig config;
    private WorkerRegistry workers;
    private SessionRegistry sessions;
    private PlacementCoordinator coordinator;
    private DecisionLog decisionLog;
    private StateReplicator stateReplicator;
    private ProxyAdminServer admin;
    private ScheduledTask timeoutTask;

    @Inject
    public ChunkShiftProxy(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        try {
            config = ProxyConfig.load(dataDirectory);
            logger.info("[boot] {} (Java {})", config.describe(), System.getProperty("java.version"));
            if (config.adminToken().isBlank()) {
                logger.warn("[boot] CHUNKSHIFT_ADMIN_TOKEN is not set; dashboard mutations are disabled");
            }
            workers = new WorkerRegistry(config, gson, logger);
            sessions = new SessionRegistry();
            decisionLog = new DecisionLog(dataDirectory, config, gson);
            coordinator = new PlacementCoordinator(proxy, config, workers, sessions, decisionLog, logger);
            workers.start();
            stateReplicator = new StateReplicator(config, workers, decisionLog, logger);
            stateReplicator.start();
            admin = new ProxyAdminServer(config, workers, coordinator, sessions, decisionLog, stateReplicator,
                    gson, logger);
            admin.start();
            proxy.getCommandManager().register("chunkshift", new ChunkShiftCommand(this), "cs");
            timeoutTask = proxy.getScheduler().buildTask(this, coordinator::sweepTimeouts)
                    .repeat(Duration.ofMillis(500))
                    .schedule();
            logger.info("[boot] ChunkShift ready: dashboard http://{}:{}/", config.adminBind, config.adminPort);
        } catch (Exception e) {
            logger.error("[boot] ChunkShift failed to start", e);
            throw new RuntimeException("ChunkShift failed to start", e);
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (timeoutTask != null) {
            timeoutTask.cancel();
        }
        if (admin != null) {
            admin.close();
        }
        if (stateReplicator != null) {
            stateReplicator.close();
        }
        if (workers != null) {
            workers.close();
        }
    }

    @Subscribe
    public void onChooseInitialServer(PlayerChooseInitialServerEvent event) {
        Player player = event.getPlayer();
        if (coordinator == null) {
            player.disconnect(Component.text(RETRY_MESSAGE, NamedTextColor.RED));
            return;
        }
        RegisteredServer selected = coordinator.placeInitial(player);
        if (selected == null) {
            event.setInitialServer(null);
            return;
        }
        event.setInitialServer(selected);
    }

    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        if (coordinator != null) {
            coordinator.onConnected(event.getPlayer(), event.getServer());
        }
    }

    @Subscribe
    public void onKickedFromServer(KickedFromServerEvent event) {
        if (coordinator != null) {
            coordinator.onKicked(event.getPlayer(), event);
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        if (coordinator != null) {
            coordinator.onDisconnect(event.getPlayer());
        }
    }

    ProxyConfig config() {
        return config;
    }

    WorkerRegistry workers() {
        return workers;
    }

    SessionRegistry sessions() {
        return sessions;
    }

    PlacementCoordinator coordinator() {
        return coordinator;
    }

    DecisionLog decisions() {
        return decisionLog;
    }

    ProxyAdminServer admin() {
        return admin;
    }

    ProxyServer proxy() {
        return proxy;
    }

    Logger logger() {
        return logger;
    }
}
