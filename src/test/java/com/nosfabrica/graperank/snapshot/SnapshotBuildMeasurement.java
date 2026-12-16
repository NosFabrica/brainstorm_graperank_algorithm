package com.nosfabrica.graperank.snapshot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A tool, not a test: builds a snapshot from a real Neo4j, read-only, and prints build and open
 * times, the peak heap and the file size. The peak counts garbage not yet collected: run it with
 * a small heap (-DargLine=-Xmx1g) to see what a build needs. SNAPSHOT_MEASURE_NEO4J (bolt url), SNAPSHOT_MEASURE_NEO4J_PASSWORD,
 * optional SNAPSHOT_MEASURE_SESSIONS (8), SNAPSHOT_MEASURE_IDS_PER_QUERY (5000, as the worker).
 */
@EnabledIfEnvironmentVariable(named = "SNAPSHOT_MEASURE_NEO4J", matches = "bolt://.+")
class SnapshotBuildMeasurement {

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static long heapUsed() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    @Test
    void measure() throws Exception {
        int sessions = Integer.parseInt(env("SNAPSHOT_MEASURE_SESSIONS", "8"));
        int idsPerQuery = Integer.parseInt(env("SNAPSHOT_MEASURE_IDS_PER_QUERY", "5000"));
        try (Driver driver = GraphDatabase.driver(System.getenv("SNAPSHOT_MEASURE_NEO4J"),
                AuthTokens.basic("neo4j", env("SNAPSHOT_MEASURE_NEO4J_PASSWORD", "test")))) {
            Path dir = Files.createTempDirectory("snapshot");
            for (int pass = 1; pass <= 2; pass++) {
                System.gc();
                long heapBefore = heapUsed();
                List<MemoryPoolMXBean> heap = ManagementFactory.getMemoryPoolMXBeans().stream()
                        .filter(pool -> pool.getType() == MemoryType.HEAP).toList();
                heap.forEach(MemoryPoolMXBean::resetPeakUsage);
                long start = System.nanoTime();
                Path file = new SnapshotLoader(driver, sessions, idsPerQuery).build(dir);
                SnapshotFile.stamp(file, pass, System.currentTimeMillis());
                double build = (System.nanoTime() - start) / 1e9;
                long peak = heap.stream().mapToLong(pool -> pool.getPeakUsage().getUsed()).sum();
                start = System.nanoTime();
                GraphSnapshot snapshot = GraphSnapshot.open(file);
                double open = (System.nanoTime() - start) / 1e9;
                System.out.printf("SNAPSHOT pass %d: build %.1f s, heap %d MB before, peak at most %d MB of %d MB, open %.4f s, %d MB, %d user ids%n",
                        pass, build, heapBefore >> 20, peak >> 20, Runtime.getRuntime().maxMemory() >> 20, open,
                        Files.size(file) >> 20, snapshot.userCount());
                Files.delete(file);
            }
        }
    }
}
