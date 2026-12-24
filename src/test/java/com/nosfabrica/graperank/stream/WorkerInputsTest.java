package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.algorithm.AlgorithmRegistry;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkerInputsTest {

    @Test
    void aWorkerWithSnapshotsFeedsEveryStandardAlgorithmFromEitherGraph() {
        assertEquals(Set.of("neo4j", "snapshot"), WorkerInputs.bySource(true).keySet());
        assertDoesNotThrow(() -> AlgorithmRegistry.standard().requireInputs(WorkerInputs.bySource(true)));
    }

    @Test
    void aWorkerWithoutSnapshotsAnswersForNeo4jOnly() {
        assertEquals(Set.of("neo4j"), WorkerInputs.bySource(false).keySet());
        assertDoesNotThrow(() -> AlgorithmRegistry.standard().requireInputs(WorkerInputs.bySource(false)));
    }
}
