package dev.chunkshift.proxy;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlacementMode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class ChunkShiftCommand implements SimpleCommand {
    private final ChunkShiftProxy plugin;

    ChunkShiftCommand(ChunkShiftProxy plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!(source instanceof ConsoleCommandSource) && !source.hasPermission("chunkshift.admin")) {
            source.sendMessage(Component.text("You need chunkshift.admin.", NamedTextColor.RED));
            return;
        }
        String[] args = invocation.arguments();
        if (args.length == 0) {
            help(source);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> status(source);
            case "mode" -> {
                if (args.length < 2) {
                    source.sendMessage(Component.text("usage: /chunkshift mode adaptive|pinned-a|pinned-b", NamedTextColor.YELLOW));
                    return;
                }
                PlacementMode mode = PlacementMode.parse(args[1]).orElse(null);
                if (mode == null) {
                    source.sendMessage(Component.text("unknown mode: " + args[1], NamedTextColor.RED));
                    return;
                }
                PlacementMode previous = plugin.config().mode;
                plugin.config().setMode(mode);
                source.sendMessage(Component.text("ChunkShift mode: " + previous.id() + " -> " + mode.id()
                        + " (existing sessions stay put)", NamedTextColor.AQUA));
                plugin.logger().info("[mode] {} -> {} via command", previous.id(), mode.id());
            }
            case "load" -> load(source, args);
            case "migrate" -> migrate(source, args);
            case "reset" -> reset(source, args);
            case "decisions" -> decisions(source, args);
            case "export" -> export(source);
            case "workers" -> status(source);
            case "help" -> help(source);
            default -> help(source);
        }
    }

    private void load(CommandSource source, String[] args) {
        if (args.length < 2) {
            source.sendMessage(Component.text("usage: /chunkshift load <worker-a|worker-b> [mobs] [seconds]", NamedTextColor.YELLOW));
            return;
        }
        String worker = args[1];
        int mobs = args.length >= 3 ? parseInt(args[2], 600) : 600;
        int seconds = args.length >= 4 ? parseInt(args[3], 60) : 60;
        try {
            var response = plugin.workers().load(worker, mobs, seconds);
            source.sendMessage(Component.text("load " + worker + " (" + mobs + " mobs / " + seconds + "s): HTTP "
                    + response.statusCode() + " " + response.body(), NamedTextColor.AQUA));
        } catch (Exception e) {
            source.sendMessage(Component.text("load failed: " + e.getMessage(), NamedTextColor.RED));
        }
    }

    private void migrate(CommandSource source, String[] args) {
        if (args.length < 3) {
            source.sendMessage(Component.text("usage: /chunkshift migrate <player> <worker-a|worker-b>", NamedTextColor.YELLOW));
            return;
        }
        String playerName = args[1];
        String worker = args[2];
        var player = plugin.proxy().getPlayer(playerName).orElse(null);
        if (player == null) {
            source.sendMessage(Component.text("Player not online: " + playerName, NamedTextColor.RED));
            return;
        }
        String result = plugin.coordinator().migrate(player, worker);
        source.sendMessage(Component.text("[migrate] " + result, NamedTextColor.AQUA));
    }

    private void reset(CommandSource source, String[] args) {
        String worker = args.length >= 2 ? args[1] : "all";
        List<String> ids = worker.equalsIgnoreCase("all")
                ? plugin.config().workers.stream().map(w -> w.id).toList()
                : List.of(worker);
        for (String id : ids) {
            try {
                var response = plugin.workers().reset(id);
                source.sendMessage(Component.text("reset " + id + ": HTTP " + response.statusCode()
                        + " " + response.body(), NamedTextColor.AQUA));
            } catch (Exception e) {
                source.sendMessage(Component.text("reset " + id + " failed: " + e.getMessage(), NamedTextColor.RED));
            }
        }
    }

    private void decisions(CommandSource source, String[] args) {
        int limit = args.length >= 2 ? parseInt(args[1], 10) : 10;
        List<PlacementDecision> recent = plugin.decisions().recent(limit);
        if (recent.isEmpty()) {
            source.sendMessage(Component.text("No placement decisions yet.", NamedTextColor.GRAY));
            return;
        }
        for (PlacementDecision d : recent) {
            source.sendMessage(Component.text(
                    d.timestamp + " " + d.mode + " " + d.sessionId + " " + d.player
                            + " -> " + (d.selectedWorker == null ? "NONE" : d.selectedWorker)
                            + " [" + d.outcome + "] " + d.reason, NamedTextColor.GRAY));
        }
    }

    private void export(CommandSource source) {
        try {
            DecisionLog.ExportResult result = plugin.decisions().export();
            source.sendMessage(Component.text("exported " + result.rows() + " decisions:\n"
                    + result.json().toAbsolutePath() + "\n" + result.csv().toAbsolutePath(), NamedTextColor.AQUA));
        } catch (Exception e) {
            source.sendMessage(Component.text("export failed: " + e.getMessage(), NamedTextColor.RED));
        }
    }

    private void status(CommandSource source) {
        Map<String, Object> status = plugin.admin().status();
        source.sendMessage(Component.text("ChunkShift mode: " + status.get("mode")
                + " | active sessions: " + status.get("activeSessions"), NamedTextColor.AQUA));
        @SuppressWarnings("unchecked")
        Map<String, Object> replication = (Map<String, Object>) status.get("stateReplication");
        if (replication != null) {
            source.sendMessage(Component.text("state: local " + replication.get("localDecisionCount")
                    + " rows, seq " + replication.get("localLatestSeq")
                    + " (full copy on every worker)", NamedTextColor.GRAY));
        }
        List<?> workers = (List<?>) status.get("workers");
        for (Object raw : workers) {
            @SuppressWarnings("unchecked")
            Map<String, Object> w = (Map<String, Object>) raw;
            String line = String.format(Locale.ROOT,
                    "%-9s %-18s fresh=%-5s median=%6.2fms p95=%6.2fms tps=%5.1f slots=%d/%d load=%s/%s",
                    w.get("workerId"), w.get("label"), w.get("fresh"), asDouble(w.get("msptMedian")),
                    asDouble(w.get("msptP95")), asDouble(w.get("tps")), asInt(w.get("usedSlots")),
                    asInt(w.get("capacity")), w.get("loadEntityCount"), w.get("loadActive"));
            source.sendMessage(Component.text(line, Boolean.TRUE.equals(w.get("fresh"))
                    ? NamedTextColor.WHITE : NamedTextColor.RED));
            source.sendMessage(Component.text("  state mirror: " + w.get("mirrorDecisionCount")
                    + " rows, seq " + w.get("mirrorLatestSeq")
                    + (Boolean.TRUE.equals(w.get("mirrorReady")) ? " (ready)" : " (not ready)"),
                    NamedTextColor.DARK_GRAY));
            if (w.get("lastError") != null) {
                source.sendMessage(Component.text("  ! " + w.get("lastError"), NamedTextColor.RED));
            }
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sessions = (List<Map<String, Object>>) status.get("sessions");
        if (sessions != null && !sessions.isEmpty()) {
            for (Map<String, Object> s : sessions) {
                source.sendMessage(Component.text("session " + s.get("player") + " -> " + s.get("workerId")
                        + " (" + s.get("state") + ", " + s.get("mode") + ")", NamedTextColor.GRAY));
            }
        }
        PlacementDecision last = (PlacementDecision) status.get("lastDecision");
        if (last != null) {
            source.sendMessage(Component.text("last: " + last.mode + " " + last.player + " -> "
                    + last.selectedWorker + " [" + last.outcome + "] " + last.reason, NamedTextColor.GRAY));
        }
        source.sendMessage(Component.text("dashboard: http://" + plugin.config().adminBind + ":"
                + plugin.config().adminPort + "/", NamedTextColor.DARK_AQUA));
    }

    private void help(CommandSource source) {
        source.sendMessage(Component.text("ChunkShift commands:", NamedTextColor.AQUA));
        source.sendMessage(Component.text("/chunkshift status              workers, MSPT, slots, load, last decision", NamedTextColor.GRAY));
        source.sendMessage(Component.text("/chunkshift mode <mode>         adaptive | pinned-a | pinned-b", NamedTextColor.GRAY));
        source.sendMessage(Component.text("/chunkshift load <worker> [mobs] [seconds]", NamedTextColor.GRAY));
        source.sendMessage(Component.text("/chunkshift migrate <player> <worker>  checkpoint inventory/XP/tags", NamedTextColor.GRAY));
        source.sendMessage(Component.text("/chunkshift reset [worker|all]", NamedTextColor.GRAY));
        source.sendMessage(Component.text("/chunkshift decisions [n]      recent decision log", NamedTextColor.GRAY));
        source.sendMessage(Component.text("/chunkshift export              write JSON + CSV evidence", NamedTextColor.GRAY));
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double asDouble(Object value) {
        return value instanceof Number n ? n.doubleValue() : 0;
    }

    private static int asInt(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            return List.of("status", "mode", "load", "migrate", "reset", "decisions", "export", "help");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("mode")) {
            return List.of("adaptive", "pinned-a", "pinned-b");
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("migrate")) {
            return List.of("worker-a", "worker-b");
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("load") || args[0].equalsIgnoreCase("reset"))) {
            List<String> ids = new ArrayList<>();
            ids.add("worker-a");
            ids.add("worker-b");
            ids.add("all");
            return ids;
        }
        return List.of();
    }
}
