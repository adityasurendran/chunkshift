package dev.chunkshift.hytale;

import com.google.gson.Gson;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Objects;

/**
 * HMAC-SHA256 signed Hytale server referrals.
 *
 * Token = base64url(payloadJson) "." base64url(HMAC-SHA256(secret, payloadJson))
 *
 * Verification is constant-time on the signature, rejects expired/not-yet-valid
 * tokens, optionally pins the destination server, and (when a store is given)
 * enforces single use. This is the part that can be proven without a Hytale
 * server; the native transfer call is the plugin's job and is NOT implemented
 * here.
 */
public final class ReferralSigner {
    private static final String ALGORITHM = "HmacSHA256";
    private static final long CLOCK_SKEW_MS = 60_000L;
    private static final Base64.Encoder ENCODER =
            Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final Gson gson = new Gson();

    public record Verification(boolean ok, String reason, Referral referral) {
        static Verification fail(String reason) {
            return new Verification(false, reason, null);
        }
    }

    public String sign(byte[] secret, Referral referral) {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(referral, "referral");
        if (secret.length == 0) {
            throw new IllegalArgumentException("empty secret");
        }
        String payload = gson.toJson(referral);
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        byte[] signature = hmac(secret, payloadBytes);
        return ENCODER.encodeToString(payloadBytes) + "." + ENCODER.encodeToString(signature);
    }

    public Verification verify(byte[] secret, String token, long nowEpochMs,
                               String expectedToServer) {
        return verify(secret, token, nowEpochMs, expectedToServer, null);
    }

    public Verification verify(byte[] secret, String token, long nowEpochMs,
                               String expectedToServer, NonceStore nonces) {
        if (secret == null || secret.length == 0) {
            return Verification.fail("no secret configured");
        }
        if (token == null || token.isBlank()) {
            return Verification.fail("missing token");
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1 || token.indexOf('.', dot + 1) >= 0) {
            return Verification.fail("malformed token");
        }
        byte[] payloadBytes;
        byte[] suppliedSignature;
        try {
            payloadBytes = DECODER.decode(token.substring(0, dot));
            suppliedSignature = DECODER.decode(token.substring(dot + 1));
        } catch (IllegalArgumentException e) {
            return Verification.fail("malformed base64");
        }
        byte[] expected = hmac(secret, payloadBytes);
        if (!MessageDigest.isEqual(expected, suppliedSignature)) {
            return Verification.fail("bad signature");
        }
        Referral referral;
        try {
            referral = gson.fromJson(new String(payloadBytes, StandardCharsets.UTF_8),
                    Referral.class);
        } catch (RuntimeException e) {
            return Verification.fail("bad payload");
        }
        if (referral == null || referral.playerUuid == null || referral.toServer == null) {
            return Verification.fail("incomplete referral");
        }
        if (nowEpochMs > referral.expiresAtEpochMs) {
            return Verification.fail("expired");
        }
        if (nowEpochMs + CLOCK_SKEW_MS < referral.issuedAtEpochMs) {
            return Verification.fail("not yet valid");
        }
        if (expectedToServer != null && !expectedToServer.equals(referral.toServer)) {
            return Verification.fail("wrong destination (token is for "
                    + referral.toServer + ")");
        }
        if (nonces != null && !nonces.consume(referral.nonce)) {
            return Verification.fail("replay or missing nonce");
        }
        return new Verification(true, "ok", referral);
    }

    private static byte[] hmac(byte[] secret, byte[] payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            return mac.doFinal(payload);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC unavailable", e);
        }
    }
}
