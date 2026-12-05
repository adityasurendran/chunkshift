package dev.chunkshift.worker;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.logging.Level;

/**
 * ChunkShift Paper worker: exposes telemetry over HTTP, owns a dedicated
 * arena world, and runs a deterministic zombie workload for scheduler evidence.
 */
public final class ChunkShiftWorker extends JavaPlugin {
    private WorkerConfig config;
    private ArenaManager arena;
    private LoadController load;
    private StateMirror mirror;
    private CheckpointController checkpoints;
    private TelemetryService telemetry;
    private WorkerHttpServer http;

    @Override
    public void onEnable() {
        try {
            config = WorkerConfig.load(getDataFolder().toPath());
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "Could not load worker config; disabling plugin", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info("Starting " + config.describe());

        arena = new ArenaManager(this, config);
        try {
            arena.initialize();
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE,
                    "Arena setup failed; the worker will still serve status with arenaLoaded=false", e);
        }

        load = new LoadController(this, config, arena);
        mirror = new StateMirror(getDataFolder().toPath(), config, new com.google.gson.Gson());
        mirror.start();
        checkpoints = new CheckpointController(this, config, new com.google.gson.Gson());
        telemetry = new TelemetryService(this, config, arena, load, mirror);
        telemetry.start();

        http = new WorkerHttpServer(this, config, telemetry, load, mirror, checkpoints);
        try {
            http.start();
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "Could not start embedded worker HTTP server", e);
        }

        getServer().getPluginManager().registerEvents(new Listener() {
            @EventHandler(priority = EventPriority.MONITOR)
            public void onPlayerJoin(PlayerJoinEvent event) {
                handleJoin(event.getPlayer());
            }
        }, this);

        PluginCommand command = getCommand("chunkshift");
        if (command != null) {
            WorkerCommand executor = new WorkerCommand(config, telemetry, load);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        } else {
            getLogger().warning("plugin.yml does not define /chunkshift");
        }
    }

    private void handleJoin(Player player) {
        Location spawn = arena.spawn();
        if (spawn == null) {
            getLogger().warning("Player " + player.getName() + " joined before the arena was ready");
            return;
        }
        player.teleport(spawn);
        player.setGameMode(config.arenaGameMode);
        // The disposable load arena may contain hundreds of hostile mobs. The
        // session must remain playable and measurable, so the demo player is
        // invulnerable here; the worker is not a survival/public server.
        player.setInvulnerable(true);
        player.setFoodLevel(20);
        player.setSaturation(20.0f);
        player.setFireTicks(0);
        player.clearTitle();
        player.sendMessage(arena.objectiveMessage());
        if (player.getInventory().isEmpty()) {
            // Small visible starter kit so a migration has something to carry.
            player.getInventory().addItem(new ItemStack(Material.EMERALD, 3),
                    new ItemStack(Material.WOODEN_SWORD));
        }
        if (checkpoints != null) {
            checkpoints.applyIfPending(player);
        }
    }

    @Override
    public void onDisable() {
        if (http != null) {
            http.stop();
        }
        if (load != null) {
            load.shutdown();
        }
        if (mirror != null) {
            mirror.close();
        }
    }
}
