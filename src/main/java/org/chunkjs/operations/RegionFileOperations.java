package org.chunkjs.operations;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
//? if >=1.21 {
/*import net.minecraft.nbt.NbtAccounter;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
*///?}
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import org.chunkjs.ChunkJS;
import org.chunkjs.reflection.ReflectionHelper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-side chunk and MCA region file operations exposed to KubeJS scripts
 * through {@link org.chunkjs.wrapper.ChunkJSWrapper}.
 */
public class RegionFileOperations {

    /** Flags matching vanilla StructureTemplate: client sync + suppress drops. */
    private static final int SET_BLOCK_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS;

    private static final Pattern REGION_FILE_NAME =
        Pattern.compile("^r\\.(-?\\d+)\\.(-?\\d+)\\.mca$");
    private static final Pattern EXTERNAL_CHUNK_NAME =
        Pattern.compile("^c\\.(-?\\d+)\\.(-?\\d+)\\.mcc$");

    private static Field chunkMapField;
    private static Field regionStorageField;
    private static Field regionCacheField;
    private static final Map<ResourceKey<Level>, Path> DIMENSION_PATHS = new ConcurrentHashMap<>();

    // ---- chunk operations ----

    /**
     * Delete a single chunk from its region file by clearing its entry.
     * The chunk will regenerate fresh terrain when next loaded.
     * If the chunk is currently loaded, its in-memory copy is emptied as well
     * so clients see the result immediately.
     */
    public static boolean deleteChunk(ServerLevel level, int chunkX, int chunkZ) {
        ChunkJS.LOGGER.info("ChunkJS: deleting chunk ({}, {}) in region ({}, {})",
            chunkX, chunkZ, chunkX >> 5, chunkZ >> 5);
        try {
            ChunkPos pos = new ChunkPos(chunkX, chunkZ);
            ChunkMap chunkMap = getChunkMap(level);
            chunkMap.write(pos, null);
            chunkMap.flushWorker();

            LevelChunk chunk = getLoadedChunk(level, chunkX, chunkZ);
            if (chunk != null) {
                clearChunkInMemory(chunk, chunkX, chunkZ, level);
                // The emptied chunk stays in memory for clients, but must not be
                // written back to disk by the next autosave or unload save.
                chunk.setUnsaved(false);
            }
            // A chunk that is loaded or still in the unload pipeline can be saved
            // again later (unload save / autosave / ticking fluid updates). Watch
            // it and re-apply the disk delete once the chunk map has let go of it.
            if (chunk != null || isUnloadPending(chunkMap, pos.toLong())) {
                deferDelete(level, pos.toLong());
                ChunkJS.LOGGER.debug("ChunkJS: chunk ({}, {}) is loaded or unloading; disk delete will be re-applied",
                    chunkX, chunkZ);
            }
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to delete chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    // ---- deferred deletes (chunk unload saves can rewrite a deleted chunk) ----

    private static final class DeferredDelete {
        final net.minecraft.server.MinecraftServer server;
        final ResourceKey<Level> dimension;
        final long pos;
        int ticks;

        DeferredDelete(net.minecraft.server.MinecraftServer server, ResourceKey<Level> dimension, long pos) {
            this.server = server;
            this.dimension = dimension;
            this.pos = pos;
        }
    }

    private static final List<DeferredDelete> DEFERRED_DELETES = new ArrayList<>();

    private static void deferDelete(ServerLevel level, long pos) {
        synchronized (DEFERRED_DELETES) {
            for (DeferredDelete pending : DEFERRED_DELETES) {
                if (pending.pos == pos && pending.dimension.equals(level.dimension())
                        && pending.server == level.getServer()) {
                    pending.ticks = 0;
                    return;
                }
            }
            DEFERRED_DELETES.add(new DeferredDelete(level.getServer(), level.dimension(), pos));
        }
    }

    /** True when the chunk sits in the chunk map's unload pipeline (toDrop / pendingUnloads). */
    private static boolean isUnloadPending(ChunkMap chunkMap, long pos) {
        try {
            Field pendingField = ReflectionHelper.findFieldInHierarchy(ChunkMap.class, "pendingUnloads");
            if (pendingField != null) {
                Object pending = pendingField.get(chunkMap);
                if (pending instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> unloads) {
                    if (unloads.containsKey(pos)) return true;
                } else if (pending instanceof Map<?, ?> unloads && unloads.containsKey(pos)) {
                    return true;
                }
            }
            Field dropField = ReflectionHelper.findFieldInHierarchy(ChunkMap.class, "toDrop");
            if (dropField != null) {
                Object drop = dropField.get(chunkMap);
                if (drop instanceof it.unimi.dsi.fastutil.longs.LongSet toDrop && toDrop.contains(pos)) {
                    return true;
                }
            }
        } catch (Exception e) {
            ChunkJS.LOGGER.debug("ChunkJS: failed to inspect pending unloads: {}", e.toString());
        }
        return false;
    }

    /** Give up waiting for a loaded/ticking chunk to unload after this many ticks. */
    private static final int MAX_DEFERRED_TICKS = 12000;

    /**
     * Called every server tick. Re-applies deletions for chunks that were loaded
     * (or still saving during unload) when {@link #deleteChunk} ran, as soon as
     * the chunk map has let go of the chunk — so a late save cannot resurrect a
     * deleted chunk.
     */
    public static void processDeferredDeletes(net.minecraft.server.MinecraftServer server) {
        if (DEFERRED_DELETES.isEmpty()) return;
        synchronized (DEFERRED_DELETES) {
            var iterator = DEFERRED_DELETES.iterator();
            while (iterator.hasNext()) {
                DeferredDelete pending = iterator.next();
                if (pending.server != server) continue;
                pending.ticks++;
                ServerLevel level = server.getLevel(pending.dimension);
                if (level == null) {
                    if (pending.ticks > 400) iterator.remove();
                    continue;
                }
                int chunkX = ChunkPos.getX(pending.pos);
                int chunkZ = ChunkPos.getZ(pending.pos);
                try {
                    ChunkMap chunkMap = getChunkMap(level);
                    LevelChunk loaded = getLoadedChunk(level, chunkX, chunkZ);
                    if (loaded != null) {
                        // Keep the emptied chunk from being marked dirty while it waits to unload.
                        loaded.setUnsaved(false);
                    }
                    boolean pendingUnload = isUnloadPending(chunkMap, pending.pos);
                    boolean expired = pending.ticks > MAX_DEFERRED_TICKS;
                    if ((loaded != null || pendingUnload) && !expired) continue;

                    chunkMap.write(new ChunkPos(chunkX, chunkZ), null);
                    chunkMap.flushWorker();
                    iterator.remove();
                    ChunkJS.LOGGER.debug("ChunkJS: deferred delete applied for chunk ({}, {}) in {}",
                        chunkX, chunkZ, pending.dimension.location());
                } catch (Exception e) {
                    ChunkJS.LOGGER.debug("ChunkJS: deferred delete failed: {}", e.toString());
                    iterator.remove();
                }
            }
        }
    }

    /**
     * Serialize an in-memory chunk to NBT using the vanilla chunk serializer.
     */
    private static CompoundTag serializeChunk(ServerLevel level, LevelChunk chunk) {
        try {
            return ChunkSerializer.write(level, chunk);
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to serialize chunk: {}", e.toString());
            return null;
        }
    }

    /**
     * Replace every non-air block of a chunk with air using
     * {@link ServerLevel#setBlock} so the vanilla pipeline removes block entities
     * and suppresses drops. Only non-empty sections are visited.
     */
    private static int clearChunkInMemory(LevelChunk chunk, int chunkX, int chunkZ, ServerLevel level) {
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        BlockState air = Blocks.AIR.defaultBlockState();
        int minSectionY = level.getMinBuildHeight() >> 4;
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;
        int cleared = 0;

        LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection section = sections[i];
            if (section == null || section.hasOnlyAir()) continue;
            int baseY = (minSectionY + i) << 4;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (section.getBlockState(x, y, z).isAir()) continue;
                        mpos.set(baseX + x, baseY + y, baseZ + z);
                        level.setBlock(mpos, air, SET_BLOCK_FLAGS);
                        cleared++;
                    }
                }
            }
        }

        chunk.setUnsaved(false);
        ChunkJS.LOGGER.debug("ChunkJS: cleared {} blocks in memory for chunk ({}, {})", cleared, chunkX, chunkZ);
        return cleared;
    }

    /**
     * Place the non-air blocks of chunk NBT using {@link ServerLevel#setBlock}
     * and load block entity NBT right after each block, matching vanilla
     * {@code StructureTemplate.placeInWorld}.
     *
     * @return number of blocks placed.
     */
    private static int replaceChunkBlocks(LevelChunk chunk, int chunkX, int chunkZ,
                                           CompoundTag tag, ServerLevel level) {
        ListTag sectionsTag = tag.getList("sections", 10);
        int totalSet = 0;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;

        Map<Long, CompoundTag> beMap = collectBlockEntityTags(tag);
        HolderGetter<Block> blockGetter = level.holderLookup(Registries.BLOCK);
        int beLoaded = 0;

        for (int si = 0; si < sectionsTag.size(); si++) {
            CompoundTag sectionTag = sectionsTag.getCompound(si);
            int baseY = sectionTag.getByte("Y") << 4;

            CompoundTag blockStates = sectionTag.getCompound("block_states");
            if (blockStates.isEmpty()) continue;

            ListTag paletteList = blockStates.getList("palette", 10);
            if (paletteList.isEmpty()) continue;

            List<BlockState> palette = new ArrayList<>(paletteList.size());
            for (int j = 0; j < paletteList.size(); j++) {
                palette.add(readBlockState(blockGetter, paletteList.getCompound(j)));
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
                            beLoaded += loadBeIfPresent(level, beMap, mpos);
                        }
                continue;
            }

            int bits = palette.size() <= 1 ? 4
                : Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
            int perLong = 64 / bits;
            long mask = (1L << bits) - 1;
            if (data.length == 0) continue;

            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        int idx = y * 256 + z * 16 + x;
                        int longIndex = idx / perLong;
                        if (longIndex >= data.length) continue;
                        int val = (int) ((data[longIndex] >>> ((idx % perLong) * bits)) & mask);
                        if (val < 0 || val >= palette.size()) continue;
                        BlockState state = palette.get(val);
                        if (state.isAir()) continue;
                        mpos.set(baseX + x, baseY + y, baseZ + z);
                        level.setBlock(mpos, state, SET_BLOCK_FLAGS);
                        totalSet++;
                        beLoaded += loadBeIfPresent(level, beMap, mpos);
                    }
        }

        chunk.setUnsaved(true);
        ChunkJS.LOGGER.info("ChunkJS: placed {} blocks, {} block entities for chunk ({}, {})",
            totalSet, beLoaded, chunkX, chunkZ);
        return totalSet;
    }

    /** Read a palette entry, falling back to air if the block id is unknown. */
    private static BlockState readBlockState(HolderGetter<Block> blockGetter, CompoundTag paletteTag) {
        try {
            return NbtUtils.readBlockState(blockGetter, paletteTag);
        } catch (Exception e) {
            ChunkJS.LOGGER.warn("ChunkJS: unknown block state in palette {}: {}",
                paletteTag.getString("Name"), e.getMessage());
            return Blocks.AIR.defaultBlockState();
        }
    }

    /** Build a lookup map of block entity NBT keyed by {@link BlockPos#asLong}. */
    private static Map<Long, CompoundTag> collectBlockEntityTags(CompoundTag chunkTag) {
        ListTag blockEntities = chunkTag.getList("block_entities", 10);
        Map<Long, CompoundTag> beMap = new HashMap<>(blockEntities.size());
        for (int i = 0; i < blockEntities.size(); i++) {
            CompoundTag beTag = blockEntities.getCompound(i);
            beMap.put(BlockPos.asLong(beTag.getInt("x"), beTag.getInt("y"), beTag.getInt("z")), beTag);
        }
        return beMap;
    }

    /** Load NBT into the block entity at {@code mpos} if one is listed in {@code beMap}. */
    private static int loadBeIfPresent(ServerLevel level, Map<Long, CompoundTag> beMap,
                                       BlockPos.MutableBlockPos mpos) {
        CompoundTag beTag = beMap.get(mpos.asLong());
        if (beTag == null) return 0;

        BlockEntity be = level.getBlockEntity(mpos);
        if (be == null) return 0;

//? if >=1.21 {
        /*be.loadWithComponents(beTag, level.registryAccess());
*///?} else {
        be.load(beTag);
//?}
        be.setChanged();
        return 1;
    }

    /**
     * Send client block entity data packets for all block entities of a chunk.
     * Called after all blocks and NBT are in place.
     */
    private static void syncBePackets(ServerLevel level, CompoundTag tag, int chunkX, int chunkZ) {
        ListTag blockEntities = tag.getList("block_entities", 10);
        if (blockEntities.isEmpty()) return;

        var players = level.getChunkSource().chunkMap.getPlayers(new ChunkPos(chunkX, chunkZ), false);
        if (players.isEmpty()) return;

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        int sent = 0;
        for (int i = 0; i < blockEntities.size(); i++) {
            CompoundTag beTag = blockEntities.getCompound(i);
            mpos.set(beTag.getInt("x"), beTag.getInt("y"), beTag.getInt("z"));
            BlockEntity be = level.getBlockEntity(mpos);
            if (be == null) continue;
            var packet = ClientboundBlockEntityDataPacket.create(be);
            for (var player : players) {
                player.connection.send(packet);
            }
            sent++;
        }
        ChunkJS.LOGGER.debug("ChunkJS: sent {} block entity packets to {} players", sent, players.size());
    }

    /**
     * Remove all dropped item entities inside the chunk's bounds.
     */
    public static boolean clearDroppedItems(ServerLevel level, int chunkX, int chunkZ) {
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight();
        AABB area = new AABB(
            chunkX * 16.0, minY, chunkZ * 16.0,
            chunkX * 16.0 + 16.0, maxY, chunkZ * 16.0 + 16.0
        );
        var items = level.getEntitiesOfClass(ItemEntity.class, area);
        for (var item : items) {
            item.discard();
        }
        ChunkJS.LOGGER.info("ChunkJS: removed {} dropped items in chunk ({}, {})", items.size(), chunkX, chunkZ);
        return true;
    }

    // ---- path utilities ----

    /**
     * Resolve a user-supplied path. Relative paths are resolved against
     * {@code <gameDir>/config/chunkjs/}.
     */
    private static Path resolveUserPath(ServerLevel level, String userPath, boolean createParent) {
        Path p = Path.of(userPath);
        if (!p.isAbsolute()) {
//? if >=1.21 {
            /*Path base = level.getServer().getServerDirectory()
                .resolve("config").resolve("chunkjs");
*///?} else {
            Path base = level.getServer().getServerDirectory().toPath()
                .resolve("config").resolve("chunkjs");
//?}
            p = base.resolve(userPath).toAbsolutePath();
        }
        p = p.normalize();
        if (createParent) {
            try {
                Path parent = p.getParent();
                if (parent != null) Files.createDirectories(parent);
            } catch (Exception ignored) {
            }
        }
        return p;
    }

    static Path resolveExportPath(ServerLevel level, String userPath) {
        return resolveUserPath(level, userPath, true);
    }

    static Path resolveInputPath(ServerLevel level, String userPath) {
        return resolveUserPath(level, userPath, false);
    }

    // ---- chunk export/import ----

    /**
     * Export a single chunk as a compressed NBT file.
     * Loaded chunks are serialized from memory; unloaded chunks are read from disk.
     */
    public static boolean exportChunk(ServerLevel level, int chunkX, int chunkZ, String destPath) {
        Path outFile = resolveExportPath(level, destPath);
        ChunkJS.LOGGER.info("ChunkJS: exporting chunk ({}, {}) to {}", chunkX, chunkZ, outFile);
        try {
            CompoundTag tag = null;

            LevelChunk chunk = getLoadedChunk(level, chunkX, chunkZ);
            if (chunk != null) {
                tag = serializeChunk(level, chunk);
            }
            if (tag == null) {
                tag = getChunkMap(level).read(new ChunkPos(chunkX, chunkZ)).join().orElse(null);
            }
            if (tag == null) {
                ChunkJS.LOGGER.warn("ChunkJS: chunk ({}, {}) not loaded and not on disk", chunkX, chunkZ);
                return false;
            }

            try (var out = Files.newOutputStream(outFile)) {
                NbtIo.writeCompressed(tag, out);
            }
            ChunkJS.LOGGER.debug("ChunkJS: exported {} block entities", tag.getList("block_entities", 10).size());
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to export chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    /** Import a chunk from a compressed NBT file using the default options. */
    public static boolean importChunk(ServerLevel level, int chunkX, int chunkZ, String sourcePath) {
        return importChunk(level, chunkX, chunkZ, sourcePath, true, -1);
    }

    /** Import a chunk from a compressed NBT file. */
    public static boolean importChunk(ServerLevel level, int chunkX, int chunkZ,
                                       String sourcePath, boolean force) {
        return importChunk(level, chunkX, chunkZ, sourcePath, force, -1);
    }

    /**
     * Import a chunk from a compressed NBT file. The target chunk is loaded,
     * cleared, rebuilt with {@link ServerLevel#setBlock} and block entity NBT,
     * then written back to disk.
     *
     * @param force retained for API compatibility — the chunk is always replaced
     * @param mode  retained for API compatibility — ignored
     */
    public static boolean importChunk(ServerLevel level, int chunkX, int chunkZ,
                                       String sourcePath, boolean force, int mode) {
        Path source = resolveInputPath(level, sourcePath);
        ChunkJS.LOGGER.info("ChunkJS: importing chunk ({}, {}) from {}", chunkX, chunkZ, source);
        try {
            if (!Files.isRegularFile(source)) {
                ChunkJS.LOGGER.warn("ChunkJS: source file does not exist: {}", source);
                return false;
            }

            CompoundTag tag = readChunkTag(source);
            relocateChunkTag(tag, chunkX, chunkZ);

            LevelChunk target = loadChunk(level, chunkX, chunkZ);
            if (target == null) {
                ChunkJS.LOGGER.warn("ChunkJS: cannot load target chunk ({}, {})", chunkX, chunkZ);
                return false;
            }

            clearChunkInMemory(target, chunkX, chunkZ, level);
            replaceChunkBlocks(target, chunkX, chunkZ, tag, level);
            syncBePackets(level, tag, chunkX, chunkZ);
            return persistChunk(level, target, chunkX, chunkZ);
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to import chunk ({}, {})", chunkX, chunkZ, e);
            return false;
        }
    }

    /** Single-chunk import spec for bulk operations. */
    public record ChunkImportSpec(int chunkX, int chunkZ, String sourcePath) {}

    /**
     * Bulk import multiple chunks.
     * <p>
     * Phase 1: for every chunk — read NBT, load the target chunk, clear it,
     * place blocks with block entity NBT, and persist it.
     * Phase 2: for every chunk — send block entity packets to clients, so that
     * neighbouring chunks are already in place when a block entity syncs.
     */
    public static boolean importChunks(ServerLevel level, ChunkImportSpec[] specs,
                                        boolean force, int mode) {
        int total = 0;
        int failed = 0;
        List<CompoundTag> tags = new ArrayList<>(specs.length);
        List<ChunkImportSpec> imported = new ArrayList<>(specs.length);

        ChunkJS.LOGGER.info("ChunkJS: bulk importing {} chunks", specs.length);

        // Phase 1: load chunks → clear + place blocks (BE NBT loaded inline) → write to disk
        for (ChunkImportSpec spec : specs) {
            Path source = resolveInputPath(level, spec.sourcePath);
            try {
                if (!Files.isRegularFile(source)) {
                    ChunkJS.LOGGER.warn("ChunkJS: source file does not exist, skipping ({},{}): {}",
                        spec.chunkX, spec.chunkZ, source);
                    failed++;
                    continue;
                }

                CompoundTag tag = readChunkTag(source);
                relocateChunkTag(tag, spec.chunkX, spec.chunkZ);

                LevelChunk chunk = loadChunk(level, spec.chunkX, spec.chunkZ);
                if (chunk == null) {
                    ChunkJS.LOGGER.warn("ChunkJS: cannot load target chunk ({},{})", spec.chunkX, spec.chunkZ);
                    failed++;
                    continue;
                }

                clearChunkInMemory(chunk, spec.chunkX, spec.chunkZ, level);
                replaceChunkBlocks(chunk, spec.chunkX, spec.chunkZ, tag, level);
                if (!persistChunk(level, chunk, spec.chunkX, spec.chunkZ)) {
                    failed++;
                    continue;
                }
                tags.add(tag);
                imported.add(spec);
                total++;
            } catch (Exception e) {
                ChunkJS.LOGGER.error("ChunkJS: failed to import chunk ({},{}): {}",
                    spec.chunkX, spec.chunkZ, e.toString());
                failed++;
            }
        }

        // Phase 2: send BE client packets (all chunks' blocks + BEs in place)
        for (int i = 0; i < imported.size(); i++) {
            ChunkImportSpec spec = imported.get(i);
            syncBePackets(level, tags.get(i), spec.chunkX, spec.chunkZ);
        }

        ChunkJS.LOGGER.info("ChunkJS: bulk import complete: {} succeeded, {} failed", total, failed);
        return specs.length > 0 && failed == 0 && total == specs.length;
    }

    private static CompoundTag readChunkTag(Path source) throws Exception {
        try (var in = Files.newInputStream(source)) {
//? if >=1.21 {
            /*return NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
*///?} else {
            return NbtIo.readCompressed(in);
//?}
        }
    }

    /** Returns the chunk if it is already loaded, otherwise {@code null}. */
    static LevelChunk getLoadedChunk(ServerLevel level, int chunkX, int chunkZ) {
        ServerChunkCache cache = level.getChunkSource();
//? if >=1.21 {
        /*return cache.getChunkNow(chunkX, chunkZ);
*///?} else {
        return cache.getChunk(chunkX, chunkZ, false);
//?}
    }

    /** Returns the chunk, loading (or generating) it from disk when necessary. */
    private static LevelChunk loadChunk(ServerLevel level, int chunkX, int chunkZ) {
        LevelChunk loaded = getLoadedChunk(level, chunkX, chunkZ);
        if (loaded != null) {
            return loaded;
        }
//? if >=1.21 {
        /*ChunkAccess access = level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
        return access instanceof LevelChunk chunk ? chunk : null;
*///?} else {
        return level.getChunkSource().getChunk(chunkX, chunkZ, true);
//?}
    }

    /** Rewrite chunk coordinates and shift block entity positions to the target chunk. */
    private static void relocateChunkTag(CompoundTag tag, int chunkX, int chunkZ) {
        ListTag beList = tag.getList("block_entities", 10);
        int srcCX = tag.getInt("xPos");
        int srcCZ = tag.getInt("zPos");
        int dX = (chunkX - srcCX) * 16;
        int dZ = (chunkZ - srcCZ) * 16;
        if (dX != 0 || dZ != 0) {
            for (int i = 0; i < beList.size(); i++) {
                CompoundTag beTag = beList.getCompound(i);
                beTag.putInt("x", beTag.getInt("x") + dX);
                beTag.putInt("z", beTag.getInt("z") + dZ);
            }
        }
        tag.putInt("xPos", chunkX);
        tag.putInt("zPos", chunkZ);
    }

    /** Serialize the chunk's current in-memory state and write it through the vanilla I/O worker. */
    private static boolean persistChunk(ServerLevel level, LevelChunk chunk, int chunkX, int chunkZ) {
        CompoundTag persisted = serializeChunk(level, chunk);
        if (persisted == null) {
            ChunkJS.LOGGER.error("ChunkJS: failed to serialize chunk ({},{})", chunkX, chunkZ);
            return false;
        }
        try {
            ChunkMap chunkMap = getChunkMap(level);
            chunkMap.write(new ChunkPos(chunkX, chunkZ), persisted);
            chunkMap.flushWorker();
            chunk.setUnsaved(false);
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to write chunk ({},{})", chunkX, chunkZ, e);
            return false;
        }
    }

    // ---- region export/import ----

    /**
     * Export a complete region file set (the .mca file plus any external .mcc
     * chunk files of the region) to a destination directory.
     */
    public static boolean exportRegion(ServerLevel level, int regionX, int regionZ, String destDir) {
        ChunkJS.LOGGER.info("ChunkJS: exporting region ({}, {}) to {}", regionX, regionZ, destDir);
        try {
            Path source = resolveRegionFilePath(level, regionX, regionZ);
            if (!Files.isRegularFile(source)) {
                ChunkJS.LOGGER.warn("ChunkJS: region file does not exist: {}", source.toAbsolutePath());
                return false;
            }

            saveChunksInRegion(level, regionX << 5, regionZ << 5);
            getChunkMap(level).flushWorker();

            Path destDirPath = resolveExportPath(level, destDir);
            Files.createDirectories(destDirPath);
            Path dest = destDirPath.resolve(source.getFileName());
            if (source.toAbsolutePath().normalize().equals(dest.toAbsolutePath().normalize())) {
                ChunkJS.LOGGER.error("ChunkJS: source and destination region files are the same");
                return false;
            }

            List<Path> sourceFiles = collectRegionFiles(
                source.getParent(), regionX, regionZ, source.getFileName().toString());
            Path stageDir = Files.createTempDirectory(destDirPath, ".chunkjs-export-");
            try {
                for (Path sourceFile : sourceFiles) {
                    Files.copy(sourceFile, stageDir.resolve(sourceFile.getFileName()),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }
                removeRegionExternalFiles(destDirPath, regionX, regionZ);
                for (Path staged : listRegularFiles(stageDir)) {
                    moveReplacing(staged, destDirPath.resolve(staged.getFileName()));
                }
            } finally {
                deleteDirectoryContents(stageDir);
                Files.deleteIfExists(stageDir);
            }
            ChunkJS.LOGGER.info("ChunkJS: exported {} files to {}", sourceFiles.size(), destDirPath);
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to export region ({}, {})", regionX, regionZ, e);
            return false;
        }
    }

    /** Import a complete region file set from an external directory. */
    public static boolean importRegion(ServerLevel level, String sourcePath, int regionX, int regionZ) {
        return importRegion(level, sourcePath, regionX, regionZ, true);
    }

    /**
     * Replace a region file set with the one named by {@code sourcePath}.
     *
     * @param force retained for API compatibility; region imports are always flushed
     */
    public static boolean importRegion(ServerLevel level, String sourcePath,
                                        int regionX, int regionZ, boolean force) {
        ChunkJS.LOGGER.info("ChunkJS: importing region ({}, {}) from {}", regionX, regionZ, sourcePath);

        Path source = resolveInputPath(level, sourcePath);
        String mismatch = validateRegionSource(source, regionX, regionZ);
        if (mismatch != null) {
            ChunkJS.LOGGER.error("ChunkJS: {}", mismatch);
            return false;
        }

        try {
            if (!isRegionUnloaded(level, regionX << 5, regionZ << 5)) {
                ChunkJS.LOGGER.error("ChunkJS: region is still loaded; move players away and remove force-load tickets before importing");
                return false;
            }
            int files = replaceRegionFileSet(level, source, regionX, regionZ);
            ChunkJS.LOGGER.info("ChunkJS: imported {} files; changes apply when the region loads", files);
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to import region ({}, {})", regionX, regionZ, e);
            return false;
        }
    }

    /**
     * Copy a region file set from an external path over an existing region.
     * The source file name must match the target region coordinates.
     */
    public static boolean copyRegion(ServerLevel level, String sourcePath, int regionX, int regionZ) {
        ChunkJS.LOGGER.info("ChunkJS: copying region ({}, {}) from {}", regionX, regionZ, sourcePath);

        Path source = resolveInputPath(level, sourcePath);
        String mismatch = validateRegionSource(source, regionX, regionZ);
        if (mismatch != null) {
            ChunkJS.LOGGER.error("ChunkJS: {}", mismatch);
            return false;
        }

        try {
            if (!isRegionUnloaded(level, regionX << 5, regionZ << 5)) {
                ChunkJS.LOGGER.error("ChunkJS: region is still loaded; move players away and remove force-load tickets before copying");
                return false;
            }
            int files = replaceRegionFileSet(level, source, regionX, regionZ);
            ChunkJS.LOGGER.info("ChunkJS: copied {} files into region ({}, {})", files, regionX, regionZ);
            return true;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to copy region ({}, {})", regionX, regionZ, e);
            return false;
        }
    }

    /**
     * Check that a source region file exists, is named {@code r.<x>.<z>.mca}
     * and matches the target coordinates.
     *
     * @return an error message, or {@code null} when the source is usable.
     */
    private static String validateRegionSource(Path source, int regionX, int regionZ) {
        if (!Files.isRegularFile(source)) {
            return "source file does not exist: " + source.toAbsolutePath();
        }
        int[] coords = parseRegionCoordinates(source);
        if (coords == null) {
            return "source must be named r.<regionX>.<regionZ>.mca: " + source.getFileName();
        }
        if (coords[0] != regionX || coords[1] != regionZ) {
            return "source region coordinates (" + coords[0] + "," + coords[1]
                + ") do not match target (" + regionX + "," + regionZ
                + "); raw MCA import cannot relocate chunk internals";
        }
        return null;
    }

    /**
     * Atomically replace the target region's file set with copies of the source
     * region's file set. Old files are kept aside until the new set is committed.
     *
     * @return number of files in the new set.
     */
    private static int replaceRegionFileSet(ServerLevel level, Path source, int regionX, int regionZ)
            throws Exception {
        List<Path> sourceFiles = collectRegionFiles(
            source.getParent(), regionX, regionZ, source.getFileName().toString());
        validateRegionFileSet(source, sourceFiles, regionX, regionZ);

        Path targetFile = resolveRegionFilePath(level, regionX, regionZ);
        getChunkMap(level).flushWorker();
        Files.createDirectories(targetFile.getParent());

        Path stageDir = Files.createTempDirectory(targetFile.getParent(), ".chunkjs-stage-");
        Path backupDir = Files.createTempDirectory(targetFile.getParent(), ".chunkjs-backup-");
        boolean committed = false;
        try {
            for (Path sourceFile : sourceFiles) {
                Files.copy(sourceFile, stageDir.resolve(sourceFile.getFileName()),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            }

            closeRegionFile(level, targetFile, regionX, regionZ);
            for (Path oldFile : collectRegionFiles(
                    targetFile.getParent(), regionX, regionZ, targetFile.getFileName().toString())) {
                moveReplacing(oldFile, backupDir.resolve(oldFile.getFileName()));
            }

            try {
                // Commit external chunk files first and the MCA header last.
                for (Path staged : listRegularFiles(stageDir)) {
                    if (!staged.getFileName().equals(targetFile.getFileName())) {
                        moveReplacing(staged, targetFile.getParent().resolve(staged.getFileName()));
                    }
                }
                moveReplacing(stageDir.resolve(targetFile.getFileName()), targetFile);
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
        return committed ? sourceFiles.size() : 0;
    }

    // ---- region-level operations ----

    /**
     * Delete a region: flush its loaded chunks, verify the region is unloaded,
     * close the region file handle and remove the whole region file set
     * (.mca plus external .mcc files).
     */
    public static boolean deleteRegion(ServerLevel level, int regionX, int regionZ) {
        Path targetFile;
        try {
            targetFile = resolveRegionFilePath(level, regionX, regionZ);
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: could not resolve path for region ({}, {})", regionX, regionZ, e);
            return false;
        }
        if (!Files.exists(targetFile)) {
            ChunkJS.LOGGER.warn("ChunkJS: region file does not exist, nothing to delete: {}", targetFile);
            return false;
        }

        int minChunkX = regionX << 5;
        int minChunkZ = regionZ << 5;
        try {
            int saved = saveChunksInRegion(level, minChunkX, minChunkZ);
            ChunkJS.LOGGER.info("ChunkJS: deleting region ({}, {}), flushed {} loaded chunks", regionX, regionZ, saved);

            if (!isRegionUnloaded(level, minChunkX, minChunkZ)) {
                ChunkJS.LOGGER.error("ChunkJS: region is still loaded; move players away and remove force-load tickets before deleting");
                return false;
            }

            closeRegionFile(level, targetFile, regionX, regionZ);
            boolean deleted = false;
            for (Path file : collectRegionFiles(
                    targetFile.getParent(), regionX, regionZ, targetFile.getFileName().toString())) {
                deleted |= Files.deleteIfExists(file);
            }
            deleted |= Files.deleteIfExists(targetFile);
            if (deleted) {
                ChunkJS.LOGGER.info("ChunkJS: deleted region ({}, {})", regionX, regionZ);
            } else {
                ChunkJS.LOGGER.warn("ChunkJS: region ({}, {}) not deleted", regionX, regionZ);
            }
            return deleted;
        } catch (Exception e) {
            ChunkJS.LOGGER.error("ChunkJS: failed to delete region ({}, {})", regionX, regionZ, e);
            return false;
        }
    }

    // ---- region file set helpers ----

    private static int[] parseRegionCoordinates(Path file) {
        Matcher matcher = REGION_FILE_NAME.matcher(file.getFileName().toString());
        if (!matcher.matches()) return null;
        return new int[]{Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))};
    }

    /**
     * Collect the main MCA file and every external .mcc chunk file of a region.
     */
    private static List<Path> collectRegionFiles(
            Path directory, int regionX, int regionZ, String mainFileName) throws Exception {
        List<Path> files = new ArrayList<>();
        if (mainFileName != null && !mainFileName.isEmpty()) {
            Path main = directory.resolve(mainFileName);
            if (Files.isRegularFile(main)) files.add(main);
        }
        files.addAll(collectExternalRegionFiles(directory, regionX, regionZ));
        return files;
    }

    static List<Path> collectExternalRegionFiles(Path directory, int regionX, int regionZ)
            throws Exception {
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(directory)) return files;
        try (var stream = Files.list(directory)) {
            stream.filter(Files::isRegularFile)
                .filter(path -> {
                    Matcher matcher = EXTERNAL_CHUNK_NAME.matcher(path.getFileName().toString());
                    if (!matcher.matches()) return false;
                    try {
                        int chunkX = Integer.parseInt(matcher.group(1));
                        int chunkZ = Integer.parseInt(matcher.group(2));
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

    /**
     * Validate that a region file set is a sane MCA file and that every chunk it
     * contains can be decompressed and parsed.
     */
    private static void validateRegionFileSet(
            Path source, List<Path> files, int regionX, int regionZ) throws Exception {
        if (!files.contains(source)) {
            throw new IllegalArgumentException("source MCA file is not part of its region file set");
        }
        long size = Files.size(source);
        if (size < 8192 || size % 4096 != 0) {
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
            try (RegionFile region = openRegionFile(probe, probe.getParent())) {
                for (int localX = 0; localX < 32; localX++) {
                    for (int localZ = 0; localZ < 32; localZ++) {
                        ChunkPos pos = new ChunkPos((regionX << 5) + localX, (regionZ << 5) + localZ);
                        if (!region.doesChunkExist(pos)) continue;
                        try (var input = region.getChunkDataInputStream(pos)) {
                            if (input == null) throw new java.io.IOException("missing chunk stream for " + pos);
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

    /** Open a region file for validation; the constructor differs across Minecraft versions. */
    private static RegionFile openRegionFile(Path file, Path directory) throws java.io.IOException {
//? if >=1.21 {
        /*return new RegionFile(new RegionStorageInfo("chunkjs", Level.OVERWORLD, "region"),
            file, directory, true);
*///?} else {
        return new RegionFile(file, directory, true);
//?}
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
        for (Path file : collectExternalRegionFiles(directory, regionX, regionZ)) {
            Files.deleteIfExists(file);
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

    // ---- chunk flush / unload checks ----

    /**
     * Mark every loaded chunk of the region unsaved and flush the level so the
     * region file on disk is current before it is exported or deleted.
     */
    private static int saveChunksInRegion(ServerLevel level, int minChunkX, int minChunkZ) {
        ServerChunkCache cache = level.getChunkSource();
        int loaded = 0;
        for (int cx = minChunkX; cx < minChunkX + 32; cx++) {
            for (int cz = minChunkZ; cz < minChunkZ + 32; cz++) {
                LevelChunk chunk = getLoadedChunk(level, cx, cz);
                if (chunk != null) {
                    chunk.setUnsaved(true);
                    loaded++;
                }
            }
        }
        level.save(null, true, false);
        ChunkJS.LOGGER.debug("ChunkJS: marked {} loaded chunks unsaved and flushed the level", loaded);
        return loaded;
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
            ChunkJS.LOGGER.warn("ChunkJS: region contains {} loaded chunks", loaded);
        }
        return loaded == 0;
    }

    // ---- reflection access to chunk storage ----

    static ChunkMap getChunkMap(ServerLevel level) throws Exception {
        if (chunkMapField == null) {
            chunkMapField = ReflectionHelper.findFieldByType(ServerChunkCache.class, ChunkMap.class);
            if (chunkMapField == null) {
                chunkMapField = ReflectionHelper.findField(ServerChunkCache.class, "chunkMap");
            }
        }
        return (ChunkMap) chunkMapField.get(level.getChunkSource());
    }

    /**
     * Close and drop the cached {@link RegionFile} handle of a region so the
     * region files can be replaced or deleted on disk.
     */
    private static boolean closeRegionFile(ServerLevel level, Path targetFile, int regionX, int regionZ) {
        try {
            RegionFileStorage regionStorage = getRegionFileStorage(level);
            if (regionStorage == null) {
                ChunkJS.LOGGER.debug("ChunkJS: RegionFileStorage is not accessible, continuing without closing handles");
                return false;
            }
            Map<?, RegionFile> cache = getRegionCache(regionStorage);
            if (cache == null) {
                ChunkJS.LOGGER.debug("ChunkJS: region cache is not accessible, continuing without closing handles");
                return false;
            }
            long cacheKey = ChunkPos.asLong(regionX, regionZ);
            RegionFile rf = cache.get(cacheKey);
            if (rf != null) {
                rf.close();
                cache.remove(cacheKey);
                ChunkJS.LOGGER.debug("ChunkJS: closed region file handle {}", targetFile.getFileName());
                return true;
            }
            return false;
        } catch (Exception e) {
            ChunkJS.LOGGER.debug("ChunkJS: failed to close region file handle {}", targetFile.getFileName(), e);
            return false;
        }
    }

    private static RegionFileStorage getRegionFileStorage(ServerLevel level) throws Exception {
        ChunkMap chunkMap = getChunkMap(level);
        if (regionStorageField != null) {
            return (RegionFileStorage) regionStorageField.get(chunkMap);
        }

        Class<?> chunkMapClass = chunkMap.getClass();
        Field field = ReflectionHelper.findFieldByType(chunkMapClass, RegionFileStorage.class);

        // RegionFileStorage lives inside the IOWorker of ChunkStorage in 1.20.1+.
        if (field == null) {
            for (String workerName : new String[]{"worker", "ioWorker", "chunkWorker"}) {
                Field workerField = ReflectionHelper.findFieldInHierarchy(chunkMapClass, workerName);
                if (workerField == null) continue;
                Object worker = workerField.get(chunkMap);
                if (worker == null) continue;
                field = ReflectionHelper.findFieldByType(worker.getClass(), RegionFileStorage.class);
                if (field != null) break;
            }
        }
        if (field == null) {
            Field ioField = ReflectionHelper.findFieldByTypeKeyword(chunkMapClass, "Worker", "Storage", "Region");
            if (ioField != null) {
                Object ioObj = ioField.get(chunkMap);
                if (ioObj instanceof RegionFileStorage rfs) {
                    field = ioField;
                } else if (ioObj != null) {
                    field = ReflectionHelper.findFieldByType(ioObj.getClass(), RegionFileStorage.class);
                    if (field != null) {
                        regionStorageField = field;
                        return (RegionFileStorage) field.get(ioObj);
                    }
                }
            }
        }

        if (field == null) {
            ChunkJS.LOGGER.debug("ChunkJS: RegionFileStorage not found on {}", chunkMapClass.getName());
            return null;
        }
        regionStorageField = field;
        return (RegionFileStorage) field.get(chunkMap);
    }

    @SuppressWarnings("unchecked")
    private static Map<?, RegionFile> getRegionCache(RegionFileStorage storage) throws Exception {
        if (regionCacheField == null) {
            regionCacheField = ReflectionHelper.findFieldByType(
                storage.getClass(), Map.class, RegionFile.class);
            if (regionCacheField == null) {
                regionCacheField = ReflectionHelper.findFieldInHierarchy(
                    RegionFileStorage.class, "regionCache");
            }
        }
        if (regionCacheField == null) return null;
        return (Map<?, RegionFile>) regionCacheField.get(storage);
    }

    // ---- dimension paths ----

    static Path resolveRegionFilePath(ServerLevel level, int rx, int rz) {
        return resolveDimensionPath(level).resolve("region")
            .resolve("r." + rx + "." + rz + ".mca");
    }

    private static Path resolveDimensionPath(ServerLevel level) {
        return DIMENSION_PATHS.computeIfAbsent(level.dimension(), key -> computeDimensionPath(level));
    }

    private static Path computeDimensionPath(ServerLevel level) {
        try {
            Field storageSourceField = ReflectionHelper.findFieldInHierarchy(
                level.getServer().getClass(), "storageSource");
            if (storageSourceField != null) {
                Object storageSource = storageSourceField.get(level.getServer());
                if (storageSource != null) {
                    Method getDimensionPath = storageSource.getClass()
                        .getMethod("getDimensionPath", ResourceKey.class);
                    Object result = getDimensionPath.invoke(storageSource, level.dimension());
                    if (result instanceof Path path) {
                        return path.normalize();
                    }
                }
            }
        } catch (Exception e) {
            ChunkJS.LOGGER.debug("ChunkJS: reflection failed for dimension path, using fallback", e);
        }

        Path worldDir = level.getServer().getWorldPath(LevelResource.ROOT);
        ResourceLocation id = level.dimension().location();
        if (id.getNamespace().equals("minecraft")) {
            switch (id.getPath()) {
                case "overworld":
                    return worldDir;
                case "the_nether":
                    return worldDir.resolve("DIM-1");
                case "the_end":
                    return worldDir.resolve("DIM1");
                default:
                    break;
            }
        }
        return worldDir.resolve("dimensions")
            .resolve(id.getNamespace())
            .resolve(id.getPath());
    }
}
