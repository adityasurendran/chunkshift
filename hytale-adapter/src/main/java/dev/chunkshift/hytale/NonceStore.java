package dev.chunkshift.hytale;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Single-use nonce registry so a captured referral cannot be replayed. */
public final class NonceStore {
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    /** Returns false if this nonce was already consumed. */
    public boolean consume(String nonce) {
        if (nonce == null || nonce.isBlank()) {
            return false;
        }
        return seen.add(nonce);
    }

    public boolean contains(String nonce) {
        return nonce != null && seen.contains(nonce);
    }

    public int size() {
        return seen.size();
    }
}
