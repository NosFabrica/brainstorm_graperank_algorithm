package com.nosfabrica.graperank.snapshot;

import redis.clients.jedis.Jedis;
import redis.clients.jedis.params.SetParams;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Builds a snapshot when one is wanted, on its own thread, never inside a run. One worker builds
 * at a time (Redis lock); requests made during a build lead to exactly one more build; builds
 * start at least `minGap` apart. A new file is written under a temporary name and renamed, so a
 * reader never sees a partial one.
 */
public final class SnapshotBuilder {

    /** Writes the graph to a new file `tmp-*` in `dir`, without generation and built-at;
     * {@link SnapshotLoader} on a real worker. */
    @FunctionalInterface
    public interface Source {
        Path build(Path dir) throws Exception;
    }

    static final long LOCK_MILLIS = 60_000;
    static final long POLL_SECONDS = 5;
    private static final Duration STALE_TEMP = Duration.ofHours(1);
    private static final String RENEW = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end";
    private static final String RELEASE = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";

    private final SnapshotStore store;
    private final Source source;
    private final long minGapMillis;

    public SnapshotBuilder(SnapshotStore store, Source source, long minGapMillis) {
        this.store = store;
        this.source = source;
        this.minGapMillis = minGapMillis;
    }

    /** At worker start: ask for a first snapshot if none is published, sweep abandoned temp files,
     * then look for requests every few seconds. */
    public ScheduledFuture<?> start(ScheduledExecutorService timer) throws IOException {
        if (store.published() == null) store.requestRefresh();
        sweepTemporaryFiles();
        return timer.scheduleWithFixedDelay(() -> {
            try {
                tick();
            } catch (Exception e) {
                System.err.println("Graph snapshot build failed: " + e);
            }
        }, 0, POLL_SECONDS, TimeUnit.SECONDS);
    }

    /** Builds once if a snapshot is wanted, the gap has passed and no one else is building.
     * True when it built. */
    public boolean tick() throws Exception {
        String token = UUID.randomUUID().toString();
        try (Jedis jedis = store.redis()) {
            if (!jedis.exists(SnapshotStore.WANTED)) return false;
            String last = jedis.get(SnapshotStore.LAST_BUILD);
            if (last != null && System.currentTimeMillis() - Long.parseLong(last) < minGapMillis) return false;
            if (jedis.set(SnapshotStore.LOCK, token, SetParams.setParams().nx().px(LOCK_MILLIS)) == null) return false;
            // Cleared before reading, so a request made during the build stays for the next one.
            jedis.del(SnapshotStore.WANTED);
            jedis.set(SnapshotStore.LAST_BUILD, String.valueOf(System.currentTimeMillis()));
        }
        ScheduledExecutorService renewer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "graph-snapshot-lock");
            thread.setDaemon(true);
            return thread;
        });
        try {
            renewer.scheduleAtFixedRate(() -> {
                try (Jedis jedis = store.redis()) {
                    jedis.eval(RENEW, List.of(SnapshotStore.LOCK), List.of(token, String.valueOf(LOCK_MILLIS)));
                } catch (Exception e) {
                    System.err.println("Graph snapshot lock renewal failed: " + e.getMessage());
                }
            }, LOCK_MILLIS / 3, LOCK_MILLIS / 3, TimeUnit.MILLISECONDS);
            try {
                build();
            } catch (Exception e) {
                store.requestRefresh();
                throw e;
            }
            return true;
        } finally {
            renewer.shutdownNow();
            try (Jedis jedis = store.redis()) {
                jedis.eval(RELEASE, List.of(SnapshotStore.LOCK), List.of(token));
            }
        }
    }

    private void build() throws Exception {
        long start = System.nanoTime();
        Files.createDirectories(store.dir());
        Path temporary = source.build(store.dir());
        long generation;
        long builtAt;
        Path file;
        try {
            // Only now, so a failed build leaves no gap in the generations.
            try (Jedis jedis = store.redis()) {
                generation = jedis.incr(SnapshotStore.GENERATION);
            }
            builtAt = System.currentTimeMillis();
            SnapshotFile.stamp(temporary, generation, builtAt);
            file = store.fileOf(generation);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            Files.deleteIfExists(temporary);
            throw e;
        }
        try (Jedis jedis = store.redis()) {
            jedis.hset(SnapshotStore.PUBLISHED, Map.of("generation", String.valueOf(generation), "built_at", String.valueOf(builtAt)));
        }
        System.out.printf("Graph snapshot generation %d published in %.1f s: %s, %d MB%n",
                generation, (System.nanoTime() - start) / 1e9, file, Files.size(file) >> 20);
        deleteOlderThan(generation - 1);
    }

    /** Keeps the newest two; a run that still maps an older file keeps reading it. */
    private void deleteOlderThan(long keep) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(store.dir(), "graph-*.bin")) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                long generation = Long.parseLong(name.substring("graph-".length(), name.length() - ".bin".length()));
                if (generation < keep) Files.deleteIfExists(file);
            }
        }
    }

    /** Temp files a crashed build left; recent ones may belong to another worker's build. */
    void sweepTemporaryFiles() throws IOException {
        if (!Files.isDirectory(store.dir())) return;
        FileTime cutoff = FileTime.fromMillis(System.currentTimeMillis() - STALE_TEMP.toMillis());
        try (DirectoryStream<Path> files = Files.newDirectoryStream(store.dir(), "tmp-*")) {
            for (Path file : files) {
                if (Files.getLastModifiedTime(file).compareTo(cutoff) < 0) Files.deleteIfExists(file);
            }
        }
    }
}
