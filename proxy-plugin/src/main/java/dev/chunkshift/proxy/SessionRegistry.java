package dev.chunkshift.proxy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class SessionRegistry {
    private final Map<UUID, SessionRecord> byPlayer = new ConcurrentHashMap<>();

    void put(SessionRecord record) {
        byPlayer.put(record.playerId, record);
    }

    SessionRecord get(UUID playerId) {
        return byPlayer.get(playerId);
    }

    SessionRecord remove(UUID playerId) {
        return byPlayer.remove(playerId);
    }

    List<SessionRecord> all() {
        return new ArrayList<>(byPlayer.values());
    }

    Map<String, Integer> activeByWorker() {
        Map<String, Integer> result = new HashMap<>();
        for (SessionRecord record : byPlayer.values()) {
            if (record.state == SessionRecord.State.ACTIVE) {
                result.merge(record.workerId, 1, Integer::sum);
            }
        }
        return result;
    }

    int activeTotal() {
        int count = 0;
        for (SessionRecord record : byPlayer.values()) {
            if (record.state == SessionRecord.State.ACTIVE) {
                count++;
            }
        }
        return count;
    }
}
