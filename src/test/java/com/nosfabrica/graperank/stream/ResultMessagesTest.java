package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.exceptions.ErrorCode;
import com.nosfabrica.graperank.grape.GrapeRankError;
import com.nosfabrica.graperank.grape.GrapeRankResult;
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
    private static GrapeRankResult run() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(1.0, 0, 0));
        cards.put(2, card(0.3, 1, 0));
        cards.put(3, card(0.1, 2, 0));
        cards.put(4, card(0.0151, 2, 0));
        cards.put(5, card(0.005, 3, 2));
        cards.put(6, card(0.0001, 3, 0));
        cards.put(7, card(0.0, 999, 0));
        return new GrapeRankResult(cards, 8, 1.5, true, List.of(2, 7), List.of(7), List.of(2, 5), List.of(7),
                0.0001, null);
    }

    private static JsonNode message(String queue, boolean full, List<Integer> compromised) throws Exception {
        return new ObjectMapper().readTree(ResultMessages.of(run(), OBSERVER, 0.02, compromised, full).get(queue)).get("result");
    }

    private static Set<String> cards(JsonNode result) {
        Set<String> ids = new TreeSet<>();
        result.get("scorecardsById").fieldNames().forEachRemaining(ids::add);
        return ids;
    }

    @Test
    void everyQueueGetsAMessageNamingTheObserver() throws Exception {
        Map<String, String> messages = ResultMessages.of(run(), OBSERVER, 0.02, List.of(), false);
        assertEquals(List.of("run:summary", "run:assertions", "run:scorecards"),
                new ArrayList<>(messages.keySet()));
        for (String json : messages.values()) {
            JsonNode result = new ObjectMapper().readTree(json).get("result");
            assertEquals(OBSERVER, result.get("observer").asText());
            assertTrue(result.get("success").asBoolean());
        }
    }

    @Test
    void theResultsQueueGetsCountsAndNoCards() throws Exception {
        JsonNode result = message(ResultMessages.SUMMARY_QUEUE, false, List.of());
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
        JsonNode counts = message(ResultMessages.SUMMARY_QUEUE, false, List.of(2)).get("countValues");
        assertEquals("{}", counts.get("medium_high").toString());
    }

    @Test
    void thePublishQueueGetsEveryCardTheServerCouldPublish() throws Exception {
        JsonNode result = message(ResultMessages.ASSERTIONS_QUEUE, false, List.of());
        assertEquals(Set.of("1", "2", "3", "4"), cards(result));
        assertEquals("[2]", result.get("changedScoreIds").toString());
        assertEquals(0.02, result.get("publishCutoff").asDouble());
    }

    @Test
    void theScoresQueueGetsOnlyWhatChanged() throws Exception {
        JsonNode result = message(ResultMessages.SCORECARDS_QUEUE, false, List.of());
        assertEquals("[2,5]", result.get("columns").get("ids").toString());
        assertEquals("[1,3]", result.get("columns").get("hops").toString());
        assertEquals("[7]", result.get("clearIds").toString());
        assertFalse(result.get("fullScores").asBoolean());
    }

    @Test
    void aFullRequestGetsEveryScoreAboveTheFloor() throws Exception {
        JsonNode result = message(ResultMessages.SCORECARDS_QUEUE, true, List.of());
        assertEquals("[1,2,3,4,5]", result.get("columns").get("ids").toString());
        assertEquals("[7]", result.get("clearIds").toString());
        assertTrue(result.get("fullScores").asBoolean());
    }

    @Test
    void aPublishedCardCarriesHopsInfluenceAndTheRunsExtrasOnly() throws Exception {
        JsonNode result = message(ResultMessages.ASSERTIONS_QUEUE, true, List.of());
        JsonNode card = result.get("scorecardsById").get("2");
        Set<String> fields = new TreeSet<>();
        card.fieldNames().forEachRemaining(fields::add);

        assertEquals(Set.of("hops", "influence", "trusted_followers", "trusted_reporters", "trusted_muters"), fields);
        assertEquals(0.3, card.get("influence").asDouble());
        assertTrue(card.get("hops").isInt());
        assertEquals("[\"trusted_followers\",\"trusted_reporters\",\"trusted_muters\"]", result.get("extras").toString());
        assertFalse(result.has("columns"));
    }

    @Test
    void theScoresQueueGetsOneArrayPerField() throws Exception {
        JsonNode result = message(ResultMessages.SCORECARDS_QUEUE, true, List.of());

        assertFalse(result.has("scorecardsById"));
        JsonNode columns = result.get("columns");
        assertEquals("[1.0,0.3,0.1,0.0151,0.005]", columns.get("influence").toString());
        assertEquals("[0,1,2,2,3]", columns.get("hops").toString());
        assertEquals("[0,0,0,0,2]", columns.get("trusted_reporters").toString());
        assertEquals("[0,0,0,0,0]", columns.get("trusted_followers").toString());
        assertEquals("[0,0,0,0,0]", columns.get("trusted_muters").toString());
        assertEquals("[\"trusted_followers\",\"trusted_reporters\",\"trusted_muters\"]", result.get("extras").toString());
    }

    @Test
    void theScoresQueueNamesTheUnreachedAndHowFreshTheGraphWas() throws Exception {
        GrapeRankResult base = run();
        GrapeRankResult run = new GrapeRankResult(base.scores(), base.rounds(), base.durationSeconds(), base.success(),
                base.changedScoreIds(), base.droppedBelowCutoffIds(), base.writeIds(), base.clearIds(),
                base.persistFloor(), base.error(), List.of(41, 42), 1_700_000_000_000L);

        JsonNode result = new ObjectMapper().readTree(
                ResultMessages.of(run, OBSERVER, 0.02, List.of(), false).get(ResultMessages.SCORECARDS_QUEUE)).get("result");

        assertEquals("[41,42]", result.get("unreachedIds").toString());
        assertEquals(1_700_000_000_000L, result.get("graphAsOf").asLong());
        assertEquals("[7]", result.get("clearIds").toString());
    }

    @Test
    void aRunThatDoesNotSayHowFreshItsGraphWasNamesNoUnreached() throws Exception {
        JsonNode result = message(ResultMessages.SCORECARDS_QUEUE, false, List.of());

        assertEquals("[]", result.get("unreachedIds").toString());
        assertFalse(result.has("graphAsOf"));
    }

    @Test
    void aFailureIsInlineAndCarriesOnlyTheError() throws Exception {
        JsonNode message = new ObjectMapper().readTree(ResultMessages.failure(5,
                new GrapeRankError(ErrorCode.NO_ELIGIBLE_USERS, "not connected")));
        assertEquals(5, message.get("private_id").asInt());
        JsonNode result = message.get("result");
        assertFalse(result.get("success").asBoolean());
        assertEquals("NO_ELIGIBLE_USERS", result.get("error").get("code").asText());
        assertTrue(result.get("countValues").isNull());
        assertTrue(result.get("observer").isNull());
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

    @Test
    void anAlgorithmThatDeclaresNoFlaggedRuleFlagsNobody() throws Exception {
        JsonNode counts = new ObjectMapper().readTree(
                ResultMessages.of(run(), OBSERVER, 0.02, List.of(), false, "probe", 1, null).get("run:summary"))
                .get("result").get("countValues");

        assertEquals("{}", counts.get(TierCounts.FLAGGED).toString());
        assertEquals("{\"2\":1,\"3\":2,\"999\":1}", counts.get("low").toString());
        assertEquals("low", TierCounts.tierOf(0.02, 9, 0.02, null));
    }

    @Test
    void anotherFlaggedRuleIsAppliedAsDeclared() {
        assertEquals("low", TierCounts.tierOf(0.02, 3, 0.02, 4));
        assertEquals(TierCounts.FLAGGED, TierCounts.tierOf(0.02, 4, 0.02, 4));
    }

    @Test
    void theSummaryNamesTheAlgorithmAndRevisionThatScoredTheRun() throws Exception {
        JsonNode result = new ObjectMapper().readTree(
                ResultMessages.of(run(), OBSERVER, 0.02, List.of(), false, "graperank", 3).get("run:summary")).get("result");

        assertEquals("graperank", result.get("algorithm").asText());
        assertEquals(3, result.get("revision").asInt());
    }

    @Test
    void theCardMessagesNameThemTooSoTheServerCanCheckTheExtras() throws Exception {
        Map<String, String> messages = ResultMessages.of(run(), OBSERVER, 0.02, List.of(), false, "graperank", 3);
        for (String queue : List.of(ResultMessages.ASSERTIONS_QUEUE, ResultMessages.SCORECARDS_QUEUE)) {
            JsonNode result = new ObjectMapper().readTree(messages.get(queue)).get("result");
            assertEquals("graperank", result.get("algorithm").asText());
            assertEquals(3, result.get("revision").asInt());
            assertFalse(message(queue, false, List.of()).has("algorithm"));
        }
    }

    @Test
    void aFailedRunNamesThemTooWhenTheyAreKnown() throws Exception {
        GrapeRankError error = new GrapeRankError(ErrorCode.NO_ELIGIBLE_USERS, "not connected");

        JsonNode known = new ObjectMapper().readTree(ResultMessages.failure(5, error, "graperank", 3)).get("result");
        JsonNode unknown = new ObjectMapper().readTree(ResultMessages.failure(5, error)).get("result");

        assertEquals("graperank", known.get("algorithm").asText());
        assertEquals(3, known.get("revision").asInt());
        assertFalse(unknown.has("algorithm"));
        assertFalse(unknown.has("revision"));
    }
}
