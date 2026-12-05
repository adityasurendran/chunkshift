package dev.chunkshift.core;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Small, explicit session checkpoint. This is intentionally not a world save:
 * it carries the player's inventory, survival state, and scoreboard/progress
 * tags so an operator can move one session between otherwise identical arenas.
 *
 * Inventory entries are Bukkit ItemStack.serialize() maps; they are opaque to
 * the proxy and are only interpreted by the destination Paper worker.
 */
public final class PlayerCheckpoint {
    @SerializedName("checkpointId")
    public String checkpointId;

    @SerializedName("sessionId")
    public String sessionId;

    @SerializedName("playerUuid")
    public String playerUuid;

    @SerializedName("playerName")
    public String playerName;

    @SerializedName("sourceWorker")
    public String sourceWorker;

    @SerializedName("createdAtEpochMs")
    public long createdAtEpochMs;

    @SerializedName("inventory")
    public List<Map<String, Object>> inventory = new ArrayList<>();

    @SerializedName("level")
    public int level;

    @SerializedName("totalExperience")
    public int totalExperience;

    @SerializedName("experienceProgress")
    public float experienceProgress;

    @SerializedName("health")
    public double health;

    @SerializedName("foodLevel")
    public int foodLevel;

    @SerializedName("saturation")
    public float saturation;

    @SerializedName("selectedSlot")
    public int selectedSlot;

    @SerializedName("scoreboardTags")
    public List<String> scoreboardTags = new ArrayList<>();
}
