package dev.chunkshift.worker;

import com.google.gson.Gson;
import dev.chunkshift.core.PlayerCheckpoint;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Explicit per-player checkpoint used by the operator migration path.
 *
 * The proxy captures a checkpoint on the source, stages it on the destination,
 * and only then asks Velocity to transfer the player. On join the destination
 * applies the file and deletes it. Same-file overwrite makes retries idempotent:
 * applying the same checkpoint twice results in the same inventory/state, not
 * duplicated items.
 *
 * All Player/Bukkit calls happen on the server thread. HTTP threads submit a
 * task and wait for this class's result.
 */
final class CheckpointController {
    private static final long MAX_STAGE_AGE_MS = 5 * 60 * 1000L;

    private final Plugin plugin;
    private final WorkerConfig config;
    private final Gson gson;
    private final Path dir;

    CheckpointController(Plugin plugin, WorkerConfig config, Gson gson) {
        this.plugin = plugin;
        this.config = config;
        this.gson = gson;
        this.dir = plugin.getDataFolder().toPath().resolve("checkpoints").normalize();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not create checkpoint directory: " + e.getMessage());
        }
    }

    /** Must run on the server thread. */
    PlayerCheckpoint capture(Player player, String sessionId) {
        PlayerCheckpoint checkpoint = new PlayerCheckpoint();
        checkpoint.checkpointId = sessionId + ":" + UUID.randomUUID();
        checkpoint.sessionId = sessionId;
        checkpoint.playerUuid = player.getUniqueId().toString();
        checkpoint.playerName = player.getName();
        checkpoint.sourceWorker = config.workerId;
        checkpoint.createdAtEpochMs = System.currentTimeMillis();

        ItemStack[] contents = player.getInventory().getContents();
        for (ItemStack item : contents) {
            checkpoint.inventory.add(item == null ? null : item.serialize());
        }
        checkpoint.level = player.getLevel();
        checkpoint.totalExperience = player.getTotalExperience();
        checkpoint.experienceProgress = player.getExp();
        checkpoint.health = player.getHealth();
        checkpoint.foodLevel = player.getFoodLevel();
        checkpoint.saturation = player.getSaturation();
        checkpoint.selectedSlot = player.getInventory().getHeldItemSlot();
        checkpoint.scoreboardTags = new ArrayList<>(player.getScoreboardTags());
        return checkpoint;
    }

    /**
     * Writes the checkpoint for the destination. If the player is already
     * online here, apply immediately; otherwise it is applied on next join.
     * Must run on the server thread.
     */
    boolean stage(PlayerCheckpoint checkpoint) {
        if (checkpoint == null || checkpoint.playerUuid == null || checkpoint.playerUuid.isBlank()) {
            return false;
        }
        UUID uuid;
        try {
            uuid = UUID.fromString(checkpoint.playerUuid);
        } catch (IllegalArgumentException e) {
            return false;
        }
        try {
            Files.writeString(file(uuid), gson.toJson(checkpoint), StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not stage checkpoint for " + uuid + ": " + e.getMessage());
            return false;
        }
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            applyIfPending(online);
        }
        return true;
    }

    /** Must run on the server thread. */
    void applyIfPending(Player player) {
        Path file = file(player.getUniqueId());
        if (Files.notExists(file)) {
            return;
        }
        try {
            PlayerCheckpoint checkpoint = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    PlayerCheckpoint.class);
            if (checkpoint != null
                    && System.currentTimeMillis() - checkpoint.createdAtEpochMs <= MAX_STAGE_AGE_MS) {
                apply(player, checkpoint);
            } else {
                plugin.getLogger().warning("Discarding stale checkpoint for " + player.getName());
            }
            Files.deleteIfExists(file);
        } catch (Exception e) {
            plugin.getLogger().warning("Could not apply checkpoint for " + player.getName() + ": " + e.getMessage());
        }
    }

    /** Must run on the server thread. */
    boolean clear(UUID uuid) {
        try {
            Files.deleteIfExists(file(uuid));
            return true;
        } catch (IOException e) {
            plugin.getLogger().warning("Could not clear checkpoint for " + uuid + ": " + e.getMessage());
            return false;
        }
    }

    int pendingCount() {
        try (var stream = Files.list(dir)) {
            return (int) stream.filter(path -> path.getFileName().toString().endsWith(".json")).count();
        } catch (IOException e) {
            return 0;
        }
    }

    private void apply(Player player, PlayerCheckpoint checkpoint) {
        List<Map<String, Object>> serialized = checkpoint.inventory == null
                ? List.of() : checkpoint.inventory;
        ItemStack[] contents = new ItemStack[serialized.size()];
        for (int i = 0; i < serialized.size(); i++) {
            Map<String, Object> item = serialized.get(i);
            if (item != null) {
                try {
                    contents[i] = ItemStack.deserialize(item);
                } catch (RuntimeException e) {
                    plugin.getLogger().warning("Skipping invalid checkpoint item at slot " + i
                            + ": " + e.getMessage());
                }
            }
        }
        if (contents.length > 0) {
            player.getInventory().setContents(contents);
        }
        player.setLevel(Math.max(0, checkpoint.level));
        player.setTotalExperience(Math.max(0, checkpoint.totalExperience));
        player.setExp(Math.max(0.0f, Math.min(1.0f, checkpoint.experienceProgress)));
        player.setFoodLevel(Math.max(0, Math.min(20, checkpoint.foodLevel)));
        player.setSaturation(Math.max(0.0f, checkpoint.saturation));
        player.setHealth(Math.max(1.0, Math.min(player.getMaxHealth(), checkpoint.health)));
        player.getInventory().setHeldItemSlot(Math.max(0, Math.min(8, checkpoint.selectedSlot)));
        player.getScoreboardTags().clear();
        if (checkpoint.scoreboardTags != null) {
            for (String tag : checkpoint.scoreboardTags) {
                player.addScoreboardTag(tag);
            }
        }
        Location spawn = player.getLocation();
        player.teleport(spawn);
        player.sendMessage("§b[ChunkShift] §7Session state restored from checkpoint.");
    }

    private Path file(UUID uuid) {
        return dir.resolve(uuid + ".json");
    }
}
