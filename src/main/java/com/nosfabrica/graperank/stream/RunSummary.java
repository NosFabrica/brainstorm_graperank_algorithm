package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nosfabrica.graperank.grape.GrapeRankError;
import com.nosfabrica.graperank.grape.GrapeRankResult;

import java.util.Collection;
import java.util.Map;

/** The `run:summary` message: how the run went and its tier counts. */
record RunSummary(String observer, boolean success, GrapeRankError error, Integer rounds,
                  @JsonProperty("duration_seconds") double durationSeconds,
                  Map<String, Map<Integer, Integer>> countValues) {

    static RunSummary of(GrapeRankResult run, String observer, double verifiedLine, Collection<Integer> compromised) {
        return new RunSummary(observer, run.success(), run.error(), run.rounds(), run.durationSeconds(),
                TierCounts.of(run.scorecardsById(), verifiedLine, compromised));
    }

    /** A run that produced no result: the only message it sends. */
    static RunSummary failed(GrapeRankError error) {
        return new RunSummary(null, false, error, null, 0.0, null);
    }
}
