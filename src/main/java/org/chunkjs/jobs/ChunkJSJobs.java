package org.chunkjs.jobs;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.chunkjs.ChunkJS;
import org.chunkjs.operations.RegionFileOperations;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Batching of chunk imports and deletes across server ticks. A job processes a
 * fixed number of chunks per tick on the server thread and can be polled with
 * {@link #status(long)}.
 */
public final class ChunkJSJobs {

    public static final int DEFAULT_PER_TICK = 1;
    private static final int MAX_PER_TICK = 64;
    private static final int MAX_RETAINED_JOBS = 128;

    private static final Map<Long, Job> JOBS = new ConcurrentHashMap<>();
    private static final AtomicLong NEXT_ID = new AtomicLong(1);

    private ChunkJSJobs() {
    }

    private enum Kind { IMPORT, DELETE }

    private record Task(int chunkX, int chunkZ, String sourcePath) {
    }

    private static final class Job {
        final long id;
        final Kind kind;
        final MinecraftServer server;
        final ResourceKey<Level> dimension;
        final Deque<Task> tasks;
        final int total;
        final int perTick;
        int processed;
        int succeeded;
        int failed;
        boolean cancelled;
        String lastError;

        Job(long id, Kind kind, MinecraftServer server, ResourceKey<Level> dimension,
            Deque<Task> tasks, int total, int perTick) {
            this.id = id;
            this.kind = kind;
            this.server = server;
            this.dimension = dimension;
            this.tasks = tasks;
            this.total = total;
            this.perTick = perTick;
        }
    }

    // ---- job creation ----

    public static long startImport(ServerLevel level, String[] paths, int[] chunkXs, int[] chunkZs, int perTick) {
        if (!validatePairs(chunkXs, chunkZs)) return -1;
        if (paths == null || paths.length != chunkXs.length) {
            ChunkJS.LOGGER.error("ChunkJS: importChunksAsync: paths ({}), chunkXs ({}) and chunkZs ({}) must match",
                paths == null ? "null" : paths.length, chunkXs.length, chunkZs.length);
            return -1;
        }
        Deque<Task> tasks = new ArrayDeque<>(chunkXs.length);
        for (int i = 0; i < chunkXs.length; i++) {
            if (paths[i] == null) {
                ChunkJS.LOGGER.error("ChunkJS: importChunksAsync: paths[{}] is null", i);
                return -1;
            }
            tasks.add(new Task(chunkXs[i], chunkZs[i], paths[i]));
        }
        return submit(level, Kind.IMPORT, tasks, perTick);
    }

    public static long startDelete(ServerLevel level, int[] chunkXs, int[] chunkZs, int perTick) {
        if (!validatePairs(chunkXs, chunkZs)) return -1;
        Deque<Task> tasks = new ArrayDeque<>(chunkXs.length);
        for (int i = 0; i < chunkXs.length; i++) {
            tasks.add(new Task(chunkXs[i], chunkZs[i], null));
        }
        return submit(level, Kind.DELETE, tasks, perTick);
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

    private static long submit(ServerLevel level, Kind kind, Deque<Task> tasks, int perTick) {
        MinecraftServer server = level.getServer();
        purgeOtherServers(server);
        pruneRetained();
        int clamped = Math.max(1, Math.min(MAX_PER_TICK, perTick));
        long id = NEXT_ID.getAndIncrement();
        Job job = new Job(id, kind, server, level.dimension(), tasks, tasks.size(), clamped);
        JOBS.put(id, job);
        ChunkJS.LOGGER.info("ChunkJS: started async {} job #{} for {} chunks in {} ({} per tick)",
            kind.name().toLowerCase(), id, job.total, level.dimension().location(), clamped);
        return id;
    }

    private static void purgeOtherServers(MinecraftServer server) {
        JOBS.values().removeIf(job -> job.server != server);
    }

    private static void pruneRetained() {
        while (JOBS.size() >= MAX_RETAINED_JOBS) {
            Long oldest = null;
            for (Map.Entry<Long, Job> entry : JOBS.entrySet()) {
                Job job = entry.getValue();
                boolean finished = job.cancelled || job.tasks.isEmpty();
                if (finished && (oldest == null || entry.getKey() < oldest)) {
                    oldest = entry.getKey();
                }
            }
            if (oldest == null) break;
            JOBS.remove(oldest);
        }
    }

    // ---- job inspection ----

    /** Snapshot of a job, or {@code null} when the id is unknown. */
    public static Map<String, Object> status(long jobId) {
        Job job = JOBS.get(jobId);
        if (job == null) return null;
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("id", job.id);
        status.put("type", job.kind.name().toLowerCase());
        status.put("dimension", job.dimension.location().toString());
        status.put("total", job.total);
        status.put("processed", job.processed);
        status.put("succeeded", job.succeeded);
        status.put("failed", job.failed);
        status.put("remaining", job.tasks.size());
        status.put("done", job.cancelled || job.tasks.isEmpty());
        status.put("cancelled", job.cancelled);
        status.put("lastError", job.lastError);
        return status;
    }

    public static boolean cancel(long jobId) {
        Job job = JOBS.get(jobId);
        if (job == null || job.cancelled || job.tasks.isEmpty()) return false;
        job.cancelled = true;
        job.tasks.clear();
        ChunkJS.LOGGER.info("ChunkJS: cancelled async {} job #{} after {} chunks",
            job.kind.name().toLowerCase(), job.id, job.processed);
        return true;
    }

    // ---- ticking ----

//? if forge {
    public static void onServerTick(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        if (event.phase == net.minecraftforge.event.TickEvent.Phase.END) {
            process(event.getServer());
        }
    }
//?} else {
    /*public static void onServerTick(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        process(event.getServer());
    }
*///?}

    private static void process(MinecraftServer server) {
        RegionFileOperations.processDeferredDeletes(server);
        for (Job job : JOBS.values()) {
            if (job.server != server || job.cancelled || job.tasks.isEmpty()) continue;
            ServerLevel level = server.getLevel(job.dimension);
            if (level == null) continue;
            int budget = job.perTick;
            while (budget-- > 0) {
                Task task = job.tasks.poll();
                if (task == null) break;
                boolean ok;
                try {
                    ok = job.kind == Kind.IMPORT
                        ? RegionFileOperations.importChunk(level, task.chunkX(), task.chunkZ(),
                            task.sourcePath(), true, -1)
                        : RegionFileOperations.deleteChunk(level, task.chunkX(), task.chunkZ());
                } catch (Exception e) {
                    ok = false;
                    job.lastError = e.toString();
                }
                job.processed++;
                if (ok) {
                    job.succeeded++;
                } else {
                    job.failed++;
                    if (job.lastError == null) {
                        job.lastError = "chunk (" + task.chunkX() + "," + task.chunkZ() + ") failed";
                    }
                }
            }
            if (job.tasks.isEmpty()) {
                ChunkJS.LOGGER.info("ChunkJS: async {} job #{} finished: {}/{} succeeded, {} failed",
                    job.kind.name().toLowerCase(), job.id, job.succeeded, job.total, job.failed);
            }
        }
    }
}
