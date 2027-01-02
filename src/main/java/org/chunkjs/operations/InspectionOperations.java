package org.chunkjs.operations;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.chunkjs.ChunkJS;
import org.chunkjs.reflection.ReflectionHelper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only inspection helpers (chunk / region info, blockers), plus chunk
 * unloading and client-side chunk refresh. Exposed through
 * {@link org.chunkjs.wrapper.ChunkJSWrapper}.
 */
public final class InspectionOperations {

    private static final int SLOTS_PER_AXIS = 32;
    private static final int SLOT_COUNT = SLOTS_PER_AXIS * SLOTS_PER_AXIS;

    private InspectionOperations() {
    }

    // ---- chunk / region info ----

    public static Map<String, Object> getChunkInfo(ServerLevel level, int chunkX, int chunkZ) {
        Map<String, Object> info = new LinkedHashMap<>();
        ChunkPos pos = new ChunkPos(chunkX, chunkZ);
        info.put("dimension", level.dimension().location().toString());
        info.put("chunkX", chunkX);
        info.put("chunkZ", chunkZ);
        info.put("regionX", chunkX >> 5);
        info.put("regionZ", chunkZ >> 5);

        LevelChunk loaded = RegionFileOperations.getLoadedChunk(level, chunkX, chunkZ);
        CompoundTag disk = null;
        try {
            disk = RegionFileOperations.getChunkMap(level).read(pos).join().orElse(null);
        } catch (Exception e) {
            ChunkJS.LOGGER.debug("ChunkJS: getChunkInfo could not read {} from disk: {}", pos, e.toString());
        }

        info.put("loaded", loaded != null);
        info.put("onDisk", disk != null);

        String status = null;
        if (loaded != null) {
//? if >=1.21 {
            /*status = loaded.getPersistedStatus().getName();
*///?} else {
            status = loaded.getStatus().toString();
//?}
        } else if (disk != null) {
            status = disk.getString("Status");
        }
        info.put("status", status);

        int blockEntities = 0;
        if (loaded != null) {
            blockEntities = loaded.getBlockEntities().size();
        } else if (disk != null) {
            blockEntities = disk.getList("block_entities", 10).size();
        }
        info.put("blockEntityCount", blockEntities);

        // Entities live in their own storage (entities/*.mca) since 1.17, so only
        // loaded chunks can report a reliable live count.
        int entities = -1;
        if (loaded != null) {
            long key = pos.toLong();
            entities = 0;
            for (var entity : level.getAllEntities()) {
                if (entity.chunkPosition().toLong() == key) {
                    entities++;
                }
            }
        }
        info.put("entityCount", entities);

        long inhabitedTime;
        if (loaded != null) {
            inhabitedTime = loaded.getInhabitedTime();
        } else if (disk != null) {
            inhabitedTime = disk.getLong("InhabitedTime");
        } else {
            inhabitedTime = 0L;
        }
        info.put("inhabitedTime", inhabitedTime);
        info.put("lastUpdate", disk != null ? disk.getLong("LastUpdate") : 0L);
        return info;
    }

    public static Map<String, Object> getRegionInfo(ServerLevel level, int regionX, int regionZ) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("dimension", level.dimension().location().toString());
        info.put("regionX", regionX);
        info.put("regionZ", regionZ);

        Path regionFile = RegionFileOperations.resolveRegionFilePath(level, regionX, regionZ);
        info.put("path", regionFile.toAbsolutePath().normalize().toString());
        boolean exists = Files.isRegularFile(regionFile);
        info.put("exists", exists);
        info.put("fileSize", exists ? fileSize(regionFile) : 0L);

        boolean[] present = presenceOrNull(regionFile);
        int chunkCount = 0;
        if (present != null) {
            for (boolean slot : present) {
                if (slot) chunkCount++;
            }
        }
        info.put("chunkCount", chunkCount);
        info.put("loadedChunks", countLoadedChunks(level, regionX, regionZ));

