package com.nosfabrica.graperank.grape;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.db.PubkeyRelationshipsCache;
import com.nosfabrica.graperank.db.PubkeyIncoming;
import com.nosfabrica.graperank.db.RelationshipInfo;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The id implementation must reproduce {@link ReferenceGrapeRank}, swept in the same User id order, exactly: every scorecard
 * field, the scorecard map's iteration order, rounds and the changed / dropped lists. */
class GrapeRankEquivalenceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    @ParameterizedTest
    @CsvSource({
            "1, 50, 5, true",
            "2, 400, 20, true",
            "3, 2500, 15, true",
            "4, 200, 10, false",
    })
    void matchesTheReferenceImplementationExactly(long seed, int users, int meanFollows, boolean connected)
            throws Exception {
        SeededGraph f = SeededGraph.of(seed, users, meanFollows, connected);
        for (GrapeRankParams params : List.of(Constants.DEFAULT_PARAMS, customParams())) {

            PubkeyRun run = new PubkeyRun(f.graph(), f.cache());
            PubkeyResult actual = run.graperankAllSteps(f.observer(), params, f.designated());
            PubkeyResult expected = new ReferenceGrapeRank(f.graph(), f.cache(), run.order())
                    .graperankAllSteps(f.observer(), params, f.designated());

            assertEquals(expected.success(), actual.success());
            assertEquals(expected.rounds(), actual.rounds());
            assertEquals(expected.changedScorePubkeys(), actual.changedScorePubkeys());
            assertEquals(expected.droppedBelowCutoffPubkeys(), actual.droppedBelowCutoffPubkeys());
            assertEquals(new ArrayList<>(expected.scorecards().keySet()),
                    new ArrayList<>(actual.scorecards().keySet()));
            for (Map.Entry<String, ScoreCard> entry : expected.scorecards().entrySet()) {
                assertEquals(MAPPER.writeValueAsString(entry.getValue()),
                        MAPPER.writeValueAsString(actual.scorecards().get(entry.getKey())), entry.getKey());
                assertSameDoubles(entry.getValue(), actual.scorecards().get(entry.getKey()));
            }
        }
    }

    /** Within each window of in-flight fetches the earliest-started batch sleeps longest, so batches
     * finish out of the order they started in; the result must still match the reference.
     * 6,000 reachable users + 1 unreachable designated key = 7 batches, 4 fetched at once. */
    @Test
    void matchesTheReferenceWhenBatchesCompleteOutOfOrder() throws Exception {
        SeededGraph f = SeededGraph.of(5, 6000, 8, true);
        AtomicInteger started = new AtomicInteger();
        List<Integer> finished = Collections.synchronizedList(new ArrayList<>());
        PubkeyRelationshipsCache slow = new DelegatingCache(f.cache()) {
            @Override
            public PubkeyIncoming getIncomingBulk(List<String> batch) {
                int call = started.getAndIncrement();
                try {
                    Thread.sleep(10L * (3 - call % 4));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                PubkeyIncoming incoming = super.getIncomingBulk(batch);
                finished.add(call);
                return incoming;
            }
        };

        PubkeyRun run = new PubkeyRun(f.graph(), slow);
        PubkeyResult actual = run.graperankAllSteps(f.observer(), Constants.DEFAULT_PARAMS, f.designated());
        PubkeyResult expected = new ReferenceGrapeRank(f.graph(), f.cache(), run.order())
                .graperankAllSteps(f.observer(), Constants.DEFAULT_PARAMS, f.designated());

        List<Integer> inOrder = new ArrayList<>(finished);
        Collections.sort(inOrder);
        assertNotEquals(inOrder, finished, "batches should have finished out of order");
        assertEquals(MAPPER.writeValueAsString(expected.scorecards()),
                MAPPER.writeValueAsString(actual.scorecards()));
        assertEquals(expected.rounds(), actual.rounds());
        assertEquals(expected.changedScorePubkeys(), actual.changedScorePubkeys());
        assertEquals(expected.droppedBelowCutoffPubkeys(), actual.droppedBelowCutoffPubkeys());
    }

    @Test
    void aFailedFetchFailsTheRun() {
        SeededGraph f = SeededGraph.of(6, 3000, 5, true);
        PubkeyRelationshipsCache failing = new DelegatingCache(f.cache()) {
            @Override
            public List<RelationshipInfo> getIncomingFollowsBulk(List<String> batch) {
                throw new IllegalStateException("redis down");
            }
        };

        IllegalStateException e = assertThrows(IllegalStateException.class, () ->
                new PubkeyRun(f.graph(), failing).graperankAllSteps(f.observer()));
        assertEquals("redis down", e.getMessage());
    }

    /** An Error on a fetch thread (e.g. OutOfMemoryError) must reach the caller unwrapped. */
    @Test
    void anErrorOnAFetchThreadIsNotWrapped() {
        SeededGraph f = SeededGraph.of(7, 3000, 5, true);
        PubkeyRelationshipsCache failing = new DelegatingCache(f.cache()) {
            @Override
            public List<RelationshipInfo> getIncomingMutesBulk(List<String> batch) {
                throw new FetchError();
            }
        };

        assertThrows(FetchError.class, () ->
                new PubkeyRun(f.graph(), failing).graperankAllSteps(f.observer()));
    }

    private static final class FetchError extends Error {}

    private static class DelegatingCache implements PubkeyRelationshipsCache {
        private final PubkeyRelationshipsCache delegate;

        DelegatingCache(PubkeyRelationshipsCache delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<RelationshipInfo> getIncomingFollowsBulk(List<String> batch) {
            return delegate.getIncomingFollowsBulk(batch);
        }

        @Override
        public List<RelationshipInfo> getIncomingMutesBulk(List<String> batch) {
            return delegate.getIncomingMutesBulk(batch);
        }

        @Override
        public List<RelationshipInfo> getIncomingReportsBulk(List<String> batch) {
            return delegate.getIncomingReportsBulk(batch);
        }

        @Override
        public java.util.Map<String, java.util.Set<String>> getDesignationsBulk(List<String> designators) {
            return delegate.getDesignationsBulk(designators);
        }
    }

    // JSON prints doubles shortest-round-trip, so it is exact already; this also covers -0.0 vs 0.0.
    private static void assertSameDoubles(ScoreCard expected, ScoreCard actual) {
        double[] e = {expected.getHops(), expected.getAverageScore(), expected.getInput(), expected.getConfidence(),
                expected.getInfluence(), expected.getTrustedFollowers(), expected.getTrustedReporters(),
                expected.getTrustedMuters()};
        double[] a = {actual.getHops(), actual.getAverageScore(), actual.getInput(), actual.getConfidence(),
                actual.getInfluence(), actual.getTrustedFollowers(), actual.getTrustedReporters(),
                actual.getTrustedMuters()};
        for (int i = 0; i < e.length; i++) {
            assertEquals(Double.doubleToRawLongBits(e[i]), Double.doubleToRawLongBits(a[i]), expected.getObservee());
        }
    }

    private static GrapeRankParams customParams() {
        return new GrapeRankParams(0.3, 0.7, 1.0, 0.05, -0.2, 0.4, -0.3, 0.6, 0.8, 0.05, 0.2, 0.03);
    }
}
