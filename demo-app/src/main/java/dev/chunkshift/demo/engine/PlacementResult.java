package dev.chunkshift.demo.engine;

/**
 * Outcome of a single placement attempt, used to wire the GUI's spawn button to
 * a delayed handoff confirmation.
 */
public record PlacementResult(String sessionId,
                              dev.chunkshift.core.Placement placement,
                              boolean reserved) {
}
