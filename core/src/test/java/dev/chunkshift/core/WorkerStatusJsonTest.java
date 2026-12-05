package dev.chunkshift.core;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerStatusJsonTest {
    @Test
    void wireFieldNamesMatchTheProxyContract() {
        WorkerStatus status = new WorkerStatus();
        status.workerId = "worker-a";
        status.serverName = "worker-a";
        status.label = "Laptop A";
        status.machine = "laptop-nucbox-k10";
        status.platform = "minecraft-paper";
        status.capacity = 4;
        status.activeSessions = 2;
        status.msptMedian = 12.5;
        status.msptP95 = 18.0;
        status.windowTicks = 100;
        status.arenaLoaded = true;
        status.loadActive = true;
        status.loadEntityCount = 600;
        status.mirrorEnabled = true;
        status.mirrorReady = true;
        status.mirrorDecisionCount = 20;
        status.mirrorLatestSeq = 20;

        String json = new Gson().toJson(status);
        assertTrue(json.contains("\"workerId\":\"worker-a\""));
        assertTrue(json.contains("\"serverName\":\"worker-a\""));
        assertTrue(json.contains("\"platform\":\"minecraft-paper\""));
        assertTrue(json.contains("\"msptMedian\":12.5"));
        assertTrue(json.contains("\"msptP95\":18.0"));
        assertTrue(json.contains("\"windowTicks\":100"));
        assertTrue(json.contains("\"arenaLoaded\":true"));
        assertTrue(json.contains("\"loadEntityCount\":600"));
        assertTrue(json.contains("\"mirrorReady\":true"));
        assertTrue(json.contains("\"mirrorDecisionCount\":20"));
        assertTrue(json.contains("\"mirrorLatestSeq\":20"));

        WorkerStatus parsed = new Gson().fromJson(json, WorkerStatus.class);
        assertEquals("worker-a", parsed.workerId);
        assertEquals(4, parsed.capacity);
        assertEquals(12.5, parsed.msptMedian, 0.001);
        assertTrue(parsed.loadActive);
    }
}
