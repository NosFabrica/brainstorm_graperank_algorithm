package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.PostRun;
import com.nosfabrica.graperank.db.PubkeyRelationshipsCache;
import com.nosfabrica.graperank.db.ReachableUser;
import com.nosfabrica.graperank.db.RelationshipInfo;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Which scorecards the server stores: any persisted field that differs from what is stored,
 * or that nothing is stored for. */
class WriteSetTest {

    private static ScoreCard card(double influence, int hops, int trustedFollowers) {
        ScoreCard card = new ScoreCard("observer", "x", hops);
        card.setInfluence(influence);
        card.setTrustedFollowers(trustedFollowers);
        return card;
    }

    private static final double FLOOR = 0.0001;

    private static final int X = 7;

    private static List<String> named(List<Integer> ids) {
        return ids.stream().map(id -> id == X ? "x" : "?").toList();
    }

    private static List<String> writeSet(ScoreCard card, StoredScore stored) {
        return named(PostRun.writeIds(
                Map.of(X, card), stored == null ? Map.of() : Map.of(X, stored), FLOOR));
    }

    private static List<String> clearSet(ScoreCard card, StoredScore stored) {
        return named(PostRun.clearIds(
                Map.of(X, card), stored == null ? Map.of() : Map.of(X, stored), FLOOR));
    }

    @Test
    void skipsWhenEveryFieldMatches() {
        assertEquals(List.of(), writeSet(card(0.5, 2, 7), new StoredScore(0.5, 2L, 7L)));
    }

    @Test
    void writesAnyInfluenceThatLeftTheDeadZone() {
        // Same rounded value: still written, so the stored value follows the held one.
        assertEquals(List.of("x"), writeSet(card(0.5012, 2, 7), new StoredScore(0.4991, 2L, 7L)));
    }

    @Test
    void writesARoundedInfluenceChange() {
        assertEquals(List.of("x"), writeSet(card(0.51, 2, 7), new StoredScore(0.5, 2L, 7L)));
    }

    @Test
    void writesAHopsChangeWithTheSameInfluence() {
        assertEquals(List.of("x"), writeSet(card(0.5, 3, 7), new StoredScore(0.5, 2L, 7L)));
    }

    @Test
    void writesATrustedFollowersChangeWithTheSameInfluence() {
        assertEquals(List.of("x"), writeSet(card(0.5, 2, 8), new StoredScore(0.5, 2L, 7L)));
    }

    @Test
    void writesANodeNeo4jHoldsNothingFor() {
        assertEquals(List.of("x"), writeSet(card(0.5, 2, 0), null));
    }

    @Test
    void writesAMissingOrNonIntegerStoredCount() {
        assertEquals(List.of("x"), writeSet(card(0.5, 2, 7), new StoredScore(0.5, 2L, null)));
        assertEquals(List.of("x"), writeSet(card(0.5, 2, 7), new StoredScore(0.5, null, 7L)));
    }

    @Test
    void writesAScorecardOutsideTheReachableSet() {
        assertEquals(List.of("x"), writeSet(card(1.0, 999, 0), null));
    }

    @Test
    void doesNotWriteATailScoreNeo4jDoesNotHold() {
        assertEquals(List.of(), writeSet(card(0.00005, 6, 0), null));
        assertEquals(List.of(), writeSet(card(0.0, 6, 0), null));
        assertEquals(List.of(), clearSet(card(0.0, 6, 0), null));
    }

    @Test
    void clearsAStoredScoreThatFellToTheFloor() {
        StoredScore stored = new StoredScore(0.003, 6L, 1L);
        assertEquals(List.of(), writeSet(card(0.0001, 6, 0), stored));
        assertEquals(List.of("x"), clearSet(card(0.0001, 6, 0), stored));
    }

    @Test
    void clearsAPartlyStoredTailNode() {
        assertEquals(List.of("x"), clearSet(card(0.0, 6, 0), new StoredScore(null, 6L, null)));
    }

    @Test
    void theWriteSetTakesAnyScoreAboveTheFloorAndNeverClearsIt() {
        assertEquals(List.of("x"), writeSet(card(0.00011, 6, 0), null));
        assertEquals(List.of(), clearSet(card(0.00011, 6, 0), new StoredScore(0.003, 6L, 1L)));
    }

    @Test
    void floorOverrideDefaultsAndRejectsNonsense() {
        assertEquals(0.0001, Constants.persistFloor(null));
        assertEquals(0.0, Constants.persistFloor("0"));
        assertThrows(IllegalStateException.class, () -> Constants.persistFloor("x"));
        assertThrows(IllegalStateException.class, () -> Constants.persistFloor("0.001"));
    }

    @Test
    void aFirstRunWritesEveryScorecardAboveTheFloor() {
        PubkeyResult result = new PubkeyRun(
                observer -> Map.of("observer", new ReachableUser(0, null, null, null), "near", new ReachableUser(1, null, null, null)),
                new NoEdges()).graperankAllSteps("observer");
        long above = result.scorecards().values().stream().filter(c -> c.getInfluence() > FLOOR).count();
        assertEquals(above, result.writePubkeys().size());
        assertEquals(FLOOR, result.persistFloor());
    }

    private static final class NoEdges implements PubkeyRelationshipsCache {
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
    }
}
