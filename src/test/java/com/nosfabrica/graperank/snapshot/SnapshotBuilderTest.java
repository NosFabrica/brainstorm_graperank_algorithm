package com.nosfabrica.graperank.snapshot;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import redis.clients.jedis.Jedis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The refresh protocol between workers. Needs a Redis whose `graph:snapshot:*` keys it clears:
 * REDIS_TEST_HOST (port 6379). */
@EnabledIfEnvironmentVariable(named = "REDIS_TEST_HOST", matches = ".+")
class SnapshotBuilderTest {

    private static final String HOST = System.getenv("REDIS_TEST_HOST");

    @TempDir
    Path dir;

    private SnapshotStore store;
    private final AtomicInteger loads = new AtomicInteger();

    private Jedis redis() {
        return new Jedis(HOST, 6379);
    }

    @BeforeEach
    void clear() {
        try (Jedis jedis = redis()) {
            for (String key : jedis.keys("graph:snapshot:*")) jedis.del(key);
        }
        store = new SnapshotStore(dir, this::redis);
    }

    private SnapshotBuilder builder(long gapMillis, SnapshotBuilder.Source source) {
        return new SnapshotBuilder(store, source, gapMillis);
    }

    private Path graph(Path dir) throws IOException {
        loads.incrementAndGet();
        Path file = dir.resolve("tmp-" + UUID.randomUUID() + ".bin");
        SnapshotFile.write(SnapshotFileTest.sample(), file, 0, 0);
        return file;
    }

    private List<Path> files() throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.sorted().toList();
        }
    }

    @Test
    void nothingIsBuiltUnlessWanted() throws Exception {
        assertFalse(builder(0, this::graph).tick());
        assertEquals(0, loads.get());
        assertNull(store.current());
    }

    @Test
    void aWantedSnapshotIsBuiltAndPublished() throws Exception {
        store.requestRefresh();
        assertTrue(builder(0, this::graph).tick());

        SnapshotStore.Published published = store.published();
        assertEquals(1, published.generation());
        GraphSnapshot snapshot = store.current();
        assertNotNull(snapshot);
        assertEquals(1, snapshot.generation());
        assertEquals(published.builtAtMillis(), snapshot.builtAtMillis());
        assertEquals(List.of(dir.resolve("graph-1.bin")), files());
        assertFalse(builder(0, this::graph).tick(), "the request was served");
    }

    @Test
    void twoWorkersAskedAtOnceBuildOnce() throws Exception {
        store.requestRefresh();
        CountDownLatch building = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SnapshotBuilder.Source slow = dir -> {
            building.countDown();
            release.await(10, TimeUnit.SECONDS);
            return graph(dir);
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> builder(0, slow).tick());
            assertTrue(building.await(10, TimeUnit.SECONDS));
            store.requestRefresh();
            Future<Boolean> second = pool.submit(() -> builder(0, slow).tick());
            assertFalse(second.get(10, TimeUnit.SECONDS), "the lock is held");
            release.countDown();
            assertTrue(first.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, loads.get());
    }

    @Test
    void aRequestDuringABuildLeadsToExactlyOneMore() throws Exception {
        store.requestRefresh();
        SnapshotBuilder askingAgain = builder(0, dir -> {
            store.requestRefresh();
            store.requestRefresh();
            return graph(dir);
        });
        assertTrue(askingAgain.tick());
        assertTrue(builder(0, this::graph).tick());
        assertFalse(builder(0, this::graph).tick());
        assertEquals(2, store.published().generation());
    }

    @Test
    void buildsStartAtLeastTheGapApart() throws Exception {
        store.requestRefresh();
        assertTrue(builder(60_000, this::graph).tick());
        store.requestRefresh();
        assertFalse(builder(60_000, this::graph).tick());
        assertTrue(builder(0, this::graph).tick(), "the request waited for the gap, it was not dropped");
    }

    @Test
    void theNewestTwoGenerationsAreKept() throws Exception {
        for (int i = 0; i < 3; i++) {
            store.requestRefresh();
            assertTrue(builder(0, this::graph).tick());
        }
        assertEquals(List.of(dir.resolve("graph-2.bin"), dir.resolve("graph-3.bin")), files());
    }

    @Test
    void aRunKeepsItsMappingWhenANewerOneIsPublished() throws Exception {
        store.requestRefresh();
        builder(0, this::graph).tick();
        GraphSnapshot first = store.current();
        for (int i = 0; i < 2; i++) {
            store.requestRefresh();
            builder(0, this::graph).tick();
        }
        assertFalse(Files.exists(dir.resolve("graph-1.bin")));
        assertEquals(1, first.generation());
        assertEquals(3, first.section(Section.FOLLOWS).of(3).length);
        assertEquals(3, store.current().generation());
    }

    @Test
    void aFailedBuildAsksAgain() {
        store.requestRefresh();
        assertThrows(IllegalStateException.class, () -> builder(0, dir -> {
            throw new IllegalStateException("neo4j down");
        }).tick());
        try (Jedis jedis = redis()) {
            assertTrue(jedis.exists(SnapshotStore.WANTED));
            assertFalse(jedis.exists(SnapshotStore.LOCK), "the lock is released");
        }
        assertNull(store.published());
    }

    @Test
    void aPublishedFileThatIsNotHereIsNoSnapshot() throws Exception {
        try (Jedis jedis = redis()) {
            jedis.hset(SnapshotStore.PUBLISHED, Map.of("generation", "7", "built_at", "0"));
        }
        assertNull(store.current());
    }

    @Test
    void aWorkerStartingWithNothingPublishedAsksForASnapshotAndSweepsOldTemporaryFiles() throws Exception {
        Path stale = Files.createFile(dir.resolve("tmp-1-x.bin"));
        Files.setLastModifiedTime(stale, java.nio.file.attribute.FileTime.fromMillis(0));
        Path recent = Files.createFile(dir.resolve("tmp-2-y.bin"));
        var timer = Executors.newSingleThreadScheduledExecutor();
        try {
            builder(60_000, this::graph).start(timer).cancel(false);
        } finally {
            timer.shutdownNow();
        }
        assertFalse(Files.exists(stale));
        assertTrue(Files.exists(recent), "may be another worker's build");
        try (Jedis jedis = redis()) {
            assertTrue(jedis.exists(SnapshotStore.WANTED) || store.published() != null);
        }
    }
}
