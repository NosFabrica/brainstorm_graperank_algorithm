package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.db.StoredScores;
import com.nosfabrica.graperank.db.WorkerGraph;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/** What a run reads: the graph opened for it and the scores the Observer's last run stored. */
public record RunContext(WorkerGraph graph, StoredScores storedScores) {

    /** The same run with only [declared] readable. */
    RunContext only(Set<Input> declared) {
        StoredScores scores = declared.contains(Input.STORED_SCORES) ? storedScores : new StoredScores() {
            @Override
            public Map<Integer, StoredScore> scoresOf(int observer) {
                DeclaredGraph.require(declared, Input.STORED_SCORES);
                return Map.of();
            }

            @Override
            public Map<Integer, StoredScore> scoresFor(int observer, Collection<Integer> observees) {
                DeclaredGraph.require(declared, Input.STORED_SCORES);
                return Map.of();
            }
        };
        return new RunContext(new DeclaredGraph(graph, declared), scores);
    }
}
