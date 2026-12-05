package dev.chunkshift.hytale;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferralSignerTest {
    private final ReferralSigner signer = new ReferralSigner();
    private final byte[] secret = "test-secret-not-for-production".getBytes(StandardCharsets.UTF_8);
    private final long now = 1_800_000_000_000L;

    private Referral referral(long issuedAt, long ttl, String nonce) {
        return Referral.create("uuid-1234", "Steve", "hytale-a", "hytale-b",
                issuedAt, ttl, nonce, "ref-1");
    }

    @Test
    void signThenVerifySucceeds() {
        String token = signer.sign(secret, referral(now, 30_000, "n-1"));
        var result = signer.verify(secret, token, now + 1_000, "hytale-b");
        assertTrue(result.ok(), result.reason());
        assertEquals("uuid-1234", result.referral().playerUuid);
        assertEquals("hytale-b", result.referral().toServer);
    }

    @Test
    void tamperedPayloadFailsSignature() {
        String token = signer.sign(secret, referral(now, 30_000, "n-2"));
        int dot = token.indexOf('.');
        byte[] payload = Base64.getUrlDecoder().decode(token.substring(0, dot));
        payload[payload.length - 1] ^= 0x01; // flip one bit
        String tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
                + token.substring(dot);
        var result = signer.verify(secret, tampered, now + 1_000, "hytale-b");
        assertFalse(result.ok());
    }

    @Test
    void wrongSecretFails() {
        String token = signer.sign(secret, referral(now, 30_000, "n-3"));
        byte[] other = "different-secret".getBytes(StandardCharsets.UTF_8);
        assertFalse(signer.verify(other, token, now + 1_000, "hytale-b").ok());
    }

    @Test
    void expiredFails() {
        String token = signer.sign(secret, referral(now - 60_000, 1_000, "n-4"));
        var result = signer.verify(secret, token, now, "hytale-b");
        assertFalse(result.ok());
        assertEquals("expired", result.reason());
    }

    @Test
    void wrongDestinationFails() {
        String token = signer.sign(secret, referral(now, 30_000, "n-5"));
        var result = signer.verify(secret, token, now + 1_000, "hytale-a");
        assertFalse(result.ok());
        assertTrue(result.reason().startsWith("wrong destination"));
    }

    @Test
    void replayIsRejected() {
        NonceStore nonces = new NonceStore();
        String token = signer.sign(secret, referral(now, 30_000, "n-6"));
        assertTrue(signer.verify(secret, token, now + 1_000, "hytale-b", nonces).ok());
        var second = signer.verify(secret, token, now + 2_000, "hytale-b", nonces);
        assertFalse(second.ok());
        assertEquals("replay or missing nonce", second.reason());
    }

    @Test
    void malformedTokensFail() {
        assertFalse(signer.verify(secret, "", now, null).ok());
        assertFalse(signer.verify(secret, "not-a-token", now, null).ok());
        assertFalse(signer.verify(secret, "a.b.c", now, null).ok());
    }
}
