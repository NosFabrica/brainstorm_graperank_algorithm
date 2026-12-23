package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.db.PubkeyGraphDB;
import com.nosfabrica.graperank.db.PubkeyRelationshipsCache;
import com.nosfabrica.graperank.db.ReachableUser;
import com.nosfabrica.graperank.db.RelationshipInfo;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.grape.GrapeRankResult;
import com.nosfabrica.graperank.grape.PubkeyResult;
import com.nosfabrica.graperank.grape.PubkeyRun;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the pipeline works out after any algorithm has scored: which scores to publish again,
 * store and clear. The publish cutoff is 0.02, compared on the two-decimal rounded score. */
class PostRunTest {

    private static ScoreCard card(double influence) {
        ScoreCard card = new ScoreCard(null, null, 2);
        card.setInfluence(influence);
        return card;
    }

    private static StoredScore stored(double influence) {
        return new StoredScore(influence, 2L, 0L);
    }

    private static GrapeRankResult complete(Map<Integer, ScoreCard> cards, Map<Integer, StoredScore> stored) {
        return PostRun.complete(new ScoredRun(cards, 3, true, null), stored::get, System.currentTimeMillis());
    }

    @Test
    void aScoreIsPublishedAgainWhenItsRoundedValueMoved() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(0.52));     // 0.50 -> 0.52
        cards.put(2, card(0.5012));   // 0.4991 -> 0.5012: both round to 0.50
        cards.put(3, card(0.0195));   // 0.0149 -> 0.0195: rounds up onto the cutoff

        GrapeRankResult result = complete(cards, Map.of(1, stored(0.50), 2, stored(0.4991), 3, stored(0.0149)));

        assertEquals(List.of(1, 3), result.changedScoreIds());
    }

    private static GrapeRankResult completeKnowingAllStored(Map<Integer, ScoreCard> cards, boolean success,
                                                           Map<Integer, StoredScore> stored) {
        return PostRun.complete(new ScoredRun(cards, 3, success, null), stored::get, System.currentTimeMillis(),
                stored.keySet(), 1_700_000_000_000L);
    }

    @Test
    void aStoredScoreForSomeoneTheRunNoLongerScoresIsNamedAsUnreached() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(0.5));
        cards.put(2, card(0.0));    // scored, at the floor: cleared the usual way, not as unreached

        GrapeRankResult result = completeKnowingAllStored(cards, true,
                Map.of(1, stored(0.5), 2, stored(0.3), 7, stored(0.4), 9, stored(0.02)));

        assertEquals(List.of(7, 9), result.unreachedIds().stream().sorted().toList());
        assertEquals(List.of(2), result.clearIds());
        assertEquals(1_700_000_000_000L, result.graphAsOfMillis());
    }

    @Test
    void aRunThatReachedNobodyNamesNoOneAsUnreached() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(1.0));

        GrapeRankResult result = completeKnowingAllStored(cards, false, Map.of(1, stored(1.0), 7, stored(0.4)));

        assertEquals(List.of(), result.unreachedIds());
    }

    @Test
    void aRunThatDoesNotKnowEverythingStoredNamesNoOneAsUnreached() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(0.5));

        GrapeRankResult result = complete(cards, Map.of(1, stored(0.5), 7, stored(0.4)));

        assertEquals(List.of(), result.unreachedIds());
        assertEquals(null, result.graphAsOfMillis());
    }

    @Test
    void aUserScoredForTheFirstTimeIsPublishedOnlyAtOrAboveTheCutoff() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(0.3));
        cards.put(2, card(0.0149));

        assertEquals(List.of(1), complete(cards, Map.of()).changedScoreIds());
    }

    @Test
    void aScoreThatFellBelowTheCutoffIsDroppedNotPublishedAgain() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(0.01));

        GrapeRankResult result = complete(cards, Map.of(1, stored(0.3)));

        assertEquals(List.of(), result.changedScoreIds());
        assertEquals(List.of(1), result.droppedBelowCutoffIds());
    }

    @Test
    void itCarriesTheAlgorithmsScoresAndOutcomeUnchanged() {
        Map<Integer, ScoreCard> cards = new LinkedHashMap<>();
        cards.put(1, card(0.3));

        GrapeRankResult result = complete(cards, Map.of());

        assertEquals(cards, result.scorecardsById());
        assertEquals(3, result.rounds());
        assertEquals(true, result.success());
        assertEquals(List.of(1), result.writeIds());
        assertEquals(List.of(), result.clearIds());
        assertEquals(0.0001, result.persistFloor());
    }

    /** An Observer with 0.5 stored for themself, scored at [influence] by an algorithm that reads no input. */
    private static PubkeyResult scoredWithoutReadingAnything(double influence) {
        PubkeyGraphDB graph = observer -> Map.of("observer", new ReachableUser(0, 0.5, 2L, 0L));
        PubkeyRelationshipsCache none = new PubkeyRelationshipsCache() {
            @Override
            public List<RelationshipInfo> getIncomingFollowsBulk(List<String> pubkeys) {
                return List.of();
            }

            @Override
            public List<RelationshipInfo> getIncomingMutesBulk(List<String> pubkeys) {
                return List.of();
            }

            @Override
            public List<RelationshipInfo> getIncomingReportsBulk(List<String> pubkeys) {
                return List.of();
            }
        };
        ProbeAlgorithm algorithm = new ProbeAlgorithm("probe", new Declaration(true, Set.of(Input.FOLLOW_WALK), List.of(), null),
                // The walk tells the fixture who the Observer is; the algorithm reads no stored score.
                (request, context) -> context.graph().walk(request.observer()),
                request -> Map.of(request.observer(), card(influence)));
        return new PubkeyRun(graph, none).run(algorithm, algorithm.defaultParams(), "observer", List.of(), List.of());
    }

    @Test
    void anAlgorithmThatReadsNoStoredScoresStillHasItsScoresComparedWithThem() {
        assertEquals(List.of(), scoredWithoutReadingAnything(0.5).writePubkeys());
        assertEquals(List.of("observer"), scoredWithoutReadingAnything(0.6).writePubkeys());
        assertEquals(List.of("observer"), scoredWithoutReadingAnything(0.6).changedScorePubkeys());
    }
}
