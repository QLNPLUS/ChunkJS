package org.chunkjs.operations;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.chunkjs.ChunkJS;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Batch chunk operations (export/delete lists, rectangular area export and
 * offset import). Exposed through {@link org.chunkjs.wrapper.ChunkJSWrapper}.
 */
public final class BulkOperations {

    /** Upper bound of chunks an area export may span in one call. */
    private static final int MAX_AREA_CHUNKS = 65536;
    private static final Pattern AREA_CHUNK_FILE =
        Pattern.compile("^chunk_(-?\\d+)_(-?\\d+)\\.nbt$");

    private BulkOperations() {
    }

    /** File name used by list/area exports for one chunk. */
    static String chunkFileName(int chunkX, int chunkZ) {
        return "chunk_" + chunkX + "_" + chunkZ + ".nbt";
    }

    private static boolean validatePairs(int[] chunkXs, int[] chunkZs) {
        if (chunkXs == null || chunkZs == null) {
            ChunkJS.LOGGER.error("ChunkJS: chunk coordinate arrays must not be null");
            return false;
        }
        if (chunkXs.length != chunkZs.length) {
            ChunkJS.LOGGER.error("ChunkJS: chunk coordinate arrays must have the same length ({} vs {})",
                chunkXs.length, chunkZs.length);
            return false;
        }
        if (chunkXs.length == 0) {
            ChunkJS.LOGGER.warn("ChunkJS: chunk coordinate arrays are empty");
            return false;
        }
        return true;
    }

