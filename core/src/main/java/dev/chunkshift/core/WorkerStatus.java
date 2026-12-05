package dev.chunkshift.core;

import com.google.gson.annotations.SerializedName;

/**
 * Wire format returned by the Paper worker's GET /status endpoint. The proxy
 * owns the meaning of "available": a status is only usable while it is fresh.
 */
public final class WorkerStatus {
    @SerializedName("workerId")
    public String workerId = "";

    @SerializedName("label")
    public String label = "";

    @SerializedName("machine")
    public String machine = "";

    @SerializedName("serverName")
    public String serverName = "";

    /** Adapter identity, e.g. minecraft-paper, terraria-tshock, hytale-server. */
    @SerializedName("platform")
    public String platform = "minecraft-paper";

    @SerializedName("minecraftVersion")
    public String minecraftVersion = "";

    @SerializedName("paperVersion")
    public String paperVersion = "";

    @SerializedName("javaVersion")
    public String javaVersion = "";

    @SerializedName("os")
    public String os = "";

    @SerializedName("arch")
    public String arch = "";

    @SerializedName("availableProcessors")
    public int availableProcessors = 0;

    @SerializedName("maxMemoryMb")
    public long maxMemoryMb = 0;

    @SerializedName("capacity")
    public int capacity = 0;

    /** Players currently connected to this Paper server, as seen by Paper. */
    @SerializedName("activeSessions")
    public int activeSessions = 0;

    @SerializedName("tps")
    public double tps = 20.0;

    @SerializedName("msptMean")
    public double msptMean = 0.0;

    @SerializedName("msptMedian")
    public double msptMedian = 0.0;

    @SerializedName("msptP95")
    public double msptP95 = 0.0;

    @SerializedName("windowTicks")
    public int windowTicks = 0;

    @SerializedName("arenaLoaded")
    public boolean arenaLoaded = false;

    @SerializedName("arenaChunksLoaded")
    public int arenaChunksLoaded = 0;

    @SerializedName("loadActive")
    public boolean loadActive = false;

    @SerializedName("loadEntityCount")
    public int loadEntityCount = 0;

    @SerializedName("loadRemainingMs")
    public long loadRemainingMs = 0;

    /** Local SQLite mirror of proxy decisions: every worker owns a copy. */
    @SerializedName("mirrorEnabled")
    public boolean mirrorEnabled = false;

    @SerializedName("mirrorReady")
    public boolean mirrorReady = false;

    @SerializedName("mirrorDecisionCount")
    public int mirrorDecisionCount = 0;

    @SerializedName("mirrorLatestSeq")
    public long mirrorLatestSeq = 0;

    @SerializedName("mirrorDbSizeBytes")
    public long mirrorDbSizeBytes = 0;

    @SerializedName("uptimeSec")
    public long uptimeSec = 0;

    /** Wall-clock time on the worker when the snapshot was produced. */
    @SerializedName("reportedAtEpochMs")
    public long reportedAtEpochMs = 0;

    public boolean hasIdentity() {
        return workerId != null && !workerId.isBlank();
    }
}
