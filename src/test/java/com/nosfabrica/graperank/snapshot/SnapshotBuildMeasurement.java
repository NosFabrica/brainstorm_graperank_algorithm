package com.nosfabrica.graperank.snapshot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A tool, not a test: builds a snapshot from a real Neo4j, read-only, and prints load, write and
 * open times and the file size. SNAPSHOT_MEASURE_NEO4J (bolt url), SNAPSHOT_MEASURE_NEO4J_PASSWORD,
 * optional SNAPSHOT_MEASURE_SESSIONS (8), SNAPSHOT_MEASURE_IDS_PER_QUERY (20000).
 */
@EnabledIfEnvironmentVariable(named = "SNAPSHOT_MEASURE_NEO4J", matches = "bolt://.+")
class SnapshotBuildMeasurement {

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Test
    void measure() throws Exception {
        int sessions = Integer.parseInt(env("SNAPSHOT_MEASURE_SESSIONS", "8"));
        int idsPerQuery = Integer.parseInt(env("SNAPSHOT_MEASURE_IDS_PER_QUERY", "20000"));
        try (Driver driver = GraphDatabase.driver(System.getenv("SNAPSHOT_MEASURE_NEO4J"),
                AuthTokens.basic("neo4j", env("SNAPSHOT_MEASURE_NEO4J_PASSWORD", "test")))) {
            for (int pass = 1; pass <= 2; pass++) {
                System.gc();
                Runtime runtime = Runtime.getRuntime();
                long heapBefore = runtime.totalMemory() - runtime.freeMemory();
                GraphArrays graph = new SnapshotLoader(driver, sessions, idsPerQuery).load();
                long heapAfter = runtime.totalMemory() - runtime.freeMemory();

                Path file = Files.createTempFile("graph", ".bin");
                Files.delete(file);
                long start = System.nanoTime();
                SnapshotFile.write(graph, file, pass, System.currentTimeMillis());
                double write = (System.nanoTime() - start) / 1e9;
                start = System.nanoTime();
                GraphSnapshot snapshot = GraphSnapshot.open(file);
                double open = (System.nanoTime() - start) / 1e9;
                System.out.printf("SNAPSHOT pass %d: heap +%d MB after load, write %.2f s, open %.4f s, %d MB, %d user ids%n",
                        pass, (heapAfter - heapBefore) >> 20, write, open, Files.size(file) >> 20, snapshot.userCount());
                Files.delete(file);
            }
        }
    }
}