    /**
     * Export each listed chunk to {@code destDir/chunk_<x>_<z>.nbt}.
     */
    public static boolean exportChunks(ServerLevel level, int[] chunkXs, int[] chunkZs, String destDir) {
        if (!validatePairs(chunkXs, chunkZs)) return false;
        Path dir = RegionFileOperations.resolveExportPath(level, destDir);
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: cannot create export directory {}", dir, e);
            return false;
        }
        int ok = 0;
        for (int i = 0; i < chunkXs.length; i++) {
            Path file = dir.resolve(chunkFileName(chunkXs[i], chunkZs[i]));
            if (RegionFileOperations.exportChunk(level, chunkXs[i], chunkZs[i], file.toString())) {
                ok++;
            }
        }
        ChunkJS.LOGGER.info("ChunkJS: exportChunks: {} of {} chunks exported to {}", ok, chunkXs.length, dir);
        return ok == chunkXs.length;
    }

    /**
     * Delete each listed chunk (same semantics as single-chunk deleteChunk).
     */
    public static boolean deleteChunks(ServerLevel level, int[] chunkXs, int[] chunkZs) {
        if (!validatePairs(chunkXs, chunkZs)) return false;
        int ok = 0;
        for (int i = 0; i < chunkXs.length; i++) {
            if (RegionFileOperations.deleteChunk(level, chunkXs[i], chunkZs[i])) {
                ok++;
            }
        }
        ChunkJS.LOGGER.info("ChunkJS: deleteChunks: {} of {} chunks deleted", ok, chunkXs.length);
        return ok == chunkXs.length;
    }

    /**
     * Export every existing chunk inside the inclusive chunk rectangle to
     * {@code destDir} (one {@code chunk_<x>_<z>.nbt} per chunk plus a
     * {@code manifest.json}). Chunks that are neither loaded nor on disk are
     * skipped.
     */
    public static boolean exportArea(ServerLevel level, int minChunkX, int minChunkZ,
                                     int maxChunkX, int maxChunkZ, String destDir) {
        if (minChunkX > maxChunkX || minChunkZ > maxChunkZ) {
            ChunkJS.LOGGER.error("ChunkJS: exportArea: invalid rectangle ({},{})..({},{})",
                minChunkX, minChunkZ, maxChunkX, maxChunkZ);
            return false;
        }
        long count = (long) (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1);
        if (count > MAX_AREA_CHUNKS) {
            ChunkJS.LOGGER.error("ChunkJS: exportArea: rectangle spans {} chunks, limit is {}",
                count, MAX_AREA_CHUNKS);
            return false;
        }
        Path dir = RegionFileOperations.resolveExportPath(level, destDir);
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: cannot create export directory {}", dir, e);
            return false;
        }

        ChunkJS.LOGGER.info("ChunkJS: exportArea ({},{})..({},{}) to {}",
            minChunkX, minChunkZ, maxChunkX, maxChunkZ, dir);

        Map<Long, boolean[]> presenceCache = new HashMap<>();
        int exported = 0;
        int skipped = 0;
        int failed = 0;
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                boolean loaded = RegionFileOperations.getLoadedChunk(level, cx, cz) != null;
                boolean onDisk = false;
                if (!loaded) {
                    boolean[] presence = presenceForRegion(level, presenceCache, cx >> 5, cz >> 5);
                    int index = (cx & 31) + (cz & 31) * 32;
                    onDisk = presence.length > index && presence[index];
                }
                if (!loaded && !onDisk) {
                    skipped++;
                    continue;
                }
                Path file = dir.resolve(chunkFileName(cx, cz));
                if (RegionFileOperations.exportChunk(level, cx, cz, file.toString())) {
                    exported++;
                } else {
                    failed++;
                }
            }
        }

        try {
            Files.writeString(dir.resolve("manifest.json"), buildManifest(level,
                minChunkX, minChunkZ, maxChunkX, maxChunkZ, exported, skipped, failed), StandardCharsets.UTF_8);
        } catch (Exception e) {
            ChunkJS.LOGGER.warn("ChunkJS: exportArea: failed to write manifest.json: {}", e.toString());
        }

        ChunkJS.LOGGER.info("ChunkJS: exportArea complete: {} exported, {} skipped (empty), {} failed",
            exported, skipped, failed);
        return failed == 0;
    }

    /**
     * Import every {@code chunk_<x>_<z>.nbt} from {@code sourceDir} (as written
     * by exportChunks/exportArea). Each chunk is placed at
     * {@code (x + offsetChunkX, z + offsetChunkZ)} — zero offsets restore the
     * chunks at their original coordinates, non-zero offsets move the area.
     */
    public static boolean importArea(ServerLevel level, String sourceDir, int offsetChunkX, int offsetChunkZ) {
        Path dir = RegionFileOperations.resolveInputPath(level, sourceDir);
        if (!Files.isDirectory(dir)) {
            ChunkJS.LOGGER.warn("ChunkJS: importArea: directory does not exist: {}", dir);
            return false;
        }
        List<RegionFileOperations.ChunkImportSpec> specs = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            for (Path file : stream.filter(Files::isRegularFile).sorted().toList()) {
                Matcher matcher = AREA_CHUNK_FILE.matcher(file.getFileName().toString());
                if (!matcher.matches()) continue;
                int chunkX;
                int chunkZ;
                try {
                    chunkX = Integer.parseInt(matcher.group(1));
                    chunkZ = Integer.parseInt(matcher.group(2));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                specs.add(new RegionFileOperations.ChunkImportSpec(
                    chunkX + offsetChunkX, chunkZ + offsetChunkZ, file.toString()));
            }
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: importArea: failed to list {}", dir, e);
            return false;
        }
        if (specs.isEmpty()) {
            ChunkJS.LOGGER.warn("ChunkJS: importArea: no chunk_<x>_<z>.nbt files found in {}", dir);
            return false;
        }
        ChunkJS.LOGGER.info("ChunkJS: importArea: importing {} chunks from {} with offset ({},{})",
            specs.size(), dir, offsetChunkX, offsetChunkZ);
        return RegionFileOperations.importChunks(level, specs.toArray(new RegionFileOperations.ChunkImportSpec[0]),
            true, 1);
    }

    // ---- helpers ----

    private static boolean[] presenceForRegion(ServerLevel level, Map<Long, boolean[]> cache,
                                               int regionX, int regionZ) {
        long key = ChunkPos.asLong(regionX, regionZ);
        boolean[] presence = cache.get(key);
        if (presence != null) return presence;
        presence = InspectionOperations.presenceOrNull(
            RegionFileOperations.resolveRegionFilePath(level, regionX, regionZ));
        if (presence == null) {
            presence = new boolean[0];
        }
        cache.put(key, presence);
        return presence;
    }

    private static String buildManifest(ServerLevel level, int minChunkX, int minChunkZ,
                                        int maxChunkX, int maxChunkZ, int exported, int skipped, int failed) {
        return "{\n"
            + "  \"format\": 1,\n"
            + "  \"dimension\": \"" + level.dimension().location() + "\",\n"
            + "  \"minChunkX\": " + minChunkX + ",\n"
            + "  \"minChunkZ\": " + minChunkZ + ",\n"
            + "  \"maxChunkX\": " + maxChunkX + ",\n"
            + "  \"maxChunkZ\": " + maxChunkZ + ",\n"
            + "  \"exportedChunks\": " + exported + ",\n"
            + "  \"skippedEmpty\": " + skipped + ",\n"
            + "  \"failed\": " + failed + "\n"
            + "}\n";
    }
}
