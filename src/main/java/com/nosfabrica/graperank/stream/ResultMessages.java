package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.IdGrapeRankResult;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What each result queue is sent: only the part of a run its consumer acts on. */
final class ResultMessages {

    static final String RESULTS_QUEUE = "results_message_queue";
    static final String PUBLISH_QUEUE = "nostr_results_message_queue";
    static final String SCORES_QUEUE = "write_neo4j_message_queue";

    // The server rounds to 2 decimals and applies the cutoff itself; one rank step of margin
    // keeps every card it could round up.
    static final double PUBLISH_MARGIN = 0.01;

    private static final ObjectMapper mapper = new ObjectMapper();

    private ResultMessages() {}

    /** JSON by queue. `fullScores`: the server asked for every score above the persist floor,
     * not only the changed ones. */
    static Map<String, String> of(IdGrapeRankResult run, double verifiedLine, Collection<Integer> compromised,
                                  boolean fullScores) throws JsonProcessingException {
        Map<Integer, ScoreCard> cards = run.getScorecardsById();

        Map<String, Object> results = common(run);
        results.put("error", run.getError());
        results.put("rounds", run.getRounds());
        results.put("duration_seconds", run.getDurationSeconds());
        results.put("countValues", TierCounts.of(cards, verifiedLine, compromised));

        Map<Integer, ScoreCard> publishable = new LinkedHashMap<>();
        double floor = run.getNeo4jPersistFloor();
        Map<Integer, ScoreCard> stored = new LinkedHashMap<>();
        cards.forEach((id, card) -> {
            if (card.getInfluence() >= Constants.PUBLISH_CUTOFF - PUBLISH_MARGIN) publishable.put(id, card);
            if (fullScores && card.getInfluence() > floor) stored.put(id, card);
        });
        if (!fullScores) {
            List<Integer> changed = run.getNeo4jWriteIds();
            for (Integer id : changed) stored.put(id, cards.get(id));
        }

        Map<String, Object> publish = common(run);
        publish.put("publishCutoff", Constants.PUBLISH_CUTOFF);
        publish.put("scorecardsById", publishable);
        publish.put("changedScoreIds", run.getChangedScoreIds().stream().filter(publishable::containsKey).toList());

        Map<String, Object> scores = common(run);
        scores.put("fullScores", fullScores);
        scores.put("scorecardsById", stored);
        scores.put("neo4jClearIds", run.getNeo4jClearIds());

        Map<String, String> messages = new LinkedHashMap<>();
        messages.put(RESULTS_QUEUE, json(results));
        messages.put(PUBLISH_QUEUE, json(publish));
        messages.put(SCORES_QUEUE, json(scores));
        return messages;
    }

    private static Map<String, Object> common(IdGrapeRankResult run) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("observer", run.getObserver());
        fields.put("success", run.isSuccess());
        return fields;
    }

    private static String json(Map<String, Object> result) throws JsonProcessingException {
        return mapper.writeValueAsString(Map.of("result", result));
    }
}