        int externalFiles = 0;
        long externalBytes = 0L;
        try {
            for (Path file : RegionFileOperations.collectExternalRegionFiles(regionFile.getParent(), regionX, regionZ)) {
                externalFiles++;
                externalBytes += fileSize(file);
            }
        } catch (Exception e) {
            ChunkJS.LOGGER.debug("ChunkJS: failed to list external chunk files for region ({},{}): {}",
                regionX, regionZ, e.toString());
        }
        info.put("externalFiles", externalFiles);
        info.put("externalBytes", externalBytes);
        return info;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object>[] listChunks(ServerLevel level, int regionX, int regionZ) {
        Path regionFile = RegionFileOperations.resolveRegionFilePath(level, regionX, regionZ);
        boolean[] present = presenceOrNull(regionFile);
        List<Map<String, Object>> chunks = new ArrayList<>();
        for (int localX = 0; localX < SLOTS_PER_AXIS; localX++) {
            for (int localZ = 0; localZ < SLOTS_PER_AXIS; localZ++) {
                int index = localX + localZ * SLOTS_PER_AXIS;
                boolean onDisk = present != null && present[index];
                int chunkX = (regionX << 5) + localX;
                int chunkZ = (regionZ << 5) + localZ;
                boolean loaded = RegionFileOperations.getLoadedChunk(level, chunkX, chunkZ) != null;
                if (!onDisk && !loaded) continue;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("chunkX", chunkX);
                entry.put("chunkZ", chunkZ);
                entry.put("onDisk", onDisk);
                entry.put("loaded", loaded);
                chunks.add(entry);
            }
        }
        return chunks.toArray(new Map[0]);
    }

    public static Map<String, Object> getRegionBlockers(ServerLevel level, int regionX, int regionZ) {
        int minChunkX = regionX << 5;
        int minChunkZ = regionZ << 5;
        int maxChunkX = minChunkX + SLOTS_PER_AXIS - 1;
        int maxChunkZ = minChunkZ + SLOTS_PER_AXIS - 1;

        Map<String, Object> blockers = new LinkedHashMap<>();
        blockers.put("dimension", level.dimension().location().toString());
        blockers.put("regionX", regionX);
        blockers.put("regionZ", regionZ);
        blockers.put("loadedChunks", countLoadedChunks(level, regionX, regionZ));

        List<String> playerNames = new ArrayList<>();
        for (ServerPlayer player : level.players()) {
            ChunkPos cp = player.chunkPosition();
            if ((cp.x >> 5) == regionX && (cp.z >> 5) == regionZ) {
                playerNames.add(player.getGameProfile().getName());
            }
        }
        blockers.put("playerCount", playerNames.size());
        blockers.put("players", playerNames.toArray(new String[0]));

        int forcedChunks = 0;
        var iterator = level.getForcedChunks().longIterator();
        while (iterator.hasNext()) {
            long pos = iterator.nextLong();
            int cx = ChunkPos.getX(pos);
            int cz = ChunkPos.getZ(pos);
            if ((cx >> 5) == regionX && (cz >> 5) == regionZ) {
                forcedChunks++;
            }
        }
        blockers.put("forcedChunks", forcedChunks);

        int spawnChunks = 0;
        int radius = spawnChunkRadius(level);
        if (level.dimension() == Level.OVERWORLD && radius > 0) {
            BlockPos spawn = level.getSharedSpawnPos();
            int spawnChunkX = spawn.getX() >> 4;
            int spawnChunkZ = spawn.getZ() >> 4;
            int x0 = Math.max(minChunkX, spawnChunkX - radius);
            int x1 = Math.min(maxChunkX, spawnChunkX + radius);
            int z0 = Math.max(minChunkZ, spawnChunkZ - radius);
            int z1 = Math.min(maxChunkZ, spawnChunkZ + radius);
            if (x0 <= x1 && z0 <= z1) {
                spawnChunks = (x1 - x0 + 1) * (z1 - z0 + 1);
            }
        }
        blockers.put("spawnChunks", spawnChunks);
        blockers.put("blocked", playerNames.size() > 0 || forcedChunks > 0 || spawnChunks > 0);
        return blockers;
    }

    // ---- unloading ----

