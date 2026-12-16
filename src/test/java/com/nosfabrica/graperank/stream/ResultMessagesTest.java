package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.grape.IdGrapeRankResult;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

class ResultMessagesTest {

    private static final String OBSERVER = "a".repeat(64);

    private static ScoreCard card(double influence, int hops, int reporters) {
        ScoreCard card = new ScoreCard(null, null, hops);
        card.setContext(null);
        card.setInfluence(influence);
        card.setTrustedReporters(reporters);
        return card;
    }

    /** 1 the Observer, 2 changed, 3 unchanged, 4 rounds up to the cutoff, 5 stored but not
     * publishable, 6 at the floor, 7 fell to 0. */
    private static IdGrapeRankResult run() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(1.0, 0, 0));
        cards.put(2, card(0.3, 1, 0));
        cards.put(3, card(0.1, 2, 0));
        cards.put(4, card(0.0151, 2, 0));
        cards.put(5, card(0.005, 3, 2));
        cards.put(6, card(0.0001, 3, 0));
        cards.put(7, card(0.0, 999, 0));
        IdGrapeRankResult run = new IdGrapeRankResult(cards, 8, 1.5, true, List.of(2, 7), List.of(7), null);
        run.setNeo4jWriteIds(List.of(2, 5));
        run.setNeo4jClearIds(List.of(7));
        run.setNeo4jPersistFloor(0.0001);
        run.setObserver(OBSERVER);
        return run;
    }

    private static JsonNode message(String queue, boolean full, List<Integer> compromised) throws Exception {
        return new ObjectMapper().readTree(ResultMessages.of(run(), 0.02, compromised, full).get(queue)).get("result");
    }

    private static Set<String> cards(JsonNode result) {
        Set<String> ids = new TreeSet<>();
        result.get("scorecardsById").fieldNames().forEachRemaining(ids::add);
        return ids;
    }

    @Test
    void everyQueueGetsAMessageNamingTheObserver() throws Exception {
        Map<String, String> messages = ResultMessages.of(run(), 0.02, List.of(), false);
        assertEquals(List.of("results_message_queue", "nostr_results_message_queue", "write_neo4j_message_queue"),
                new ArrayList<>(messages.keySet()));
        for (String json : messages.values()) {
            JsonNode result = new ObjectMapper().readTree(json).get("result");
            assertEquals(OBSERVER, result.get("observer").asText());
            assertTrue(result.get("success").asBoolean());
        }
    }

    @Test
    void theResultsQueueGetsCountsAndNoCards() throws Exception {
        JsonNode result = message(ResultMessages.RESULTS_QUEUE, false, List.of());
        assertFalse(result.has("scorecardsById"));
        JsonNode counts = result.get("countValues");
        assertEquals("{\"0\":1}", counts.get("high").toString());
        assertEquals("{\"1\":1}", counts.get("medium_high").toString());
        assertEquals("{\"2\":1}", counts.get("medium").toString());
        assertEquals("{}", counts.get("medium_low").toString());
        assertEquals("{\"2\":1,\"3\":1,\"999\":1}", counts.get("low").toString());
        assertEquals("{\"3\":1}", counts.get(TierCounts.FLAGGED).toString());
        assertEquals(8, result.get("rounds").asInt());
    }

    @Test
    void aCompromisedUserIsCountedInNoTier() throws Exception {
        JsonNode counts = message(ResultMessages.RESULTS_QUEUE, false, List.of(2)).get("countValues");
        assertEquals("{}", counts.get("medium_high").toString());
    }

    @Test
    void thePublishQueueGetsEveryCardTheServerCouldPublish() throws Exception {
        JsonNode result = message(ResultMessages.PUBLISH_QUEUE, false, List.of());
        assertEquals(Set.of("1", "2", "3", "4"), cards(result));
        assertEquals("[2]", result.get("changedScoreIds").toString());
        assertEquals(0.02, result.get("publishCutoff").asDouble());
    }

    @Test
    void theScoresQueueGetsOnlyWhatChanged() throws Exception {
        JsonNode result = message(ResultMessages.SCORES_QUEUE, false, List.of());
        assertEquals(Set.of("2", "5"), cards(result));
        assertEquals("[7]", result.get("neo4jClearIds").toString());
        assertFalse(result.get("fullScores").asBoolean());
    }

    @Test
    void aFullRequestGetsEveryScoreAboveTheFloor() throws Exception {
        JsonNode result = message(ResultMessages.SCORES_QUEUE, true, List.of());
        assertEquals(Set.of("1", "2", "3", "4", "5"), cards(result));
        assertEquals("[7]", result.get("neo4jClearIds").toString());
        assertTrue(result.get("fullScores").asBoolean());
    }

    @Test
    void tiersMatchTheServersFallthrough() {
        assertEquals("high", TierCounts.tierOf(0.50, 0, 0.02));
        assertEquals("medium_high", TierCounts.tierOf(0.20, 0, 0.02));
        assertEquals("medium", TierCounts.tierOf(0.07, 0, 0.02));
        assertEquals("medium_low", TierCounts.tierOf(0.03, 5, 0.02));
        // On the line is below it; a stricter line drops whole bands.
        assertEquals("low", TierCounts.tierOf(0.02, 1, 0.02));
        assertEquals(TierCounts.FLAGGED, TierCounts.tierOf(0.02, 2, 0.02));
        assertEquals("low", TierCounts.tierOf(0.3, 0, 0.5));
    }
}
