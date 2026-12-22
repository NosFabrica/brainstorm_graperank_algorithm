package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.db.StoredScores;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class RememberedScoresTest {

    private static final int OBSERVER = 1;
    private static final StoredScore TEN = new StoredScore(0.5, 2L, 7L);
    private static final StoredScore TWENTY = new StoredScore(0.25, 3L, 0L);
    private static final StoredScore NINETY = new StoredScore(0.95, 999L, 0L);

    /** A store that counts its reads. `scoresOf` holds 10 and 20; 90 is only found when asked for. */
    private static final class CountingStore implements StoredScores {
        int readsOfAll;
        final List<List<Integer>> lookups = new ArrayList<>();

        @Override
        public Map<Integer, StoredScore> scoresOf(int observer) {
            readsOfAll++;
            return new HashMap<>(Map.of(10, TEN, 20, TWENTY));
        }

        @Override
        public Map<Integer, StoredScore> scoresFor(int observer, Collection<Integer> observees) {
            lookups.add(observees.stream().sorted().toList());
            Map<Integer, StoredScore> out = new HashMap<>();
            if (observees.contains(90)) out.put(90, NINETY);
            return out;
        }
    }

    private final CountingStore store = new CountingStore();
    private final RememberedScores scores = new RememberedScores(store);

    @Test
    void anObserversScoresAreReadOnceHoweverOftenTheyAreAsked() {
        assertEquals(Map.of(10, TEN, 20, TWENTY), scores.scoresOf(OBSERVER));
        assertEquals(Map.of(10, TEN, 20, TWENTY), scores.scoresOf(OBSERVER));

        assertEquals(1, store.readsOfAll);
    }

    @Test
    void aScoreItHoldsIsAnsweredWithoutAskingTheStore() {
        scores.scoresOf(OBSERVER);

        assertEquals(Map.of(20, TWENTY), scores.scoresFor(OBSERVER, List.of(20)));
        assertEquals(List.of(), store.lookups);
    }

    @Test
    void onlyWhatItDoesNotHoldIsAskedOfTheStoreAndOnlyOnce() {
        scores.scoresOf(OBSERVER);

        assertEquals(Map.of(10, TEN, 90, NINETY), scores.scoresFor(OBSERVER, List.of(10, 90, 91)));
        assertEquals(Map.of(90, NINETY), scores.scoresFor(OBSERVER, List.of(90, 91)));

        assertEquals(List.of(List.of(90, 91)), store.lookups);
    }

    @Test
    void everythingReadDuringTheRunIsHeld() {
        scores.scoresOf(OBSERVER);
        scores.scoresFor(OBSERVER, List.of(90, 91));

        assertSame(TEN, scores.held(10));
        assertSame(TWENTY, scores.held(20));
        assertSame(NINETY, scores.held(90));
        assertNull(scores.held(91));
    }

    @Test
    void nothingIsReadUntilItIsAsked() {
        assertNull(scores.held(10));
        assertEquals(0, store.readsOfAll);
    }
}
