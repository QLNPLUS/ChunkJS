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
import org.chunkjs.jobs.ChunkJSJobs;
import org.chunkjs.operations.BulkOperations;
import org.chunkjs.operations.InspectionOperations;
import org.chunkjs.operations.RegionFileOperations;

import java.util.Map;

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

    // ---- inspection / diagnostics ----

    /** Info about one chunk (loaded, on disk, status, counts). Returns null on failure. */
    public static Map<String, Object> getChunkInfo(String dimension, int chunkX, int chunkZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return null;
        return InspectionOperations.getChunkInfo(level, chunkX, chunkZ);
    }

    /** Info about one region file (exists, size, chunk count, loaded chunks, external files). */
    public static Map<String, Object> getRegionInfo(String dimension, int regionX, int regionZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return null;
        return InspectionOperations.getRegionInfo(level, regionX, regionZ);
    }

    /** Every chunk of a region that is on disk or currently loaded. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object>[] listChunks(String dimension, int regionX, int regionZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return new Map[0];
        return InspectionOperations.listChunks(level, regionX, regionZ);
    }

    /** What currently prevents a region from being unloaded (players, force-loads, spawn area). */
    public static Map<String, Object> getRegionBlockers(String dimension, int regionX, int regionZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return null;
        return InspectionOperations.getRegionBlockers(level, regionX, regionZ);
    }

    // ---- unloading ----

    /** Schedule a loaded chunk to unload (refused when players/force-loads/spawn area block it). */
    public static boolean unloadChunk(String dimension, int chunkX, int chunkZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return InspectionOperations.unloadChunk(level, chunkX, chunkZ);
    }

    /** Schedule every loaded chunk of a region to unload. */
    public static boolean unloadRegion(String dimension, int regionX, int regionZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return InspectionOperations.unloadRegion(level, regionX, regionZ);
    }

    // ---- client refresh ----

    /** Resend the chunk (blocks, light, block entities) to all tracking players. */
    public static boolean refreshChunk(String dimension, int chunkX, int chunkZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return InspectionOperations.refreshChunk(level, chunkX, chunkZ);
    }

    // ---- batch operations ----

    /** Export each listed chunk to destDir/chunk_&lt;x&gt;_&lt;z&gt;.nbt. */
    public static boolean exportChunks(String dimension, int[] chunkXs, int[] chunkZs, String destDir) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return BulkOperations.exportChunks(level, chunkXs, chunkZs, destDir);
    }

    /** Delete each listed chunk. */
    public static boolean deleteChunks(String dimension, int[] chunkXs, int[] chunkZs) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return BulkOperations.deleteChunks(level, chunkXs, chunkZs);
    }

    /** Export all existing chunks inside the inclusive chunk rectangle plus manifest.json. */
    public static boolean exportArea(String dimension, int minChunkX, int minChunkZ,
                                     int maxChunkX, int maxChunkZ, String destDir) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return BulkOperations.exportArea(level, minChunkX, minChunkZ, maxChunkX, maxChunkZ, destDir);
    }

    /** Import chunk_&lt;x&gt;_&lt;z&gt;.nbt files from sourceDir, shifting coordinates by the offsets. */
    public static boolean importArea(String dimension, String sourceDir, int offsetChunkX, int offsetChunkZ) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return false;
        return BulkOperations.importArea(level, sourceDir, offsetChunkX, offsetChunkZ);
    }

    // ---- async jobs ----

    /** Queue a batched import (1 chunk per tick). Returns the job id, or -1 on error. */
    public static long importChunksAsync(String dimension, String[] paths, int[] chunkXs, int[] chunkZs) {
        return importChunksAsync(dimension, paths, chunkXs, chunkZs, ChunkJSJobs.DEFAULT_PER_TICK);
    }

    /** Queue a batched import processing {@code perTick} chunks per server tick. Returns the job id, or -1. */
    public static long importChunksAsync(String dimension, String[] paths, int[] chunkXs, int[] chunkZs, int perTick) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return -1L;
        return ChunkJSJobs.startImport(level, paths, chunkXs, chunkZs, perTick);
    }

    /** Queue a batched delete (1 chunk per tick). Returns the job id, or -1 on error. */
    public static long deleteChunksAsync(String dimension, int[] chunkXs, int[] chunkZs) {
        return deleteChunksAsync(dimension, chunkXs, chunkZs, ChunkJSJobs.DEFAULT_PER_TICK);
    }

    /** Queue a batched delete processing {@code perTick} chunks per server tick. Returns the job id, or -1. */
    public static long deleteChunksAsync(String dimension, int[] chunkXs, int[] chunkZs, int perTick) {
        ServerLevel level = resolveLevel(dimension);
        if (level == null) return -1L;
        return ChunkJSJobs.startDelete(level, chunkXs, chunkZs, perTick);
    }

    /** Progress snapshot of an async job ({@code total, processed, succeeded, failed, remaining, done, cancelled, lastError}). */
    public static Map<String, Object> jobStatus(long jobId) {
        return ChunkJSJobs.status(jobId);
    }

    /** Cancel a queued async job. Returns false when unknown or already finished. */
    public static boolean cancelJob(long jobId) {
        return ChunkJSJobs.cancel(jobId);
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
