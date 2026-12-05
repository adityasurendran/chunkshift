package dev.chunkshift.core;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

/**
 * One placement attempt. Written to decisions.jsonl only when the transfer
 * reaches a terminal outcome, so every exported row includes the outcome.
 */
public final class PlacementDecision {
    @SerializedName("seq")
    public long seq;

    @SerializedName("eventId")
    public String eventId;

    @SerializedName("timestamp")
    public String timestamp;

    @SerializedName("sessionId")
    public String sessionId;

    @SerializedName("player")
    public String player;

    @SerializedName("mode")
    public String mode;

    @SerializedName("attempt")
    public int attempt = 1;

    @SerializedName("selectedWorker")
    public String selectedWorker;

    @SerializedName("selectedServer")
    public String selectedServer;

    @SerializedName("reason")
    public String reason;

    @SerializedName("eligibleCount")
    public int eligibleCount;

    @SerializedName("workers")
    public List<Eligibility> workers = new ArrayList<>();

    @SerializedName("outcome")
    public String outcome = "PENDING";

    @SerializedName("outcomeDetail")
    public String outcomeDetail;

    @SerializedName("handoffMs")
    public Long handoffMs;

    @SerializedName("connectedWorker")
    public String connectedWorker;

    public PlacementDecision() {
    }
}
