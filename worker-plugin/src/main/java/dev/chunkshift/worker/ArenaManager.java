package dev.chunkshift.worker;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.plugin.Plugin;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Owns the dedicated arena world and its force-loaded chunk area.
 *
 * All methods that touch Bukkit world state must run on the server thread.
 * HTTP threads only read the volatile loaded/chunk counters published here.
 */
final class ArenaManager {
    static final String LOAD_TAG = "chunkshift_load";
    static final int PLATFORM_HALF_SIZE = 12;
    static final int WALL_HEIGHT = 6;
    private static final int FORCE_LOAD_RADIUS_CHUNKS = 2;

    private final Plugin plugin;
    private final WorkerConfig config;
    private final Set<ChunkCoordinate> forcedChunks = new LinkedHashSet<>();

    private volatile World world;
    private volatile Location spawn;
    private volatile boolean loaded;
    private volatile int loadedChunkCount;

    ArenaManager(Plugin plugin, WorkerConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    /** Creates/loads the world, applies gamerules, forces chunks, and builds the room. */
    void initialize() {
        World arena = Bukkit.getWorld(config.arenaWorld);
        if (arena == null) {
            WorldCreator creator = new WorldCreator(config.arenaWorld)
                    .generator(new VoidChunkGenerator(config.arenaCenterX, config.arenaCenterY, config.arenaCenterZ))
                    .environment(World.Environment.NORMAL)
                    .generateStructures(false);
            arena = Bukkit.createWorld(creator);
        }
        if (arena == null) {
            throw new IllegalStateException("could not create or load arena world '" + config.arenaWorld + "'");
        }

        world = arena;
        configureWorld(arena);
        ensureForceLoaded();
        buildRoom(arena);
        spawn = new Location(arena,
                config.arenaCenterX + 0.5,
                config.arenaCenterY + 1.0,
                config.arenaCenterZ + 8.5,
                180.0f,
                0.0f);
        arena.setSpawnLocation(spawn);
        refreshChunkState();
        plugin.getLogger().info("Arena ready: world=" + arena.getName()
                + " center=(" + config.arenaCenterX + "," + config.arenaCenterY + "," + config.arenaCenterZ + ")"
                + " forcedChunks=" + forcedChunks.size());
    }

    @SuppressWarnings("removal")
    private void configureWorld(World arena) {
        arena.setDifficulty(Difficulty.NORMAL);
        arena.setTime(6000L); // noon; load zombies are explicitly non-burning
        arena.setStorm(false);
        arena.setThundering(false);
        arena.setSpawnFlags(false, false);

        arena.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        arena.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        arena.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        arena.setGameRule(GameRule.DO_FIRE_TICK, false);
        arena.setGameRule(GameRule.RANDOM_TICK_SPEED, 0);
        arena.setGameRule(GameRule.KEEP_INVENTORY, true);
        arena.setGameRule(GameRule.ANNOUNCE_ADVANCEMENTS, false);
        arena.setGameRule(GameRule.NATURAL_REGENERATION, true);
        arena.setGameRule(GameRule.MOB_GRIEFING, false);
        arena.setGameRule(GameRule.DO_MOB_LOOT, false);
    }

    /** Re-applies the 5x5 chunk force-load tickets around the arena centre. */
    void ensureForceLoaded() {
        World arena = world;
        if (arena == null) {
            return;
        }
        int centerChunkX = config.arenaCenterX >> 4;
        int centerChunkZ = config.arenaCenterZ >> 4;
        for (int dx = -FORCE_LOAD_RADIUS_CHUNKS; dx <= FORCE_LOAD_RADIUS_CHUNKS; dx++) {
            for (int dz = -FORCE_LOAD_RADIUS_CHUNKS; dz <= FORCE_LOAD_RADIUS_CHUNKS; dz++) {
                int chunkX = centerChunkX + dx;
                int chunkZ = centerChunkZ + dz;
                forcedChunks.add(new ChunkCoordinate(chunkX, chunkZ));
                arena.setChunkForceLoaded(chunkX, chunkZ, true);
                if (!arena.isChunkLoaded(chunkX, chunkZ)) {
                    arena.loadChunk(chunkX, chunkZ, true);
                }
            }
        }
        refreshChunkState();
    }

    /**
     * Re-publishes actual chunk state. Called on the server thread from
     * telemetry so /status is never based on stale assumptions.
     */
    void refreshChunkState() {
        World arena = world;
        if (arena == null) {
            loaded = false;
            loadedChunkCount = 0;
            return;
        }
        int count = 0;
        for (ChunkCoordinate coordinate : forcedChunks) {
            if (arena.isChunkLoaded(coordinate.x, coordinate.z)) {
                count++;
            }
        }
        loadedChunkCount = count;
        loaded = count > 0;
    }

    /** Rebuilds floor, walls, core, and sign. Must run on the server thread. */
    void restoreArena() {
        World arena = world;
        if (arena == null) {
            return;
        }
        ensureForceLoaded();
        buildRoom(arena);
        refreshChunkState();
    }

    private void buildRoom(World arena) {
        int centerX = config.arenaCenterX;
        int centerY = config.arenaCenterY;
        int centerZ = config.arenaCenterZ;
        int minX = centerX - PLATFORM_HALF_SIZE;
        int maxX = centerX + PLATFORM_HALF_SIZE;
        int minZ = centerZ - PLATFORM_HALF_SIZE;
        int maxZ = centerZ + PLATFORM_HALF_SIZE;

        // Floor. The border uses a different block so the 25x25 room is obvious.
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                boolean border = x == minX || x == maxX || z == minZ || z == maxZ;
                set(arena, x, centerY, z, border ? Material.CHISELED_STONE_BRICKS : Material.STONE_BRICKS);
            }
        }

