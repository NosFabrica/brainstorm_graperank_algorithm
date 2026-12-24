package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.db.Neo4jWorkerGraph;
import com.nosfabrica.graperank.snapshot.SnapshotWorkerGraph;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** The inputs this worker provides, by the graph a run may read: what a served algorithm's
 * declared inputs are checked against at startup. */
final class WorkerInputs {

    private WorkerInputs() {}

    static Map<String, Set<Input>> bySource(boolean snapshots) {
        Map<String, Set<Input>> provided = new LinkedHashMap<>();
        provided.put(GraphChoice.NEO4J, withStoredScores(Neo4jWorkerGraph.INPUTS));
        if (snapshots) provided.put(GraphChoice.SNAPSHOT, withStoredScores(SnapshotWorkerGraph.INPUTS));
        return provided;
    }

    /** Stored scores come from the Scorecard database, whichever graph is read. */
    private static Set<Input> withStoredScores(Set<Input> graphInputs) {
        Set<Input> inputs = EnumSet.copyOf(graphInputs);
        inputs.add(Input.STORED_SCORES);
        return inputs;
    }
}
