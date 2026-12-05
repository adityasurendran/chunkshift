package dev.chunkshift.core;

import java.util.Locale;
import java.util.Optional;

/**
 * Placement mode. Pinned modes intentionally go through the same session
 * creation and handoff path as adaptive mode so the benchmark isolates the
 * placement decision.
 */
public enum PlacementMode {
    ADAPTIVE("adaptive"),
    PINNED_A("pinned-a"),
    PINNED_B("pinned-b");

    private final String id;

    PlacementMode(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public static Optional<PlacementMode> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (PlacementMode mode : values()) {
            if (mode.id.equals(normalized)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }
}
