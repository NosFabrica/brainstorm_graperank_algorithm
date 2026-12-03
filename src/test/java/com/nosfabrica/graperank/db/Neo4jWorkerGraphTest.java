package com.nosfabrica.graperank.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Neo4j implementation against the contract, and the stored scores it is paired with. WORKER_IT=1. */
@EnabledIfEnvironmentVariable(named = "WORKER_IT", matches = "1")
class Neo4jWorkerGraphTest extends WorkerGraphContractTest {

    @Override
    protected WorkerGraph graph() {
        return new Neo4jWorkerGraph(neo4j, 2);
    }

    @Test
    void theWalkCountsReachedNodesWithoutAnId() {
        assertEquals(1, graph().walk(id(OBSERVER)).withoutId());
    }

    @Test
    void anObserversOwnRelationshipsAreReadByUserIdAscending() {
        ObserverRelationships a = neo4j.observerRelationships(id(A));
        assertArrayEquals(new int[]{id(C)}, a.follows());
        assertArrayEquals(IntStream.of(id(D), id(E)).sorted().toArray(), a.designations());
        ObserverRelationships b = neo4j.observerRelationships(id(B));
        assertArrayEquals(new int[]{id(A)}, b.mutes());
        assertArrayEquals(new int[0], b.follows());
        assertArrayEquals(new int[]{id(A)}, neo4j.observerRelationships(id(D)).reports());
        assertArrayEquals(IntStream.of(id(A), id(B)).sorted().toArray(),
                neo4j.observerRelationships(id(OBSERVER)).follows());
    }

    @Test
    void anObserverWithoutANodeHasNoRelationships() {
        assertEquals(0, neo4j.observerRelationships(2147483000).follows().length);
    }

    @Test
    void storedScoresAreReadByObserveeId() {
        Map<Integer, StoredScore> stored = postgres.scoresOf(id(OBSERVER));
        assertEquals(new StoredScore(0.7512345678901234, 1L, 12L), stored.get(id(A)));
        assertEquals(new StoredScore(0.05, 1L, 0L), stored.get(id(B)));
        assertEquals(new StoredScore(0.3, 2L, null), stored.get(id(C)));
        assertEquals(5, stored.size());
        assertEquals(Map.of(id(D), new StoredScore(0.2, 3L, 1L)), postgres.scoresFor(id(OBSERVER), List.of(id(D), id(E))));
    }

    @Test
    void aFirstTimeObserverHasNothingStored() {
        assertTrue(postgres.scoresOf(id(NEW_OBSERVER)).isEmpty());
        assertTrue(postgres.scoresFor(id(NEW_OBSERVER), List.of(id(A))).isEmpty());
    }
}
