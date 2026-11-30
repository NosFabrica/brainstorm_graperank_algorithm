package com.nosfabrica.graperank.grape;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdGrapeRankResultTest {

    private static final String OBSERVER = "a".repeat(64);

    private static IdGrapeRankResult result() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        ScoreCard observer = new ScoreCard(null, null, 0.0);
        observer.setContext(null);
        cards.put(1, observer);
        ScoreCard alice = new ScoreCard(null, null, 1.0);
        alice.setContext(null);
        alice.setInfluence(0.5);
        cards.put(2, alice);
        IdGrapeRankResult result = new IdGrapeRankResult(cards, 7, 1.5, true, List.of(2), List.of(), null);
        result.setNeo4jWriteIds(List.of(2));
        result.setNeo4jClearIds(List.of());
        result.setNeo4jPersistFloor(0.0001);
        result.setObserver(OBSERVER);
        return result;
    }

    @Test
    void usersAreNamedByIdAndNoPubkeyIsRepeated() throws Exception {
        String json = new ObjectMapper().writeValueAsString(result());
        JsonNode node = new ObjectMapper().readTree(json);

        assertEquals(OBSERVER, node.get("observer").asText());
        assertEquals(0.5, node.get("scorecardsById").get("2").get("influence").asDouble());
        assertEquals(1, node.get("scorecardsById").get("2").get("hops").asInt());
        for (String gone : new String[]{"observer", "observee", "context"}) {
            assertFalse(node.get("scorecardsById").get("2").has(gone), gone);
        }
        assertEquals(2, node.get("changedScoreIds").get(0).asInt());
        assertEquals(0, node.get("droppedBelowCutoffIds").size());
        assertEquals(2, node.get("neo4jWriteIds").get(0).asInt());
        assertEquals(0, node.get("neo4jClearIds").size());
        assertEquals(7, node.get("rounds").asInt());
        assertTrue(node.get("success").asBoolean());
        assertEquals(0.0001, node.get("neo4jPersistFloor").asDouble());
        assertEquals(json.indexOf(OBSERVER), json.lastIndexOf(OBSERVER));
        for (String pubkeyField : new String[]{"scorecards", "changedScorePubkeys", "droppedBelowCutoffPubkeys",
                "neo4jWritePubkeys", "neo4jClearPubkeys"}) {
            assertTrue(node.get(pubkeyField).isNull(), pubkeyField);
        }
    }

    @Test
    void aWriteListThatWasNotComputedStaysAbsent() throws Exception {
        IdGrapeRankResult result = result();
        result.setNeo4jWriteIds(null);
        assertTrue(new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(result)).get("neo4jWriteIds").isNull());
    }
}
