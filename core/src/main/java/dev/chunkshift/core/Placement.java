package dev.chunkshift.core;

/** Result of a scheduling decision. */
public final class Placement {
    public final PlacementDecision decision;
    public final String selectedWorkerId;
    public final String selectedServerName;
    public final String publicReason;

    private Placement(PlacementDecision decision, String selectedWorkerId,
                      String selectedServerName, String publicReason) {
        this.decision = decision;
        this.selectedWorkerId = selectedWorkerId;
        this.selectedServerName = selectedServerName;
        this.publicReason = publicReason;
    }

    public static Placement selected(PlacementDecision decision, String workerId, String serverName, String reason) {
        return new Placement(decision, workerId, serverName, reason);
    }

    public static Placement none(PlacementDecision decision, String reason) {
        return new Placement(decision, null, null, reason);
    }

    public boolean hasWorker() {
        return selectedWorkerId != null;
    }
}
