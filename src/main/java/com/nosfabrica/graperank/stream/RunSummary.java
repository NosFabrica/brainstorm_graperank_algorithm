package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.nosfabrica.graperank.grape.GrapeRankError;
import com.nosfabrica.graperank.grape.GrapeRankResult;

import java.util.Collection;
import java.util.Map;

/** The `run:summary` message: how the run went, its tier counts, and the algorithm and revision
 * that scored it (left out when not known). */
record RunSummary(String observer, boolean success, GrapeRankError error, Integer rounds,
                  @JsonProperty("duration_seconds") double durationSeconds,
                  Map<String, Map<Integer, Integer>> countValues,
                  @JsonInclude(JsonInclude.Include.NON_NULL) String algorithm,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Integer revision) {

    static RunSummary of(GrapeRankResult run, String observer, double verifiedLine, Collection<Integer> compromised,
                         String algorithm, Integer revision, Integer flaggedReporters) {
        return new RunSummary(observer, run.success(), run.error(), run.rounds(), run.durationSeconds(),
                TierCounts.of(run.scores(), verifiedLine, compromised, flaggedReporters), algorithm, revision);
    }

    /** A run that produced no result: the only message it sends. */
    static RunSummary failed(GrapeRankError error, String algorithm, Integer revision) {
        return new RunSummary(null, false, error, null, 0.0, null, algorithm, revision);
    }
}
