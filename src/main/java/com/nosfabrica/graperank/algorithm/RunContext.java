package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.StoredScores;
import com.nosfabrica.graperank.db.WorkerGraph;

/** What a run reads: the graph opened for it and the scores the Observer's last run stored. */
public record RunContext(WorkerGraph graph, StoredScores storedScores) {
}
