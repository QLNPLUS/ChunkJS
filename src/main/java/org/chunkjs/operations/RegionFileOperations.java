package org.chunkjs.operations;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.chunkjs.ChunkJS;
import org.chunkjs.reflection.ReflectionHelper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RegionFileOperations {

    private static Field chunkMapField;
    private static Field regionStorageField;
    private static Field regionCacheField;
    private static final Pattern REGION_FILE_NAME =
        Pattern.compile("^r\\.(-?\\d+)\\.(-?\\d+)\\.mca$");
    // ---- public API ----

    /**
     * Delete a single chunk from its region file by zeroing out its
     * header entry. The chunk will regenerate fresh terrain when next loaded.
     */
    public static boolean deleteChunk(ServerLevel level, int chunkX, int chunkZ) {
        int regionX = chunkX >> 5;
        int regionZ = chunkZ >> 5;
        int localX = chunkX & 31;
        int localZ = chunkZ & 31;

        ChunkJS.LOGGER.info("ChunkJS: deleting chunk ({}, {}) in region ({}, {}) local ({}, {})",
            chunkX, chunkZ, regionX, regionZ, localX, localZ);

        try {
            ChunkMap chunkMap = getChunkMap(level);
            chunkMap.write(new ChunkPos(chunkX, chunkZ), null);
            chunkMap.flushWorker();

            // Clear the loaded copy for immediate client feedback. Keeping it clean
            // prevents the deleted data from being saved back over the cleared entry.
            ServerChunkCache cache = level.getChunkSource();
            LevelChunk chunk = cache.getChunk(chunkX, chunkZ, false);
            if (chunk != null) {
                int minY = level.getMinBuildHeight();
                int maxY = level.getMaxBuildHeight();
                BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
                BlockState air = Blocks.AIR.defaultBlockState();
                for (int x = 0; x < 16; x++)
                    for (int z = 0; z < 16; z++)
                        for (int y = minY; y < maxY; y++) {
                            mpos.set(chunkX * 16 + x, y, chunkZ * 16 + z);
                            if (!level.getBlockState(mpos).isAir())
                                level.setBlock(mpos, air, SET_BLOCK_FLAGS);
                        }
                chunk.setUnsaved(false);
            }
            ChunkJS.LOGGER.info("  chunk entry cleared and flushed through RegionFile");
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to delete chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    /** Flags matching vanilla StructureTemplate: client sync + suppress drops. */
    private static final int SET_BLOCK_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS;

    /**
     * Place non-air blocks from NBT chunk data using {@link ServerLevel#setBlock}
     * followed immediately by {@link BlockEntity#load} for BE blocks — the same
     * pattern used by vanilla {@code StructureTemplate.placeInWorld}.
     * <p>
     * Client sync is handled by setBlock; the caller does not need
     * a separate notifyChunkClients pass.
     * @return number of blocks placed.
     */
    private static int replaceChunkBlocks(LevelChunk chunk, int chunkX, int chunkZ,
                                           CompoundTag tag, ServerLevel level) {
        ListTag sectionsTag = tag.getList("sections", 10);
        int totalSet = 0;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        int baseX = chunkX * 16;
        int baseZ = chunkZ * 16;

        // Build BE lookup map: BlockPos.asLong → CompoundTag
        ListTag blockEntities = tag.getList("block_entities", 10);
        Map<Long, CompoundTag> beMap = new java.util.HashMap<>();
        for (int i = 0; i < blockEntities.size(); i++) {
            CompoundTag beTag = blockEntities.getCompound(i);
            long key = BlockPos.asLong(beTag.getInt("x"), beTag.getInt("y"), beTag.getInt("z"));
            beMap.put(key, beTag);
        }

        int beLoaded = 0;

        for (int si = 0; si < sectionsTag.size(); si++) {
            CompoundTag sectionTag = sectionsTag.getCompound(si);
            int sectionY = sectionTag.getByte("Y");
            int baseY = sectionY * 16;

            CompoundTag blockStates = sectionTag.getCompound("block_states");
            if (blockStates.isEmpty()) continue;

            ListTag paletteList = blockStates.getList("palette", 10);
            if (paletteList.isEmpty()) continue;

            List<BlockState> palette = new ArrayList<>();
            var blockGetter = level.holderLookup(Registries.BLOCK);
            for (int j = 0; j < paletteList.size(); j++) {
                palette.add(NbtUtils.readBlockState(blockGetter, paletteList.getCompound(j)));
            }

            long[] data = blockStates.getLongArray("data");

            if (data.length == 0 && palette.size() == 1) {
                BlockState fillState = palette.get(0);
                if (fillState.isAir()) continue;
                for (int y = 0; y < 16; y++)
                    for (int z = 0; z < 16; z++)
                        for (int x = 0; x < 16; x++) {
                            mpos.set(baseX + x, baseY + y, baseZ + z);
                            level.setBlock(mpos, fillState, SET_BLOCK_FLAGS);
                            totalSet++;
                            beLoaded += loadBeIfPresent(level, beMap, mpos, beLoaded);
                        }
                continue;
            }

            int bits = palette.size() <= 1 ? 4
                : Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
            int perLong = 64 / bits;
            long mask = (1L << bits) - 1;

            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        int idx = y * 256 + z * 16 + x;
                        long raw = data[idx / perLong] >>> ((idx % perLong) * bits);
                        int val;
                        if ((idx % perLong) * bits + bits > 64 && idx / perLong + 1 < data.length) {
                            long hi = data[idx / perLong + 1] << (64 - (idx % perLong) * bits);
                            val = (int) ((raw | hi) & mask);
                        } else {
                            val = (int) (raw & mask);
                        }
                        if (val >= 0 && val < palette.size()) {
                            BlockState state = palette.get(val);
                            if (state.isAir()) continue;
                            mpos.set(baseX + x, baseY + y, baseZ + z);
                            level.setBlock(mpos, state, SET_BLOCK_FLAGS);
                            totalSet++;
                            beLoaded += loadBeIfPresent(level, beMap, mpos, beLoaded);
                        }
                    }
        }

        chunk.setUnsaved(true);
        ChunkJS.LOGGER.info("  placed {} blocks, loaded {} block entities", totalSet, beLoaded);
        return totalSet;
    }

    /**
     * Load NBT into the block entity at {@code mpos} if it exists in {@code beMap}.
     * Called immediately after {@link ServerLevel#setBlock} — matches vanilla
     * StructureTemplate's per-block BE NBT loading pattern.
     * @return 1 if a BE was loaded, 0 otherwise.
     */
    private static int loadBeIfPresent(ServerLevel level, Map<Long, CompoundTag> beMap,
                                        BlockPos.MutableBlockPos mpos, int loadedCount) {
        long key = mpos.asLong();
        CompoundTag beTag = beMap.get(key);
        if (beTag == null) return 0;

        BlockEntity be = level.getBlockEntity(mpos);
        if (be == null) return 0;

        if (loadedCount < 5) {
            CompoundTag beforeTag = be.saveWithoutMetadata();
            ChunkJS.LOGGER.info("  be[{}]: id={} pos=({},{},{}) BEFORE tag={}",
                loadedCount, beTag.getString("id"), mpos.getX(), mpos.getY(), mpos.getZ(), beforeTag);
        }

        be.load(beTag);
        be.setChanged();

        if (loadedCount < 5) {
            CompoundTag afterTag = be.saveWithoutMetadata();
            ChunkJS.LOGGER.info("  be[{}]: id={} pos=({},{},{}) AFTER  tag={}",
                loadedCount, beTag.getString("id"), mpos.getX(), mpos.getY(), mpos.getZ(), afterTag);
        }

        return 1;
    }

    /**
     * Send client block entity data packets for all BEs in the chunk.
     * Called after all blocks and NBT are in place — matches vanilla
     * StructureTemplate's post-placement {@code setChanged()} broadcast.
     */
    private static void syncBePackets(ServerLevel level, CompoundTag tag) {
        ListTag blockEntities = tag.getList("block_entities", 10);
        if (blockEntities.isEmpty()) return;

        ChunkPos cp = new ChunkPos(
            blockEntities.getCompound(0).getInt("x") >> 4,
            blockEntities.getCompound(0).getInt("z") >> 4);
        var players = level.getChunkSource().chunkMap.getPlayers(cp, false);
        if (players.isEmpty()) return;

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        int sent = 0;

        for (int i = 0; i < blockEntities.size(); i++) {
            CompoundTag beTag = blockEntities.getCompound(i);
            mpos.set(beTag.getInt("x"), beTag.getInt("y"), beTag.getInt("z"));
            BlockEntity be = level.getBlockEntity(mpos);
            if (be == null) continue;
            var packet = ClientboundBlockEntityDataPacket.create(be, BlockEntity::saveWithoutMetadata);
            players.forEach(p -> p.connection.send(packet));
            sent++;
        }
        ChunkJS.LOGGER.info("  sent {} BE packets to {} players", sent, players.size());
    }

    /**
     * Remove all dropped item entities within the chunk boundaries.
     * Call after import/delete operations to clean up items dropped by removed blocks.
     * <p>
     * Usage: {@code ChunkJS.clearDroppedItems(dimension, cx, cz)}
     * For surrounding chunks, call separately with neighbouring coordinates.
     */
    public static boolean clearDroppedItems(ServerLevel level, int chunkX, int chunkZ) {
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight();
        AABB area = new AABB(
            chunkX * 16, minY, chunkZ * 16,
            chunkX * 16 + 16, maxY, chunkZ * 16 + 16
        );
        var items = level.getEntitiesOfClass(ItemEntity.class, area);
        if (items.isEmpty()) {
            ChunkJS.LOGGER.info("ChunkJS: no dropped items at ({}, {})", chunkX, chunkZ);
            return true;
        }
        for (var item : items) {
            item.discard();
        }
        ChunkJS.LOGGER.info("ChunkJS: removed {} dropped items at chunk ({}, {})", items.size(), chunkX, chunkZ);
        return true;
    }

    /**
     * Replace all non-air blocks in a loaded chunk with air using
     * {@link ServerLevel#setBlock} — uses the full vanilla pipeline
     * to properly remove block entities and suppress drops.
     * Mark the chunk clean so cleared blocks won't save back.
     */
    private static void clearChunkInMemory(LevelChunk chunk, int chunkX, int chunkZ,
                                            int minY, int maxY, ServerLevel level) {
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        BlockState air = Blocks.AIR.defaultBlockState();

        int cleared = 0;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = minY; y < maxY; y++) {
                    mpos.set(chunkX * 16 + x, y, chunkZ * 16 + z);
                    if (!chunk.getBlockState(mpos).isAir()) {
                        level.setBlock(mpos, air, SET_BLOCK_FLAGS);
                        cleared++;
                    }
                }
            }
        }

        chunk.setUnsaved(false);
        ChunkJS.LOGGER.info("  cleared {} blocks in memory", cleared);
    }

    private static Method chunkSerializerWrite;

    private static Method findMethodBySignature(Class<?> clazz, Class<?> returnType,
                                                 Class<?>... paramTypes) {
        for (Method m : clazz.getDeclaredMethods()) {
            if (returnType != null && !m.getReturnType().equals(returnType)) continue;
            Class<?>[] params = m.getParameterTypes();
            if (params.length != paramTypes.length) continue;
            boolean match = true;
            for (int i = 0; i < params.length; i++) {
                if (!params[i].equals(paramTypes[i])) { match = false; break; }
            }
            if (match) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    // ---- path utilities ----

    /**
     * Resolve a user-supplied path. Relative paths are resolved against
     * {@code <gameDir>/config/chunkjs/}. Parent directories are created.
     */
    private static Path resolveUserPath(ServerLevel level, String userPath, boolean createParent) {
        Path p = Path.of(userPath);
        if (!p.isAbsolute()) {
            Path base = level.getServer().getServerDirectory().toPath()
                .resolve("config").resolve("chunkjs");
            p = base.resolve(userPath).toAbsolutePath();
        }
        p = p.normalize();
        if (createParent) try {
            Path parent = p.getParent();
            if (parent != null) Files.createDirectories(parent);
        } catch (Exception ignored) {
        }
        return p;
    }

    private static Path resolveExportPath(ServerLevel level, String userPath) {
        return resolveUserPath(level, userPath, true);
    }

    private static Path resolveInputPath(ServerLevel level, String userPath) {
        return resolveUserPath(level, userPath, false);
    }

    // ---- chunk export/import ----

    /**
     * Serialize an in-memory LevelChunk to CompoundTag via ChunkSerializer.write().
     * In 1.20.1 the MCP name is {@code ChunkSerializer} and the method is
     * {@code public static CompoundTag write(ServerLevel, LevelChunk)}.
     */
    private static CompoundTag serializeChunk(ServerLevel level, LevelChunk chunk) {
        try {
            if (chunkSerializerWrite == null) {
                Class<?> serializerClass = null;
                for (String name : new String[]{
                    "net.minecraft.world.level.chunk.storage.ChunkSerializer",
                    "net.minecraft.world.level.chunk.ChunkSerializer"
                }) {
                    try {
                        serializerClass = Class.forName(name);
                        ChunkJS.LOGGER.info("  found ChunkSerializer class: {}", name);
                        break;
                    } catch (ClassNotFoundException ignored) {}
                }
                if (serializerClass == null) {
                    ChunkJS.LOGGER.error("  cannot find ChunkSerializer class");
                    return null;
                }

                chunkSerializerWrite = findMethodBySignature(
                    serializerClass, CompoundTag.class, ServerLevel.class, ChunkAccess.class);

                if (chunkSerializerWrite == null) {
                    ChunkJS.LOGGER.error("  no suitable static method found. Dumping all methods:");
                    for (Method m : serializerClass.getDeclaredMethods()) {
                        StringBuilder sb = new StringBuilder();
                        sb.append(java.lang.reflect.Modifier.toString(m.getModifiers()));
                        sb.append(' ').append(m.getReturnType().getSimpleName());
                        sb.append(' ').append(m.getName()).append('(');
                        Class<?>[] pts = m.getParameterTypes();
                        for (int i = 0; i < pts.length; i++) {
                            if (i > 0) sb.append(", ");
                            sb.append(pts[i].getSimpleName());
                        }
                        sb.append(')');
                        ChunkJS.LOGGER.warn("    {}", sb.toString());
                    }
                    return null;
                }
            }
            return (CompoundTag) chunkSerializerWrite.invoke(null, level, chunk);
        } catch (Exception e) {
            ChunkJS.LOGGER.error("  serialize error: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Export a single chunk as a compressed NBT (.nbt) file.
     * Memory-first: in-memory chunks always produce up-to-date data;
     * disk is only used as fallback for unloaded chunks.
     */
    public static boolean exportChunk(ServerLevel level, int chunkX, int chunkZ, String destPath) {
        int regionX = chunkX >> 5;
        int regionZ = chunkZ >> 5;
        Path outFile = resolveExportPath(level, destPath);

        ChunkJS.LOGGER.info("ChunkJS: exporting chunk ({}, {}) to {}", chunkX, chunkZ, outFile);

        try {
            CompoundTag tag = null;

            // Prefer in-memory: always current even with unsaved block changes
            ServerChunkCache cache = level.getChunkSource();
            LevelChunk chunk = cache.getChunk(chunkX, chunkZ, false);
            if (chunk != null) {
                tag = serializeChunk(level, chunk);
                if (tag != null) {
                    ChunkJS.LOGGER.info("  serialized from memory");
                }
            }

            // Fallback: use the vanilla I/O worker for unloaded chunks.
            if (tag == null) {
                tag = getChunkMap(level).read(new ChunkPos(chunkX, chunkZ)).join().orElse(null);
                if (tag != null) {
                    ChunkJS.LOGGER.info("  read from disk");
                }
            }

            if (tag == null) {
                ChunkJS.LOGGER.warn("  chunk ({}, {}) not on disk and not in memory", chunkX, chunkZ);
                return false;
            }

            // Debug: dump block entities before write
            ListTag debugBEs = tag.getList("block_entities", 10);
            ChunkJS.LOGGER.info("  export: {} block_entities in tag", debugBEs.size());
            for (int i = 0; i < Math.min(debugBEs.size(), 5); i++) {
                CompoundTag beTag = debugBEs.getCompound(i);
                String beId = beTag.getString("id");
                ChunkJS.LOGGER.info("    be[{}]: id={} pos=({},{},{}) tag={}",
                    i, beId,
                    beTag.getInt("x"), beTag.getInt("y"), beTag.getInt("z"),
                    beTag);
            }
            if (debugBEs.size() > 5)
                ChunkJS.LOGGER.info("    ... and {} more", debugBEs.size() - 5);

            NbtIo.writeCompressed(tag, outFile.toFile());
            ChunkJS.LOGGER.info("  exported as NBT");
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to export chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    /**
     * Import a chunk from a compressed NBT (.nbt) file.
     * Default: force=true, mode=-1 (auto-detect).
     */
    public static boolean importChunk(ServerLevel level, int chunkX, int chunkZ, String sourcePath) {
        return importChunk(level, chunkX, chunkZ, sourcePath, true, -1);
    }

    /**
     * Import a chunk from a compressed NBT (.nbt) file.
     * Default mode=-1 (auto-detect).
     */
    public static boolean importChunk(ServerLevel level, int chunkX, int chunkZ,
                                       String sourcePath, boolean force) {
        return importChunk(level, chunkX, chunkZ, sourcePath, force, -1);
    }

    /**
     * Import a chunk from a compressed NBT (.nbt) file.
     * Always loads the target chunk into memory and applies changes via
     * {@link ServerLevel#setBlock} + {@link BlockEntity#load} — the same
     * pattern as {@code StructureTemplate.placeInWorld}.
     * Writes to disk afterward for persistence.
     * @param force deprecated — always behaves as if true
     * @param mode  deprecated — all modes use the same technique
     */
    public static boolean importChunk(ServerLevel level, int chunkX, int chunkZ,
                                       String sourcePath, boolean force, int mode) {
        Path source = resolveExportPath(level, sourcePath);

        if (mode == -1) mode = autoSelectMode(level, chunkX, chunkZ);

        ChunkJS.LOGGER.info("ChunkJS: importing chunk ({}, {}) from {} (force={}, mode={})",
            chunkX, chunkZ, source, force, mode);

        try {
            if (!Files.exists(source)) {
                ChunkJS.LOGGER.warn("  source file does not exist: {}", source);
                return false;
            }

            CompoundTag tag = NbtIo.readCompressed(source.toFile());
            ChunkJS.LOGGER.info("  read NBT from file");

            // Offset block entities from source chunk to target chunk coords.
            // xPos/zPos must be updated even when the chunk has no block entities.
            ListTag importBEsRaw = tag.getList("block_entities", 10);
            int srcCX = tag.getInt("xPos");
            int srcCZ = tag.getInt("zPos");
            int dX = (chunkX - srcCX) * 16;
            int dZ = (chunkZ - srcCZ) * 16;
            if (dX != 0 || dZ != 0) {
                ChunkJS.LOGGER.info("  offsetting BEs: src=({},{}) dst=({},{}) dX={} dZ={}",
                    srcCX, srcCZ, chunkX, chunkZ, dX, dZ);
                for (int i = 0; i < importBEsRaw.size(); i++) {
                    CompoundTag beTag = importBEsRaw.getCompound(i);
                    beTag.putInt("x", beTag.getInt("x") + dX);
                    beTag.putInt("z", beTag.getInt("z") + dZ);
                }
            }
            tag.putInt("xPos", chunkX);
            tag.putInt("zPos", chunkZ);

            // Debug: dump block entities from source .nbt
            ListTag importBEs = tag.getList("block_entities", 10);
            ChunkJS.LOGGER.info("  import: {} block_entities in source tag", importBEs.size());
            for (int i = 0; i < Math.min(importBEs.size(), 5); i++) {
                CompoundTag beTag = importBEs.getCompound(i);
                ChunkJS.LOGGER.info("    be[{}]: id={} pos=({},{},{}) tag={}",
                    i,
                    beTag.getString("id"),
                    beTag.getInt("x"), beTag.getInt("y"), beTag.getInt("z"),
                    beTag);
            }
            if (importBEs.size() > 5)
                ChunkJS.LOGGER.info("    ... and {} more", importBEs.size() - 5);

            // Load chunk FIRST — gets the OLD state from disk (or generates
            // empty terrain). This ensures new BEs are only ever created via
            // level.setBlock + be.load, never via loadStatic from disk.
            ServerChunkCache cache = level.getChunkSource();
            LevelChunk target = cache.getChunk(chunkX, chunkZ, false);
            if (target == null) {
                target = cache.getChunk(chunkX, chunkZ, true);
            }
            if (target != null) {
                int minY = level.getMinBuildHeight();
                int maxY = level.getMaxBuildHeight();
                clearChunkInMemory(target, chunkX, chunkZ, minY, maxY, level);
                replaceChunkBlocks(target, chunkX, chunkZ, tag, level);
                syncBePackets(level, tag);
                ChunkJS.LOGGER.info("  import complete (mode={}) — changes take effect immediately", mode);
            } else {
                ChunkJS.LOGGER.warn("  cannot load chunk");
                return false;
            }

            // Persist the actual post-placement LevelChunk. This rebuilds heightmaps,
            // block entities and positional metadata from the state now in memory.
            CompoundTag persisted = serializeChunk(level, target);
            if (persisted == null) {
                ChunkJS.LOGGER.error("  cannot serialize imported target chunk");
                return false;
            }
            boolean written = writeChunkToDisk(level, chunkX, chunkZ, persisted);
            if (!written) return false;

            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to import chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    /** Single-chunk import spec for bulk operations. */
    public record ChunkImportSpec(int chunkX, int chunkZ, String sourcePath) {}

    /**
     * Bulk import multiple chunks using vanilla StructureTemplate patterns:
     * {@code level.setBlock()} for block placement (creates BEs naturally,
     * loads NBT immediately after each block), then BE packets for clients.
     * <p>
     * Phase 1: For every chunk — write to disk, clear memory, place blocks
     *          with NBT loaded immediately (vanilla style).
     * Phase 2: For every chunk — send BE client packets.
     * <p>
     * Separating block placement across all chunks before client sync
     * ensures that when a BE syncs to clients, neighbouring chunk blocks
     * are already in place.
     */
    public static boolean importChunks(ServerLevel level, ChunkImportSpec[] specs,
                                        boolean force, int mode) {
        int total = 0;
        int failed = 0;
        List<CompoundTag> tags = new ArrayList<>();
        List<LevelChunk> chunks = new ArrayList<>();
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight();

        ChunkJS.LOGGER.info("ChunkJS: bulk importing {} chunks (force={}, mode={})",
            specs.length, force, mode);

        // Phase 1: load chunks → clear + set blocks (BE NBT loaded inline) → write to disk
        for (ChunkImportSpec spec : specs) {
            Path source = resolveExportPath(level, spec.sourcePath);
            ChunkJS.LOGGER.info("  phase1 chunk ({},{}) from {}", spec.chunkX, spec.chunkZ, source);
            try {
                if (!Files.exists(source)) {
                    ChunkJS.LOGGER.warn("    source file does not exist, skipping");
                    failed++;
                    continue;
                }

                CompoundTag tag = NbtIo.readCompressed(source.toFile());

                // Offset block entities from source to target
                ListTag beList = tag.getList("block_entities", 10);
                int srcCX = tag.getInt("xPos");
                int srcCZ = tag.getInt("zPos");
                int dX = (spec.chunkX - srcCX) * 16;
                int dZ = (spec.chunkZ - srcCZ) * 16;
                if (dX != 0 || dZ != 0) {
                    for (int i = 0; i < beList.size(); i++) {
                        CompoundTag bt = beList.getCompound(i);
                        bt.putInt("x", bt.getInt("x") + dX);
                        bt.putInt("z", bt.getInt("z") + dZ);
                    }
                }
                tag.putInt("xPos", spec.chunkX);
                tag.putInt("zPos", spec.chunkZ);

                // Load chunk first — gets old state, avoids loadStatic on new BEs
                ServerChunkCache cache = level.getChunkSource();
                LevelChunk chunk = cache.getChunk(spec.chunkX, spec.chunkZ, false);
                if (chunk == null) {
                    chunk = cache.getChunk(spec.chunkX, spec.chunkZ, true);
                }
                if (chunk != null) {
                    clearChunkInMemory(chunk, spec.chunkX, spec.chunkZ, minY, maxY, level);
                    replaceChunkBlocks(chunk, spec.chunkX, spec.chunkZ, tag, level);
                } else {
                    ChunkJS.LOGGER.warn("    cannot load target chunk");
                    failed++;
                    continue;
                }

                CompoundTag persisted = serializeChunk(level, chunk);
                if (persisted == null
                    || !writeChunkToDisk(level, spec.chunkX, spec.chunkZ, persisted)) {
                    ChunkJS.LOGGER.warn("    failed to persist imported target chunk");
                    failed++;
                    continue;
                }
                tags.add(tag);
                chunks.add(chunk);
                total++;
            } catch (Exception e) {
                ChunkJS.LOGGER.error("    phase1 failed chunk ({},{}): {}", spec.chunkX, spec.chunkZ, e.getMessage());
                failed++;
            }
        }

        // Phase 2: send BE client packets (all chunks' blocks + BEs in place)
        ChunkJS.LOGGER.info("  phase2: syncing BE packets across {} chunks", total);
        for (int i = 0; i < total; i++) {
            if (chunks.get(i) != null) {
                syncBePackets(level, tags.get(i));
            }
        }

        ChunkJS.LOGGER.info("  bulk import complete: {} succeeded, {} failed", total, failed);
        return specs.length > 0 && failed == 0 && total == specs.length;
    }

    /**
     * Auto-select the best import mode based on chunk state:
     *  0 (fast) — no players in this dimension, or chunk beyond view distance
     *  1 (safe) — player nearby, need setBlock to avoid corruption
     *  2 (disk) — chunk not loaded in memory
     */
    private static int autoSelectMode(ServerLevel level, int chunkX, int chunkZ) {
        ServerChunkCache cache = level.getChunkSource();
        if (!cache.hasChunk(chunkX, chunkZ)) return 2;

        var players = level.players();
        if (players.isEmpty()) return 0;
        int vd = level.getServer().getPlayerList().getViewDistance();
        for (var p : players) {
            var cp = p.chunkPosition();
            if (Math.max(Math.abs(chunkX - cp.x), Math.abs(chunkZ - cp.z)) <= vd + 1)
                return 1;
        }
        return 0;
    }

    private static boolean writeChunkToDisk(ServerLevel level, int chunkX, int chunkZ,
                                             CompoundTag tag) throws Exception {
        ChunkMap chunkMap = getChunkMap(level);
        chunkMap.write(new ChunkPos(chunkX, chunkZ), tag);
        chunkMap.flushWorker();
        ChunkJS.LOGGER.info("  written and flushed through ChunkStorage/IOWorker");
        return true;
    }

    // ---- region export/import ----

    /**
     * Export a complete region file set to a destination directory.
     * The main .mca and any oversized external .mcc chunks are included.
     */
    public static boolean exportRegion(ServerLevel level, int regionX, int regionZ, String destDir) {
        ChunkJS.LOGGER.info("ChunkJS: exporting region ({}, {}) to {}", regionX, regionZ, destDir);

        try {
            Path source = resolveRegionFilePath(level, regionX, regionZ);
            if (!Files.isRegularFile(source)) {
                ChunkJS.LOGGER.warn("  region file does not exist: {}", source.toAbsolutePath());
                return false;
            }

            saveChunksInRegion(level, regionX << 5, regionZ << 5);
            getChunkMap(level).flushWorker();

            Path destDirPath = resolveExportPath(level, destDir);
            Files.createDirectories(destDirPath);
            Path dest = destDirPath.resolve(source.getFileName());

            if (source.toAbsolutePath().normalize().equals(dest.toAbsolutePath().normalize())) {
                ChunkJS.LOGGER.error("  source and destination region files are the same");
                return false;
            }

            Path stageDir = Files.createTempDirectory(destDirPath, ".chunkjs-export-");
            try {
                List<Path> sourceFiles = collectRegionFiles(
                    source.getParent(), regionX, regionZ, source.getFileName().toString());
                for (Path sourceFile : sourceFiles) {
                    Files.copy(sourceFile, stageDir.resolve(sourceFile.getFileName()),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }

                removeRegionExternalFiles(destDirPath, regionX, regionZ);
                for (Path staged : listRegularFiles(stageDir)) {
                    moveReplacing(staged, destDirPath.resolve(staged.getFileName()));
                }
                ChunkJS.LOGGER.info("  exported {} files to {}", sourceFiles.size(), destDirPath);
            } finally {
                deleteDirectoryContents(stageDir);
                Files.deleteIfExists(stageDir);
            }
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to export region ({}, {})", regionX, regionZ, e);
            return false;
        }
    }

    /**
     * Import a complete region file set from an external directory.
     */
    public static boolean importRegion(ServerLevel level, String sourcePath, int regionX, int regionZ) {
        return importRegion(level, sourcePath, regionX, regionZ, true);
    }

    /**
     * Import a region (.mca) file from an external path into the world.
     * @param force retained for API compatibility; region imports are always flushed.
     */
    public static boolean importRegion(ServerLevel level, String sourcePath,
                                        int regionX, int regionZ, boolean force) {
        ChunkJS.LOGGER.info("ChunkJS: importing region ({}, {}) from {} (force={})",
            regionX, regionZ, sourcePath, force);

        Path source = resolveInputPath(level, sourcePath);
        if (!Files.isRegularFile(source)) {
            ChunkJS.LOGGER.error("  source file does not exist: {}", source.toAbsolutePath());
            return false;
        }

        int[] sourceCoords = parseRegionCoordinates(source);
        if (sourceCoords == null) {
            ChunkJS.LOGGER.error("  source must be named r.<regionX>.<regionZ>.mca: {}", source.getFileName());
            return false;
        }
        if (sourceCoords[0] != regionX || sourceCoords[1] != regionZ) {
            ChunkJS.LOGGER.error(
                "  source region coordinates ({},{}) do not match target ({},{}); raw MCA import cannot relocate chunk internals",
                sourceCoords[0], sourceCoords[1], regionX, regionZ);
            return false;
        }

        Path targetFile = resolveRegionFilePath(level, regionX, regionZ);
        int minChunkX = regionX << 5;
        int minChunkZ = regionZ << 5;

        try {
            if (!isRegionUnloaded(level, minChunkX, minChunkZ)) {
                ChunkJS.LOGGER.error("  region is still loaded; move players away and remove force-load tickets before importing");
                return false;
            }

            getChunkMap(level).flushWorker();
            List<Path> sourceFiles = collectRegionFiles(
                source.getParent(), regionX, regionZ, source.getFileName().toString());
            validateRegionFileSet(source, sourceFiles, regionX, regionZ);

            Files.createDirectories(targetFile.getParent());
            Path stageDir = Files.createTempDirectory(targetFile.getParent(), ".chunkjs-import-");
            Path backupDir = Files.createTempDirectory(targetFile.getParent(), ".chunkjs-backup-");
            boolean committed = false;
            try {
                for (Path sourceFile : sourceFiles) {
                    Files.copy(sourceFile, stageDir.resolve(sourceFile.getFileName()),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }

                closeRegionFile(level, targetFile, regionX, regionZ);
                List<Path> oldFiles = collectRegionFiles(
                    targetFile.getParent(), regionX, regionZ, targetFile.getFileName().toString());
                for (Path oldFile : oldFiles) {
                    moveReplacing(oldFile, backupDir.resolve(oldFile.getFileName()));
                }

                try {
                    // Commit external chunks first and the MCA header last.
                    for (Path staged : listRegularFiles(stageDir)) {
                        if (!staged.getFileName().equals(source.getFileName())) {
                            moveReplacing(staged, targetFile.getParent().resolve(staged.getFileName()));
                        }
                    }
                    moveReplacing(stageDir.resolve(source.getFileName()), targetFile);
                    forceFile(targetFile);
                    committed = true;
                } catch (Exception commitError) {
                    removeRegionFileSet(targetFile.getParent(), regionX, regionZ, targetFile.getFileName().toString());
                    for (Path backup : listRegularFiles(backupDir)) {
                        moveReplacing(backup, targetFile.getParent().resolve(backup.getFileName()));
                    }
                    throw commitError;
                }
            } finally {
                deleteDirectoryContents(stageDir);
                Files.deleteIfExists(stageDir);
                if (committed) {
                    deleteDirectoryContents(backupDir);
                }
                Files.deleteIfExists(backupDir);
            }

            ChunkJS.LOGGER.info("  imported {} files; changes apply when the region loads", sourceFiles.size());
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to import region ({}, {})", regionX, regionZ, e);
            return false;
        }
    }

    // ---- region-level operations ----

    public static boolean deleteRegion(ServerLevel level, int regionX, int regionZ) {
        Path targetFile;
        try {
            targetFile = resolveRegionFilePath(level, regionX, regionZ);
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: could not resolve path for region ({}, {})",
                regionX, regionZ, e);
            return false;
        }

        ChunkJS.LOGGER.info("[1/5] target file: {}", targetFile.toAbsolutePath());

        if (!Files.exists(targetFile)) {
            ChunkJS.LOGGER.warn("[1/5] file does not exist, nothing to delete");
            return false;
        }
        ChunkJS.LOGGER.info("[1/5] file exists, proceeding");

        int minChunkX = regionX << 5;
        int minChunkZ = regionZ << 5;

        try {
            // Step 1: save loaded chunks
            int saved = saveChunksInRegion(level, minChunkX, minChunkZ);
            ChunkJS.LOGGER.info("[2/5] save complete, {} chunks flushed", saved);

            if (!isRegionUnloaded(level, minChunkX, minChunkZ)) {
                ChunkJS.LOGGER.error("[2/5] region is still loaded; move players away and remove force-load tickets before deleting");
                return false;
            }

            // Step 2: close the region file handle
            boolean closed = closeRegionFile(level, targetFile, regionX, regionZ);
            ChunkJS.LOGGER.info("[3/5] close complete, handle closed: {}", closed);

            // Step 3: delete the .mca file
            boolean deleted = Files.deleteIfExists(targetFile);
            Path backup = targetFile.resolveSibling(targetFile.getFileName() + ".old");
            Files.deleteIfExists(backup);
            ChunkJS.LOGGER.info("[4/5] delete -> {}", deleted);

            // Step 4: verify
            boolean gone = !Files.exists(targetFile);
            ChunkJS.LOGGER.info("[5/5] verify: file {} present", gone ? "NOT" : "STILL");

            return deleted;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: FAILED at some step for region ({}, {})",
                regionX, regionZ, e);
            return false;
        }
    }

    public static boolean copyRegion(ServerLevel level, String sourcePath, int regionX, int regionZ) {
        Path source = resolveExportPath(level, sourcePath);
        if (!Files.exists(source)) {
            ChunkJS.LOGGER.error("ChunkJS: source file '{}' does not exist", source.toAbsolutePath());
            return false;
        }
        Path targetFile = resolveRegionFilePath(level, regionX, regionZ);
        int minChunkX = regionX << 5;
        int minChunkZ = regionZ << 5;

        try {
            saveChunksInRegion(level, minChunkX, minChunkZ);
            if (!isRegionUnloaded(level, minChunkX, minChunkZ)) {
                ChunkJS.LOGGER.error("ChunkJS: region is still loaded; move players away and remove force-load tickets before copying");
                return false;
            }
            closeRegionFile(level, targetFile, regionX, regionZ);
            Files.copy(source, targetFile, StandardCopyOption.REPLACE_EXISTING);
            ChunkJS.LOGGER.info("ChunkJS: copied '{}' -> {}", source.getFileName(), targetFile.toAbsolutePath());
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to copy region ({}, {})", regionX, regionZ, e);
            return false;
        }
    }

    private static int[] parseRegionCoordinates(Path file) {
        Matcher matcher = REGION_FILE_NAME.matcher(file.getFileName().toString());
        if (!matcher.matches()) return null;
        return new int[]{Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))};
    }

    private static List<Path> collectRegionFiles(
            Path directory, int regionX, int regionZ, String mainFileName) throws Exception {
        List<Path> files = new ArrayList<>();
        Path main = directory.resolve(mainFileName);
        if (Files.isRegularFile(main)) files.add(main);

        if (!Files.isDirectory(directory)) return files;
        try (var stream = Files.list(directory)) {
            stream.filter(Files::isRegularFile)
                .filter(path -> {
                    String name = path.getFileName().toString();
                    if (!name.startsWith("c.") || !name.endsWith(".mcc")) return false;
                    String[] parts = name.substring(2, name.length() - 4).split("\\.");
                    if (parts.length != 2) return false;
                    try {
                        int chunkX = Integer.parseInt(parts[0]);
                        int chunkZ = Integer.parseInt(parts[1]);
                        return (chunkX >> 5) == regionX && (chunkZ >> 5) == regionZ;
                    } catch (NumberFormatException ignored) {
                        return false;
                    }
                })
                .sorted()
                .forEach(files::add);
        }
        return files;
    }

    private static List<Path> listRegularFiles(Path directory) throws Exception {
        if (!Files.isDirectory(directory)) return List.of();
        try (var stream = Files.list(directory)) {
            return stream.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static void validateRegionFileSet(
            Path source, List<Path> files, int regionX, int regionZ) throws Exception {
        if (!files.contains(source)) {
            throw new IllegalArgumentException("source MCA file is not part of its region file set");
        }
        if (Files.size(source) < 8192 || Files.size(source) % 4096 != 0) {
            throw new IllegalArgumentException("source is not a valid MCA file size");
        }
        Path probeDir = Files.createTempDirectory("chunkjs-region-check-");
        Path probe = probeDir.resolve(source.getFileName());
        try {
            Files.copy(source, probe, StandardCopyOption.REPLACE_EXISTING);
            for (Path external : files) {
                if (external.equals(source)) continue;
                Files.copy(external, probeDir.resolve(external.getFileName()),
                    StandardCopyOption.REPLACE_EXISTING);
            }
            try (RegionFile region = new RegionFile(probe, probe.getParent(), true)) {
                for (int localX = 0; localX < 32; localX++) {
                    for (int localZ = 0; localZ < 32; localZ++) {
                        ChunkPos pos = new ChunkPos((regionX << 5) + localX, (regionZ << 5) + localZ);
                        if (!region.doesChunkExist(pos)) continue;
                        try (var input = region.getChunkDataInputStream(pos)) {
                            if (input == null) throw new IOException("missing chunk stream for " + pos);
                            NbtIo.read(input);
                        }
                    }
                }
            }
        } finally {
            deleteDirectoryContents(probeDir);
            Files.deleteIfExists(probeDir);
        }
    }

    private static void forceFile(Path file) throws Exception {
        try (var channel = java.nio.channels.FileChannel.open(
                file, java.nio.file.StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private static void moveReplacing(Path source, Path target) throws Exception {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void removeRegionExternalFiles(Path directory, int regionX, int regionZ)
            throws Exception {
        if (!Files.isDirectory(directory)) return;
        try (var stream = Files.list(directory)) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                if (file.getFileName().toString().startsWith("c.")
                    && collectRegionFiles(directory, regionX, regionZ, "").contains(file)) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private static void removeRegionFileSet(
            Path directory, int regionX, int regionZ, String mainFileName) throws Exception {
        for (Path file : collectRegionFiles(directory, regionX, regionZ, mainFileName)) {
            Files.deleteIfExists(file);
        }
        Files.deleteIfExists(directory.resolve(mainFileName));
    }

    private static void deleteDirectoryContents(Path directory) throws Exception {
        if (!Files.isDirectory(directory)) return;
        try (var stream = Files.list(directory)) {
            for (Path child : stream.toList()) {
                if (Files.isDirectory(child)) deleteDirectoryContents(child);
                Files.deleteIfExists(child);
            }
        }
    }

    // ---- step 1: save loaded chunks ----

    private static int saveChunksInRegion(ServerLevel level, int minChunkX, int minChunkZ) {
        ServerChunkCache cache = level.getChunkSource();
        int saved = 0;
        int loaded = 0;

        for (int cx = minChunkX; cx < minChunkX + 32; cx++) {
            for (int cz = minChunkZ; cz < minChunkZ + 32; cz++) {
                if (cache.hasChunk(cx, cz)) {
                    loaded++;
                    LevelChunk chunk = cache.getChunk(cx, cz, false);
                    if (chunk != null) {
                        chunk.setUnsaved(true);
                        saved++;
                    }
                }
            }
        }

        ChunkJS.LOGGER.info("  save: {} loaded, {} marked dirty", loaded, saved);
        level.save(null, true, false);
        return saved;
    }

    private static boolean isRegionUnloaded(ServerLevel level, int minChunkX, int minChunkZ) {
        ServerChunkCache cache = level.getChunkSource();
        int loaded = 0;
        for (int cx = minChunkX; cx < minChunkX + 32; cx++) {
            for (int cz = minChunkZ; cz < minChunkZ + 32; cz++) {
                if (cache.hasChunk(cx, cz)) loaded++;
            }
        }
        if (loaded > 0) {
            ChunkJS.LOGGER.warn("  region contains {} loaded chunks", loaded);
        }
        return loaded == 0;
    }

    private static ChunkMap getChunkMap(ServerLevel level) throws Exception {
        if (chunkMapField == null) {
            chunkMapField = ReflectionHelper.findFieldByType(
                level.getChunkSource().getClass(), ChunkMap.class);
            if (chunkMapField == null) {
                try {
                    chunkMapField = ReflectionHelper.findField(
                        ServerChunkCache.class, "chunkMap");
                } catch (RuntimeException e) {
                    throw new RuntimeException(
                        "Cannot find ChunkMap field in ServerChunkCache hierarchy", e);
                }
            }
        }
        return (ChunkMap) chunkMapField.get(level.getChunkSource());
    }

    // ---- step 3: close RegionFile handle ----

    private static boolean closeRegionFile(ServerLevel level, Path targetFile, int regionX, int regionZ)
            throws Exception {
        RegionFileStorage regionStorage = getRegionFileStorage(level);
        if (regionStorage == null) {
            ChunkJS.LOGGER.warn("  close: RegionFileStorage not accessible");
            return false;
        }

        Map<?, RegionFile> cache = getRegionCache(regionStorage);
        if (cache == null) {
            ChunkJS.LOGGER.warn("  close: region cache not accessible");
            return false;
        }

        // Cache key is ChunkPos.asLong(regionX, regionZ) — two ints packed into a Long
        long cacheKey = ChunkPos.asLong(regionX, regionZ);
        ChunkJS.LOGGER.info("  close: cache has {} entries, looking for key {}",
            cache.size(), cacheKey);

        RegionFile rf = cache.get(cacheKey);
        if (rf != null) {
            rf.close();
            cache.remove(cacheKey);
            ChunkJS.LOGGER.info("  close: closed and removed -> {}", targetFile.getFileName());
            return true;
        }

        ChunkJS.LOGGER.info("  close: handle not in cache (key {})", cacheKey);
        return false;
    }

    private static RegionFileStorage getRegionFileStorage(ServerLevel level) throws Exception {
        ChunkMap chunkMap = getChunkMap(level);
        Class<?> chunkMapClass = chunkMap.getClass();

        if (regionStorageField != null) {
            return (RegionFileStorage) regionStorageField.get(chunkMap);
        }

        // Try 1: direct type-based lookup
        regionStorageField = ReflectionHelper.findFieldByType(
            chunkMapClass, RegionFileStorage.class);
        if (regionStorageField == null) {
            regionStorageField = ReflectionHelper.findFieldByType(
                chunkMapClass.getSuperclass(), RegionFileStorage.class);
        }

        // Try 2: name-based lookup
        if (regionStorageField == null) {
            for (String name : new String[]{"regionFileStorage", "storage", "chunkStorage"}) {
                try {
                    regionStorageField = ReflectionHelper.findField(ChunkMap.class, name);
                    break;
                } catch (RuntimeException ignored) {
                }
            }
        }
        if (regionStorageField == null) {
            for (String name : new String[]{"regionFileStorage", "storage"}) {
                try {
                    regionStorageField = ReflectionHelper.findField(
                        chunkMapClass.getSuperclass(), name);
                    break;
                } catch (RuntimeException ignored) {
                }
            }
        }
        if (regionStorageField != null) {
            return (RegionFileStorage) regionStorageField.get(chunkMap);
        }

        // Try 3: ChunkMap -> IOWorker -> RegionFileStorage (MCP name-based)
        for (String workerName : new String[]{"worker", "ioWorker", "chunkWorker"}) {
            try {
                Field workerField = ReflectionHelper.findField(chunkMapClass, workerName);
                Object worker = workerField.get(chunkMap);
                if (worker != null) {
                    Field nestedField = ReflectionHelper.findFieldByType(
                        worker.getClass(), RegionFileStorage.class);
                    if (nestedField == null) {
                        nestedField = ReflectionHelper.findFieldByType(
                            worker.getClass().getSuperclass(), RegionFileStorage.class);
                    }
                    if (nestedField != null) {
                        return (RegionFileStorage) nestedField.get(worker);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        // Try 4: keyword-based search for I/O-related fields
        Field ioField = ReflectionHelper.findFieldByTypeKeyword(
            chunkMapClass, "IO", "Worker", "Storage", "Handler", "Region");
        if (ioField != null) {
            try {
                Object ioObj = ioField.get(chunkMap);
                if (ioObj instanceof RegionFileStorage rfs) {
                    return rfs;
                }
                if (ioObj != null) {
                    Field nested = ReflectionHelper.findFieldByType(
                        ioObj.getClass(), RegionFileStorage.class);
                    if (nested != null) {
                        return (RegionFileStorage) nested.get(ioObj);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        // Last resort: dump fields for diagnostics
        ChunkJS.LOGGER.warn("  close: RegionFileStorage NOT FOUND. Dumping ChunkMap/ChunkStorage fields:");
        for (String line : ReflectionHelper.dumpFields(chunkMapClass)) {
            ChunkJS.LOGGER.warn("    {}", line);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, RegionFile> getRegionCache(RegionFileStorage storage) throws Exception {
        if (regionCacheField == null) {
            regionCacheField = ReflectionHelper.findFieldByType(
                storage.getClass(), Map.class, RegionFile.class);
            if (regionCacheField == null) {
                try {
                    regionCacheField = ReflectionHelper.findField(
                        RegionFileStorage.class, "regionCache");
                } catch (RuntimeException ignored) {
                }
            }
        }
        if (regionCacheField == null) return null;
        return (Map<?, RegionFile>) regionCacheField.get(storage);
    }

    // ---- utilities ----

    private static Path resolveRegionFilePath(ServerLevel level, int rx, int rz) {
        Path dimensionPath = resolveDimensionPath(level);
        return dimensionPath.resolve("region")
            .resolve(String.format("r.%d.%d.mca", rx, rz));
    }

    private static Path resolveDimensionPath(ServerLevel level) {
        try {
            Field storageSourceField = ReflectionHelper.findFieldByType(
                level.getServer().getClass(), LevelStorageSource.class);
            if (storageSourceField == null) {
                storageSourceField = ReflectionHelper.findFieldInHierarchy(
                    level.getServer().getClass(), "storageSource");
            }
            if (storageSourceField != null) {
                var storageSource = storageSourceField.get(level.getServer());
                var method = storageSource.getClass()
                    .getMethod("getDimensionPath", ResourceKey.class);
                Object result = method.invoke(storageSource, level.dimension());
                if (result instanceof Path p) {
                    return p;
                }
            }
        } catch (Exception e) {
            ChunkJS.LOGGER.warn("ChunkJS: reflection failed for dimension path, using fallback", e);
        }

        Path worldDir = level.getServer().getWorldPath(LevelResource.ROOT);
        String dimPath = level.dimension().location().toString();

        return switch (dimPath) {
            case "minecraft:overworld" -> worldDir;
            case "minecraft:the_nether" -> worldDir.resolve("DIM-1");
            case "minecraft:the_end" -> worldDir.resolve("DIM1");
            default -> worldDir.resolve("dimensions")
                .resolve(level.dimension().location().getNamespace())
                .resolve(level.dimension().location().getPath());
        };
    }

}
