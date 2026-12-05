package dev.chunkshift.hytale;

import com.google.gson.annotations.SerializedName;

/**
 * A signed instruction to move one player connection from one Hytale server to
 * another. The Hytale server plugin is expected to hand this payload to the
 * native transfer API (PlayerRef.referToServer) only after verifying it.
 *
 * The token is intentionally transport-agnostic: it can travel in a join
 * payload, a control-plane HTTP call, or a message, as long as the destination
 * verifies it before acting.
 */
public final class Referral {
    @SerializedName("referralId")
    public String referralId;

    @SerializedName("playerUuid")
    public String playerUuid;

    @SerializedName("playerName")
    public String playerName;

    @SerializedName("fromServer")
    public String fromServer;

    @SerializedName("toServer")
    public String toServer;

    @SerializedName("issuedAtEpochMs")
    public long issuedAtEpochMs;

    @SerializedName("expiresAtEpochMs")
    public long expiresAtEpochMs;

    /** Single-use value; the destination records it to stop replays. */
    @SerializedName("nonce")
    public String nonce;

    public static Referral create(String playerUuid, String playerName,
                                  String fromServer, String toServer,
                                  long issuedAtEpochMs, long ttlMs, String nonce,
                                  String referralId) {
        Referral referral = new Referral();
        referral.referralId = referralId;
        referral.playerUuid = playerUuid;
        referral.playerName = playerName;
        referral.fromServer = fromServer;
        referral.toServer = toServer;
        referral.issuedAtEpochMs = issuedAtEpochMs;
        referral.expiresAtEpochMs = issuedAtEpochMs + ttlMs;
        referral.nonce = nonce;
        return referral;
    }
}
