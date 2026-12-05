package dev.chunkshift.worker;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;

import java.util.Random;

/**
 * Empty world generator for the dedicated arena. The server only ever writes
 * the stone-brick room itself, so no vanilla terrain, caves, decorations,
 * structures, or natural mob spawns are generated anywhere in this world.
 */
final class VoidChunkGenerator extends ChunkGenerator {
    private final int spawnX;
    private final int spawnY;
    private final int spawnZ;

    VoidChunkGenerator(int spawnX, int spawnY, int spawnZ) {
        this.spawnX = spawnX;
        this.spawnY = spawnY;
        this.spawnZ = spawnZ;
    }

    @Override
    public void generateNoise(WorldInfo worldInfo, Random random, int chunkX, int chunkZ, ChunkData chunkData) {
        // Deliberately empty: the arena is built at runtime.
    }

    @Override
    public void generateSurface(WorldInfo worldInfo, Random random, int chunkX, int chunkZ, ChunkData chunkData) {
        // Deliberately empty.
    }

    @Override
    public void generateBedrock(WorldInfo worldInfo, Random random, int chunkX, int chunkZ, ChunkData chunkData) {
        // Deliberately empty.
    }

    @Override
    public void generateCaves(WorldInfo worldInfo, Random random, int chunkX, int chunkZ, ChunkData chunkData) {
        // Deliberately empty.
    }

    @Override
    public int getBaseHeight(WorldInfo worldInfo, Random random, int x, int z,
                             org.bukkit.HeightMap heightMap) {
        return worldInfo.getMinHeight();
    }

    @Override
    public boolean shouldGenerateNoise() {
        return false;
    }

    @Override
    public boolean shouldGenerateSurface() {
        return false;
    }

    @Override
    public boolean shouldGenerateCaves() {
        return false;
    }

    @Override
    public boolean shouldGenerateDecorations() {
        return false;
    }

    @Override
    public boolean shouldGenerateMobs() {
        return false;
    }

    @Override
    public boolean shouldGenerateStructures() {
        return false;
    }

    @Override
    public boolean canSpawn(World world, int x, int z) {
        return false;
    }

    @Override
    public Location getFixedSpawnLocation(World world, Random random) {
        return new Location(world, spawnX + 0.5, spawnY + 1.0, spawnZ + 0.5);
    }
}
