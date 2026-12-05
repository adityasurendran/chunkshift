package dev.chunkshift.worker;

import dev.chunkshift.core.WorkerStatus;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Local fallback controls so the worker can be exercised without the proxy.
 * Console and operators only.
 */
final class WorkerCommand implements CommandExecutor, TabCompleter {
    private final WorkerConfig config;
    private final TelemetryService telemetry;
    private final LoadController load;

    WorkerCommand(WorkerConfig config, TelemetryService telemetry, LoadController load) {
        this.config = config;
        this.telemetry = telemetry;
        this.load = load;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) && !sender.isOp()) {
            sender.sendMessage(Component.text("ChunkShift: operator permission required.", NamedTextColor.RED));
            return true;
        }
        if (args.length == 0) {
            usage(sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> status(sender);
            case "load" -> load(sender, args);
            case "reset" -> reset(sender);
            default -> usage(sender);
        }
        return true;
    }

    private void status(CommandSender sender) {
        WorkerStatus status = telemetry.latest();
        if (status == null) {
            sender.sendMessage(Component.text("ChunkShift: telemetry is not ready yet.", NamedTextColor.YELLOW));
            return;
        }
        sender.sendMessage(Component.text("[ChunkShift] ", NamedTextColor.AQUA)
                .append(Component.text(status.workerId + " (" + status.serverName + ")", NamedTextColor.WHITE)));
        sender.sendMessage(Component.text("  tps=" + String.format(Locale.ROOT, "%.2f", status.tps)
                + " mspt median/p95=" + String.format(Locale.ROOT, "%.2f", status.msptMedian)
                + "/" + String.format(Locale.ROOT, "%.2f", status.msptP95)
                + " window=" + status.windowTicks, NamedTextColor.GRAY));
        sender.sendMessage(Component.text("  arena=" + (status.arenaLoaded ? "loaded" : "not loaded")
                + " chunks=" + status.arenaChunksLoaded
                + " load=" + (status.loadActive ? "active" : "idle")
                + " entities=" + status.loadEntityCount
                + " remainingMs=" + status.loadRemainingMs, NamedTextColor.GRAY));
        sender.sendMessage(Component.text("  sessions=" + status.activeSessions
                + "/" + status.capacity
                + " uptimeSec=" + status.uptimeSec, NamedTextColor.GRAY));
    }

    private void load(CommandSender sender, String[] args) {
        int mobs = load.defaultMobs();
        int seconds = load.defaultSeconds();
        try {
            if (args.length >= 2) {
                mobs = Integer.parseInt(args[1]);
            }
            if (args.length >= 3) {
                seconds = Integer.parseInt(args[2]);
            }
        } catch (NumberFormatException e) {
            sender.sendMessage(Component.text("ChunkShift: mobs and seconds must be integers.", NamedTextColor.RED));
            return;
        }

        LoadController.RequestResult result = load.requestLoad(mobs, seconds);
        if (result.accepted()) {
            sender.sendMessage(Component.text("[ChunkShift] Load scheduled: ", NamedTextColor.AQUA)
                    .append(Component.text(mobs + " zombies for " + seconds + "s.", NamedTextColor.WHITE)));
        } else {
            sender.sendMessage(Component.text("[ChunkShift] " + result.message(), NamedTextColor.RED));
        }
    }

    private void reset(CommandSender sender) {
        if (load.requestReset()) {
            sender.sendMessage(Component.text("[ChunkShift] Arena reset scheduled.", NamedTextColor.AQUA));
        } else {
            sender.sendMessage(Component.text("ChunkShift: reset could not be scheduled.", NamedTextColor.RED));
        }
    }

    private void usage(CommandSender sender) {
        sender.sendMessage(Component.text("Usage: /chunkshift <status|load [mobs] [seconds]|reset>",
                NamedTextColor.GRAY));
        sender.sendMessage(Component.text("Defaults: " + config.loadDefaultMobs + " mobs, "
                + config.loadDefaultSeconds + "s, max " + config.loadMaxMobs + " mobs.",
                NamedTextColor.DARK_GRAY));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(List.of("status", "load", "reset"), args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("load")) {
            return filter(List.of(String.valueOf(load.defaultMobs())), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("load")) {
            return filter(List.of(String.valueOf(load.defaultSeconds())), args[2]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(option);
            }
        }
        return result;
    }
}
