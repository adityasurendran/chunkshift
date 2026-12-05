package dev.chunkshift.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RollingTickWindowTest {
    @Test
    void medianResistsOneSlowTick() {
        RollingTickWindow window = new RollingTickWindow(100);
        for (int i = 0; i < 99; i++) {
            window.add(5.0);
        }
        window.add(500.0);
        RollingTickWindow.Snapshot snapshot = window.snapshot();
        assertEquals(5.0, snapshot.median(), 0.001);
        assertEquals(9.95, snapshot.mean(), 0.001);
        assertEquals(100, snapshot.samples());
    }

    @Test
    void p95UsesInterpolation() {
        RollingTickWindow window = new RollingTickWindow(100);
        for (int i = 1; i <= 100; i++) {
            window.add(i);
        }
        RollingTickWindow.Snapshot snapshot = window.snapshot();
        assertEquals(50.5, snapshot.median(), 0.001);
        assertEquals(95.05, snapshot.p95(), 0.01);
    }

    @Test
    void ringBufferKeepsOnlyRecentSamples() {
        RollingTickWindow window = new RollingTickWindow(20);
        for (int i = 0; i < 100; i++) {
            window.add(i);
        }
        RollingTickWindow.Snapshot snapshot = window.snapshot();
        assertEquals(20, snapshot.samples());
        assertEquals(89.5, snapshot.median(), 0.001);
    }
}
