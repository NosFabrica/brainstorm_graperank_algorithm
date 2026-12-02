package com.nosfabrica.graperank.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.db.Neo4jWorkerGraph;
import com.nosfabrica.graperank.db.WorkerGraph;
import com.nosfabrica.graperank.db.WorkerGraphContractTest;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankAlgorithm;
import com.nosfabrica.graperank.grape.IdGrapeRankResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The snapshot implementation against the contract, its file loaded from the seeded Neo4j, and
 * a whole run from it against the same run from Neo4j. WORKER_IT=1, on a Neo4j holding only the seed. */
@EnabledIfEnvironmentVariable(named = "WORKER_IT", matches = "1")
class SnapshotWorkerGraphTest extends WorkerGraphContractTest {

    @Override
    protected WorkerGraph graph() throws Exception {
        Path dir = Files.createTempDirectory("snapshot");
        Path file = dir.resolve("graph.bin");
        SnapshotFile.write(new SnapshotLoader(driver(), 2, 3).load(), file, 1, 0);
        return new SnapshotWorkerGraph(GraphSnapshot.open(file), 2);
    }

    @Test
    void aRunFromTheSnapshotEqualsARunFromNeo4j() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        for (String observer : List.of(observerKey(), newObserverKey())) {
            IdGrapeRankResult fromNeo4j = new GrapeRankAlgorithm(new Neo4jWorkerGraph(neo4jHelper(), 2), stored())
                    .graperankAllSteps(idOf(observer), Constants.DEFAULT_PARAMS, List.of(), List.of());
            IdGrapeRankResult fromSnapshot = new GrapeRankAlgorithm(graph(), stored())
                    .graperankAllSteps(idOf(observer), Constants.DEFAULT_PARAMS, List.of(), List.of());
            fromNeo4j.setDurationSeconds(0);
            fromSnapshot.setDurationSeconds(0);
            assertEquals(mapper.writeValueAsString(fromNeo4j), mapper.writeValueAsString(fromSnapshot));
        }
    }
}
