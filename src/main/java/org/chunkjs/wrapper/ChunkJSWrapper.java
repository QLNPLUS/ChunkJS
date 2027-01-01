package org.chunkjs.wrapper;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
//? if neoforge {
/*import net.neoforged.neoforge.server.ServerLifecycleHooks;
*///?} else {
import net.minecraftforge.server.ServerLifecycleHooks;
//?}
import org.chunkjs.ChunkJS;
import org.chunkjs.operations.RegionFileOperations;

/**
 * JS-facing API exposed as the "ChunkJS" global in KubeJS scripts.
 */
public class ChunkJSWrapper {

    // ---- region operations (32×32 chunk area, saves loaded chunks before acting) ----

    public static boolean deleteRegion(String dimension, int regionX, int regionZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.deleteRegion(level, regionX, regionZ);
    }

    public static boolean deleteChunkRegion(String dimension, int chunkX, int chunkZ) {
        return deleteRegion(dimension, chunkX >> 5, chunkZ >> 5);
    }

    public static boolean copyRegion(String dimension, String sourcePath, int regionX, int regionZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.copyRegion(level, sourcePath, regionX, regionZ);
    }

    public static boolean exportRegion(String dimension, int regionX, int regionZ, String destDir) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.exportRegion(level, regionX, regionZ, destDir);
    }

    public static boolean importRegion(String dimension, String sourcePath, int regionX, int regionZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.importRegion(level, sourcePath, regionX, regionZ);
    }

    public static boolean importRegion(String dimension, String sourcePath, int regionX, int regionZ, boolean force) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.importRegion(level, sourcePath, regionX, regionZ, force);
    }

    // ---- chunk operations ----

    public static boolean deleteChunk(String dimension, int chunkX, int chunkZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.deleteChunk(level, chunkX, chunkZ);
    }

    public static boolean exportChunk(String dimension, int chunkX, int chunkZ, String destPath) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.exportChunk(level, chunkX, chunkZ, destPath);
    }

    public static boolean importChunk(String dimension, int chunkX, int chunkZ, String sourcePath) {
        return importChunk(dimension, chunkX, chunkZ, sourcePath, true, -1);
    }

    public static boolean importChunk(String dimension, int chunkX, int chunkZ, String sourcePath, boolean force) {
        return importChunk(dimension, chunkX, chunkZ, sourcePath, force, -1);
    }

    public static boolean importChunk(String dimension, int chunkX, int chunkZ, String sourcePath, boolean force, int mode) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.importChunk(level, chunkX, chunkZ, sourcePath, force, mode);
    }

    /**
     * Bulk import multiple chunks. Every chunk is cleared, rebuilt (blocks plus
     * block entity NBT) and persisted first; client block entity packets are
     * only sent afterwards, once all chunks are in place.
     * <p>
     * Usage from KubeJS:
     * <pre>{@code
     * ChunkJS.importChunks(dimension,
     *     ['chunk_-3_9.bin', 'chunk_-2_9.bin', ...],
     *     [cx, cx+1, cx+2, ...],
     *     [cz, cz, cz, ...]
     * )
     * }</pre>
     */
    public static boolean importChunks(String dimension, String[] paths,
                                        int[] chunkXs, int[] chunkZs) {
        return importChunks(dimension, paths, chunkXs, chunkZs, true, 1);
    }

    public static boolean importChunks(String dimension, String[] paths,
                                        int[] chunkXs, int[] chunkZs,
                                        boolean force, int mode) {
        if (paths == null || chunkXs == null || chunkZs == null) {
            ChunkJS.LOGGER.error("ChunkJS: importChunks: arrays must not be null");
            return false;
        }
        if (paths.length != chunkXs.length || paths.length != chunkZs.length) {
            ChunkJS.LOGGER.error("ChunkJS: importChunks: array lengths must match ({} paths vs {} xs vs {} zs)",
                paths.length, chunkXs.length, chunkZs.length);
            return false;
        }
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        var specs = new RegionFileOperations.ChunkImportSpec[paths.length];
        for (int i = 0; i < paths.length; i++) {
            specs[i] = new RegionFileOperations.ChunkImportSpec(chunkXs[i], chunkZs[i], paths[i]);
        }
        return RegionFileOperations.importChunks(level, specs, force, mode);
    }

    /**
     * Remove all dropped item entities within the chunk boundaries.
     * Call after deleteChunk or importChunk to clean up items dropped by removed blocks.
     * For surrounding chunks, call separately with neighbouring coordinates.
     */
    public static boolean clearDroppedItems(String dimension, int chunkX, int chunkZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return RegionFileOperations.clearDroppedItems(level, chunkX, chunkZ);
    }

    // ---- internal ----

    private static ServerLevel resolveLevel(String dimension) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            ChunkJS.LOGGER.error("ChunkJS: no server running, cannot resolve dimension '{}'", dimension);
            return null;
        }
        ResourceLocation rl = ResourceLocation.tryParse(dimension);
        if (rl == null) {
            ChunkJS.LOGGER.error("ChunkJS: invalid dimension identifier '{}'", dimension);
            return null;
        }
        ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, rl);
        ServerLevel level = server.getLevel(dimKey);
        if (level == null) {
            ChunkJS.LOGGER.error("ChunkJS: dimension '{}' not found", dimension);
        }
        return level;
    }
}
