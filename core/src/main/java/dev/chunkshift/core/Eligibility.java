package dev.chunkshift.core;

import com.google.gson.annotations.SerializedName;

/** Per-worker measurement and eligibility record attached to every decision. */
public final class Eligibility {
    @SerializedName("workerId")
    public String workerId;

    @SerializedName("serverName")
    public String serverName;

    @SerializedName("label")
    public String label;

    @SerializedName("machine")
    public String machine;

    @SerializedName("fresh")
    public boolean fresh;

    @SerializedName("eligible")
    public boolean eligible;

    @SerializedName("reason")
    public String reason;

    @SerializedName("usedSlots")
    public int usedSlots;

    @SerializedName("capacity")
    public int capacity;

    @SerializedName("activeSessions")
    public int activeSessions;

    @SerializedName("pendingReservations")
    public int pendingReservations;

    @SerializedName("paperSessions")
    public int paperSessions;

    @SerializedName("msptMedian")
    public double msptMedian;

    @SerializedName("msptP95")
    public double msptP95;

    @SerializedName("msptMean")
    public double msptMean;

    @SerializedName("tps")
    public double tps;

    @SerializedName("loadActive")
    public boolean loadActive;

    @SerializedName("loadEntityCount")
    public int loadEntityCount;

    @SerializedName("staleForMs")
    public long staleForMs;

    @SerializedName("score")
    public Double score;

    public Eligibility() {
    }
}