        // Clear the interior volume so /admin/reset removes player-placed blocks.
        for (int y = centerY + 1; y <= centerY + 12; y++) {
            for (int x = minX + 1; x < maxX; x++) {
                for (int z = minZ + 1; z < maxZ; z++) {
                    set(arena, x, y, z, Material.AIR);
                }
            }
        }

        // Walls.
        for (int y = centerY + 1; y <= centerY + WALL_HEIGHT; y++) {
            for (int x = minX; x <= maxX; x++) {
                set(arena, x, y, minZ, Material.STONE_BRICKS);
                set(arena, x, y, maxZ, Material.STONE_BRICKS);
            }
            for (int z = minZ + 1; z < maxZ; z++) {
                set(arena, minX, y, z, Material.STONE_BRICKS);
                set(arena, maxX, y, z, Material.STONE_BRICKS);
            }
        }

        // Central objective: a glowing Chunk Core on a polished pedestal.
        set(arena, centerX, centerY + 1, centerZ, Material.POLISHED_DEEPSLATE);
        set(arena, centerX, centerY + 2, centerZ, Material.SEA_LANTERN);

        // Readable objective sign beside the core.
        Block signBlock = arena.getBlockAt(centerX + 2, centerY + 1, centerZ + 2);
        signBlock.setType(Material.OAK_SIGN, false);
        if (signBlock.getState() instanceof Sign sign) {
            sign.getSide(Side.FRONT).line(0, Component.text("CHUNK CORE", NamedTextColor.AQUA));
            sign.getSide(Side.FRONT).line(1, Component.text("Reach it while", NamedTextColor.GRAY));
            sign.getSide(Side.FRONT).line(2, Component.text("the worker measures", NamedTextColor.GRAY));
            sign.getSide(Side.FRONT).line(3, Component.text("your tick time.", NamedTextColor.GRAY));
            sign.getSide(Side.FRONT).setGlowingText(true);
            sign.update(true, false);
        }
    }

    private static void set(World world, int x, int y, int z, Material material) {
        world.getBlockAt(x, y, z).setType(material, false);
    }

    Component objectiveMessage() {
        return Component.text("[ChunkShift] ", NamedTextColor.AQUA)
                .append(Component.text("Reach the glowing Chunk Core at the centre of the room. ", NamedTextColor.GRAY))
                .append(Component.text("The worker is measuring your tick time.", NamedTextColor.GRAY));
    }

    boolean isAvailable() {
        return world != null;
    }

    World world() {
        return world;
    }

    Location spawn() {
        Location current = spawn;
        return current == null ? null : current.clone();
    }

    boolean isArenaWorld(World candidate) {
        return candidate != null && candidate == world;
    }

    boolean isLoaded() {
        return loaded;
    }

    int loadedChunkCount() {
        return loadedChunkCount;
    }

    String worldName() {
        return config.arenaWorld;
    }

    private record ChunkCoordinate(int x, int z) {
    }
}
