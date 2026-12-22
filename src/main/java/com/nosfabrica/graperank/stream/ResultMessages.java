package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.grape.GrapeRankError;
import com.nosfabrica.graperank.grape.GrapeRankResult;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** Which message each result queue is sent: only the part of a run its consumer acts on. */
final class ResultMessages {

    static final String SUMMARY_QUEUE = "run:summary";
    static final String ASSERTIONS_QUEUE = "run:assertions";
    static final String SCORECARDS_QUEUE = "run:scorecards";

    private static final ObjectMapper mapper = new ObjectMapper();

    private ResultMessages() {}

    /** JSON by queue, for a run whose algorithm is not named. */
    static Map<String, String> of(GrapeRankResult run, String observer, double verifiedLine,
                                  Collection<Integer> compromised, boolean fullScores) throws JsonProcessingException {
        return of(run, observer, verifiedLine, compromised, fullScores, null, null);
    }

    /** JSON by queue. [algorithm], [revision]: what scored the run, named in its summary. */
    static Map<String, String> of(GrapeRankResult run, String observer, double verifiedLine,
                                  Collection<Integer> compromised, boolean fullScores,
                                  String algorithm, Integer revision) throws JsonProcessingException {
        Map<String, String> messages = new LinkedHashMap<>();
        messages.put(SUMMARY_QUEUE, json(RunSummary.of(run, observer, verifiedLine, compromised, algorithm, revision)));
        messages.put(ASSERTIONS_QUEUE, json(RunAssertions.of(run, observer)));
        messages.put(SCORECARDS_QUEUE, json(RunScorecards.of(run, observer, fullScores)));
        return messages;
    }

    /** A failed run's message for the summary queue, small enough to be queued without a payload key. */
    static String failure(int privateId, GrapeRankError error) throws JsonProcessingException {
        return failure(privateId, error, null, null);
    }

    /** [algorithm], [revision]: what refused or failed the run, when it got that far. */
    static String failure(int privateId, GrapeRankError error, String algorithm, Integer revision)
            throws JsonProcessingException {
        return mapper.writeValueAsString(Map.of("private_id", privateId, "result",
                RunSummary.failed(error, algorithm, revision)));
    }

    private static String json(Record message) throws JsonProcessingException {
        return mapper.writeValueAsString(Map.of("result", message));
    }
}