    /**
     * Schedule a loaded chunk to be unloaded on the next tick. Refuses when a
     * player is tracking the chunk, the chunk is force-loaded or inside the
     * overworld spawn area. The actual save + unload happens asynchronously in
     * the vanilla chunk map, so the chunk may stay loaded for a tick or two.
     */
    public static boolean unloadChunk(ServerLevel level, int chunkX, int chunkZ) {
        if (RegionFileOperations.getLoadedChunk(level, chunkX, chunkZ) == null) {
            ChunkJS.LOGGER.warn("ChunkJS: unloadChunk: chunk ({}, {}) is not loaded", chunkX, chunkZ);
            return false;
        }
        ChunkPos pos = new ChunkPos(chunkX, chunkZ);
        try {
            ChunkMap chunkMap = RegionFileOperations.getChunkMap(level);
            if (!chunkMap.getPlayers(pos, false).isEmpty()) {
                ChunkJS.LOGGER.warn("ChunkJS: unloadChunk: chunk ({}, {}) has players nearby", chunkX, chunkZ);
                return false;
            }
            if (level.getForcedChunks().contains(pos.toLong())) {
                ChunkJS.LOGGER.warn("ChunkJS: unloadChunk: chunk ({}, {}) is force-loaded", chunkX, chunkZ);
                return false;
            }
            if (isSpawnProtected(level, chunkX, chunkZ)) {
                ChunkJS.LOGGER.warn("ChunkJS: unloadChunk: chunk ({}, {}) is inside the spawn area", chunkX, chunkZ);
                return false;
            }

            Object holder = findVisibleHolder(chunkMap, pos.toLong());
            if (holder == null) {
                ChunkJS.LOGGER.warn("ChunkJS: unloadChunk: chunk ({}, {}) has no chunk holder", chunkX, chunkZ);
                return false;
            }
            Method update = ReflectionHelper.findMethod(ChunkMap.class, "updateChunkScheduling",
                long.class, int.class, ChunkHolder.class, int.class);
            if (update == null) {
                ChunkJS.LOGGER.error("ChunkJS: unloadChunk: ChunkMap.updateChunkScheduling not found");
                return false;
            }
            int oldLevel = ((ChunkHolder) holder).getTicketLevel();
            update.invoke(chunkMap, pos.toLong(), ChunkLevel.MAX_LEVEL + 1, holder, oldLevel);
            ChunkJS.LOGGER.info("ChunkJS: scheduled unload of chunk ({}, {})", chunkX, chunkZ);
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to unload chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    /**
     * Schedule all loaded chunks of a region to unload. Returns {@code true}
     * when every loaded chunk of the region was scheduled successfully.
     */
    public static boolean unloadRegion(ServerLevel level, int regionX, int regionZ) {
        int minChunkX = regionX << 5;
        int minChunkZ = regionZ << 5;
        int loaded = 0;
        int scheduled = 0;
        for (int cx = minChunkX; cx < minChunkX + SLOTS_PER_AXIS; cx++) {
            for (int cz = minChunkZ; cz < minChunkZ + SLOTS_PER_AXIS; cz++) {
                if (RegionFileOperations.getLoadedChunk(level, cx, cz) == null) continue;
                loaded++;
                if (unloadChunk(level, cx, cz)) scheduled++;
            }
        }
        ChunkJS.LOGGER.info("ChunkJS: unloadRegion ({}, {}): {} of {} loaded chunks scheduled",
            regionX, regionZ, scheduled, loaded);
        return scheduled == loaded;
    }

    private static Object findVisibleHolder(ChunkMap chunkMap, long pos) throws Exception {
        Method method = ReflectionHelper.findMethod(ChunkMap.class, "getVisibleChunkIfPresent", long.class);
        if (method != null) {
            return method.invoke(chunkMap, pos);
        }
        Field field = ReflectionHelper.findFieldInHierarchy(ChunkMap.class, "visibleChunkMap");
        if (field == null) return null;
        Object map = field.get(chunkMap);
        if (map instanceof Map<?, ?> mapView) {
            return mapView.get(pos);
        }
        return null;
    }

    // ---- client refresh ----

    /**
     * Resend the full chunk packet (blocks + light) and block entity data to
     * every player tracking the chunk, so a client that missed an edit ends up
     * with the current server-side state.
     */
    public static boolean refreshChunk(ServerLevel level, int chunkX, int chunkZ) {
        LevelChunk chunk = RegionFileOperations.getLoadedChunk(level, chunkX, chunkZ);
        if (chunk == null) {
            ChunkJS.LOGGER.warn("ChunkJS: refreshChunk: chunk ({}, {}) is not loaded", chunkX, chunkZ);
            return false;
        }
        try {
            ChunkMap chunkMap = RegionFileOperations.getChunkMap(level);
            List<ServerPlayer> players = chunkMap.getPlayers(new ChunkPos(chunkX, chunkZ), false);
            if (players.isEmpty()) {
                return true;
            }
            var chunkPacket = new ClientboundLevelChunkWithLightPacket(
                chunk, level.getLightEngine(), null, null);
            for (ServerPlayer player : players) {
                player.connection.send(chunkPacket);
            }
            for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
                var bePacket = ClientboundBlockEntityDataPacket.create(blockEntity);
                for (ServerPlayer player : players) {
                    player.connection.send(bePacket);
                }
            }
            ChunkJS.LOGGER.debug("ChunkJS: refreshed chunk ({}, {}) for {} players",
                chunkX, chunkZ, players.size());
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to refresh chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    // ---- helpers shared with bulk operations ----

    /**
     * Read the 1024-slot location table of a region file (first 4096 bytes)
     * and report which chunk slots are present. Returns {@code null} when the
     * file does not exist or is too small to hold a header.
     */
    static boolean[] readRegionPresence(Path regionFile) throws Exception {
        if (!Files.isRegularFile(regionFile)) return null;
        if (Files.size(regionFile) < 8192) return null;
        byte[] header = new byte[4096];
        try (FileChannel channel = FileChannel.open(regionFile, StandardOpenOption.READ)) {
            ByteBuffer buffer = ByteBuffer.wrap(header);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) break;
            }
        }
        boolean[] present = new boolean[SLOT_COUNT];
        for (int i = 0; i < SLOT_COUNT; i++) {
            int loc = ((header[i * 4] & 0xFF) << 24)
                | ((header[i * 4 + 1] & 0xFF) << 16)
                | ((header[i * 4 + 2] & 0xFF) << 8)
                | (header[i * 4 + 3] & 0xFF);
            present[i] = (loc >>> 8) != 0 && (loc & 0xFF) != 0;
        }
        return present;
    }

    static boolean[] presenceOrNull(Path regionFile) {
        try {
            return readRegionPresence(regionFile);
        } catch (Exception e) {
            ChunkJS.LOGGER.debug("ChunkJS: failed to read region header {}: {}", regionFile, e.toString());
            return null;
        }
    }

    private static int countLoadedChunks(ServerLevel level, int regionX, int regionZ) {
        int minChunkX = regionX << 5;
        int minChunkZ = regionZ << 5;
        int loaded = 0;
        for (int cx = minChunkX; cx < minChunkX + SLOTS_PER_AXIS; cx++) {
            for (int cz = minChunkZ; cz < minChunkZ + SLOTS_PER_AXIS; cz++) {
                if (RegionFileOperations.getLoadedChunk(level, cx, cz) != null) {
                    loaded++;
                }
            }
        }
        return loaded;
    }

    private static boolean isSpawnProtected(ServerLevel level, int chunkX, int chunkZ) {
        if (level.dimension() != Level.OVERWORLD) return false;
        int radius = spawnChunkRadius(level);
        if (radius <= 0) return false;
        BlockPos spawn = level.getSharedSpawnPos();
        int spawnChunkX = spawn.getX() >> 4;
        int spawnChunkZ = spawn.getZ() >> 4;
        return Math.abs(chunkX - spawnChunkX) <= radius
            && Math.abs(chunkZ - spawnChunkZ) <= radius;
    }

    /** Side length (in chunks) of the area around world spawn that stays loaded. */
    private static int spawnChunkRadius(ServerLevel level) {
//? if >=1.21 {
        /*return level.getGameRules().getInt(GameRules.RULE_SPAWN_CHUNK_RADIUS);
*///?} else {
        return 11;
//?}
    }

    private static long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (Exception e) {
            return 0L;
        }
    }
}
