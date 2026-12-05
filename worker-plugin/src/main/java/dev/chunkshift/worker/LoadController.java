package dev.chunkshift.worker;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.List;

/**
 * Deterministic, tagged zombie workload. All world mutations happen on the
 * server thread; HTTP threads only read the volatile counters through
 * {@link #snapshot()}. A second load request while one is active or pending is
 * rejected with HTTP 409 rather than silently replacing the current run.
 */
final class LoadController {
    private static final int MAX_LOAD_SECONDS = 3600;
    private static final int MAX_LAYERS = 128;

    private final Plugin plugin;
    private final WorkerConfig config;
    private final ArenaManager arena;
    private final Object requestLock = new Object();

    private volatile boolean loadActive;
    private volatile boolean loadPending;
    private volatile boolean shuttingDown;
    private volatile int loadEntityCount;
    private volatile int loadMobsRequested;
    private volatile long loadStartedMs;
    private volatile long loadEndsMs;

    private int pendingMobs;
    private int pendingSeconds;
    private int timerTaskId = -1;
    private int refreshTaskId = -1;

    LoadController(Plugin plugin, WorkerConfig config, ArenaManager arena) {
        this.plugin = plugin;
        this.config = config;
        this.arena = arena;
    }

    /**
     * Reserves a load slot synchronously, then schedules the actual spawn on the
     * main thread. The reservation prevents two rapid HTTP calls from both
     * passing a simple loadActive check.
     */
    RequestResult requestLoad(int mobs, int seconds) {
        if (mobs < 1 || mobs > config.loadMaxMobs) {
            return new RequestResult(false, false,
                    "mobs must be between 1 and " + config.loadMaxMobs);
        }
        if (seconds < 1 || seconds > MAX_LOAD_SECONDS) {
            return new RequestResult(false, false,
                    "seconds must be between 1 and " + MAX_LOAD_SECONDS);
        }
        synchronized (requestLock) {
            if (shuttingDown) {
                return new RequestResult(false, false, "worker is shutting down");
            }
            if (loadActive || loadPending) {
                return new RequestResult(false, true, "load already active");
            }
            loadPending = true;
            pendingMobs = mobs;
            pendingSeconds = seconds;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, this::beginPendingLoad);
        } catch (RuntimeException e) {
            synchronized (requestLock) {
                loadPending = false;
            }
            return new RequestResult(false, false, "could not schedule load: " + e.getMessage());
        }
        return new RequestResult(true, false, "load scheduled on the main thread");
    }

    boolean requestReset() {
        if (shuttingDown) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, this::resetNow);
            return true;
        } catch (RuntimeException e) {
            plugin.getLogger().warning("Could not schedule arena reset: " + e.getMessage());
            return false;
        }
    }

    private void beginPendingLoad() {
        int mobs;
        int seconds;
        synchronized (requestLock) {
            if (!loadPending || shuttingDown) {
                loadPending = false;
                return;
            }
            loadPending = false;
            mobs = pendingMobs;
            seconds = pendingSeconds;
        }
        startLoad(mobs, seconds);
    }

    private void startLoad(int mobs, int seconds) {
        if (!arena.isAvailable()) {
            plugin.getLogger().severe("Load requested but the arena world is unavailable");
            return;
        }
        if (loadActive) {
            // Defensive: requestLoad already rejects this, but never run two loads.
            endLoad("replaced");
        }

        arena.ensureForceLoaded();
        World world = arena.world();
        if (world == null) {
            plugin.getLogger().severe("Load requested but the arena world is unavailable");
            return;
        }

        // Remove leftovers from a previous run before counting the new grid.
        killTaggedEntities();

        int spawned = spawnGrid(world, mobs);
        long started = System.currentTimeMillis();
        loadMobsRequested = mobs;
        loadEntityCount = spawned;
        loadStartedMs = started;
        loadEndsMs = started + seconds * 1000L;
        loadActive = true;

        cancelTasks();
        timerTaskId = Bukkit.getScheduler()
                .runTaskLater(plugin, () -> endLoad("timer"), seconds * 20L)
                .getTaskId();
        refreshTaskId = Bukkit.getScheduler()
                .runTaskTimer(plugin, this::refreshEntityCount, 20L, 20L)
                .getTaskId();

        plugin.getLogger().info("Load started: requested=" + mobs + " spawned=" + spawned
                + " seconds=" + seconds + " entityCount=" + loadEntityCount);
        if (spawned < mobs) {
            plugin.getLogger().warning("Only " + spawned + "/" + mobs
                    + " load zombies spawned; the arena may be too small or spawning was blocked");
        }
    }

    private int spawnGrid(World world, int mobs) {
        int centerX = config.arenaCenterX;
        int centerY = config.arenaCenterY;
        int centerZ = config.arenaCenterZ;
        int minX = centerX - (ArenaManager.PLATFORM_HALF_SIZE - 1);
        int maxX = centerX + (ArenaManager.PLATFORM_HALF_SIZE - 1);
        int minZ = centerZ - (ArenaManager.PLATFORM_HALF_SIZE - 1);
        int maxZ = centerZ + (ArenaManager.PLATFORM_HALF_SIZE - 1);

        int spawned = 0;
        outer:
        for (int layer = 0; layer < MAX_LAYERS; layer++) {
            int y = centerY + 1 + layer * 2;
            if (y >= world.getMaxHeight() - 2) {
                break;
            }
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    // Keep the central objective and sign area clear.
                    if (Math.abs(x - centerX) <= 2 && Math.abs(z - centerZ) <= 2) {
                        continue;
                    }
                    if (spawned >= mobs) {
                        break outer;
                    }
                    Location location = new Location(world, x + 0.5, y, z + 0.5, 0.0f, 0.0f);
                    try {
                        // randomizeData=false keeps the grid deterministic: no babies, jockeys,
                        // random armour, or other vanilla spawn variation.
                        Zombie zombie = world.spawn(location, Zombie.class, false, this::configureLoadEntity);
                        if (zombie != null && zombie.getScoreboardTags().contains(ArenaManager.LOAD_TAG)) {
                            spawned++;
                        }
                    } catch (RuntimeException e) {
                        plugin.getLogger().warning("Could not spawn load zombie at "
                                + location.getBlockX() + "," + location.getBlockY() + "," + location.getBlockZ()
                                + ": " + e.getMessage());
                    }
                }
            }
        }
        return spawned;
    }

    private void configureLoadEntity(Zombie zombie) {
        zombie.addScoreboardTag(ArenaManager.LOAD_TAG);
        zombie.setPersistent(false);
        zombie.setRemoveWhenFarAway(false);
        zombie.setInvulnerable(true);
        zombie.setAI(true);
        zombie.setCanPickupItems(false);
        zombie.setShouldBurnInDay(false);
        zombie.setCanBreakDoors(false);
        EntityEquipment equipment = zombie.getEquipment();
        if (equipment != null) {
            equipment.setHelmet(new ItemStack(Material.IRON_HELMET));
            equipment.setHelmetDropChance(0.0f);
            equipment.setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
            equipment.setChestplateDropChance(0.0f);
            equipment.setItemInMainHand(new ItemStack(Material.WOODEN_SWORD));
            equipment.setItemInMainHandDropChance(0.0f);
        }
    }

    private void refreshEntityCount() {
        if (!loadActive) {
            return;
        }
        World world = arena.world();
        if (world == null) {
            endLoad("arena unavailable");
            return;
        }
        loadEntityCount = countTaggedEntities(world);
    }

    private void endLoad(String reason) {
        cancelTasks();
        int removed = killTaggedEntities();
        loadActive = false;
        loadEntityCount = 0;
        loadMobsRequested = 0;
        loadStartedMs = 0;
        loadEndsMs = 0;
        plugin.getLogger().info("Load ended (" + reason + "): removed " + removed + " tagged entities");
    }

    private void resetNow() {
        // Do NOT clear a load that was requested after this reset was queued.
        // The benchmark deliberately does POST /reset then POST /load; Bukkit
        // runs the queued reset first, then beginPendingLoad starts the new run.
        // Only shutdown() invalidates a queued load.
        cancelTasks();
        int removed = killTaggedEntities();
        arena.restoreArena();
        loadActive = false;
        loadEntityCount = 0;
        loadMobsRequested = 0;
        loadStartedMs = 0;
        loadEndsMs = 0;
        plugin.getLogger().info("Arena reset: removed " + removed + " tagged entities and rebuilt the room");
    }

    private int killTaggedEntities() {
        World world = arena.world();
        if (world == null) {
            return 0;
        }
        List<Entity> entities = world.getEntities();
        int removed = 0;
        for (Entity entity : entities) {
            if (entity.getScoreboardTags().contains(ArenaManager.LOAD_TAG)) {
                entity.remove();
                removed++;
            }
        }
        return removed;
    }

    private int countTaggedEntities(World world) {
        int count = 0;
        for (Entity entity : world.getEntities()) {
            if (entity.getScoreboardTags().contains(ArenaManager.LOAD_TAG)) {
                count++;
            }
        }
        return count;
    }

    private void cancelTasks() {
        if (timerTaskId != -1) {
            Bukkit.getScheduler().cancelTask(timerTaskId);
            timerTaskId = -1;
        }
        if (refreshTaskId != -1) {
            Bukkit.getScheduler().cancelTask(refreshTaskId);
            refreshTaskId = -1;
        }
    }

    /** Called from onDisable on the server thread. */
    void shutdown() {
        shuttingDown = true;
        synchronized (requestLock) {
            loadPending = false;
        }
        cancelTasks();
        killTaggedEntities();
        loadActive = false;
        loadEntityCount = 0;
        loadMobsRequested = 0;
        loadStartedMs = 0;
        loadEndsMs = 0;
    }

    boolean isActive() {
        return loadActive;
    }

    boolean isBusy() {
        return loadActive || loadPending;
    }

    int maxMobs() {
        return config.loadMaxMobs;
    }

    int defaultMobs() {
        return config.loadDefaultMobs;
    }

    int defaultSeconds() {
        return config.loadDefaultSeconds;
    }

    Snapshot snapshot() {
        boolean active = loadActive;
        long now = System.currentTimeMillis();
        return new Snapshot(
                active,
                active ? loadEntityCount : 0,
                active ? Math.max(0L, loadEndsMs - now) : 0L,
                active ? loadMobsRequested : 0,
                active ? loadStartedMs : 0L,
                active ? loadEndsMs : 0L);
    }

    record RequestResult(boolean accepted, boolean busy, String message) {
    }

    record Snapshot(boolean active, int entityCount, long remainingMs, int requestedMobs,
                    long startedAtMs, long endsAtMs) {
    }
}
