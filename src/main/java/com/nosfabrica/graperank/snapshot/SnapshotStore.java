package com.nosfabrica.graperank.snapshot;

import redis.clients.jedis.Jedis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Where snapshots live: files `graph-<generation>.bin` in one directory, and in Redis which
 * generation is published and whether a newer one is wanted. Several workers may share the
 * directory (one copy per node) or not (each keeps its own).
 */
public final class SnapshotStore {

    /** Set by anyone who wants a newer snapshot; value: when it was asked for (epoch ms). */
    public static final String WANTED = "graph:snapshot:wanted";
    /** Held by the worker that builds. */
    static final String LOCK = "graph:snapshot:lock";
    /** When the last build started (epoch ms), for the gap between builds. */
    static final String LAST_BUILD = "graph:snapshot:last_build_started";
    /** The last generation number handed out. */
    static final String GENERATION = "graph:snapshot:generation";
    /** The published generation: fields `generation`, `built_at`. */
    static final String PUBLISHED = "graph:snapshot:published";

    public record Published(long generation, long builtAtMillis) {
    }

    private final Path dir;
    private final Supplier<Jedis> redis;
    private GraphSnapshot open;

    public SnapshotStore(Path dir, Supplier<Jedis> redis) {
        this.dir = dir;
        this.redis = redis;
    }

    Path dir() {
        return dir;
    }

    Jedis redis() {
        return redis.get();
    }

    Path fileOf(long generation) {
        return dir.resolve("graph-" + generation + ".bin");
    }

    /** The published generation; null before the first build. */
    public Published published() {
        try (Jedis jedis = redis.get()) {
            Map<String, String> fields = jedis.hgetAll(PUBLISHED);
            if (fields == null || !fields.containsKey("generation")) return null;
            return new Published(Long.parseLong(fields.get("generation")), Long.parseLong(fields.get("built_at")));
        }
    }

    public void requestRefresh() {
        try (Jedis jedis = redis.get()) {
            jedis.set(WANTED, String.valueOf(System.currentTimeMillis()));
        }
    }

    /**
     * The published snapshot, mapped; null when nothing is published or its file is not in this
     * directory. The same mapping is handed out until a newer generation is published; a run
     * keeps the one it got.
     */
    public synchronized GraphSnapshot current() {
        Published published = published();
        if (published == null) return null;
        if (open != null && open.generation() == published.generation()) return open;
        Path file = fileOf(published.generation());
        if (!Files.exists(file)) return null;
        try {
            open = GraphSnapshot.open(file);
            return open;
        } catch (IOException e) {
            System.err.println("Graph snapshot " + file + " not usable: " + e.getMessage());
            return null;
        }
    }
}
