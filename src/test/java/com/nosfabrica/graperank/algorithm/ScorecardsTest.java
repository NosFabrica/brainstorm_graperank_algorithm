package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A run's Scorecards as the pipeline carries them: Influence, hops and the extras an algorithm declares. */
class ScorecardsTest {

    private static Scorecards two() {
        return new Scorecards(new int[] {7, 9}, new double[] {0.4, 0.0}, new int[] {1, 999})
                .withExtra("trusted_followers", new int[] {12, 0})
                .withExtra("zaps", new int[] {3, 1});
    }

    @Test
    void aRowIsReadByItsPlaceAndAnExtraByItsName() {
        Scorecards scores = two();

        assertEquals(2, scores.size());
        assertEquals(9, scores.id(1));
        assertEquals(0.4, scores.influence(0));
        assertEquals(999, scores.hops(1));
        assertEquals(3, scores.extra("zaps", 0));
        assertEquals(List.of("trusted_followers", "zaps"), scores.extraNames());
    }

    @Test
    void anExtraTheAlgorithmDoesNotGiveReadsAsZero() {
        assertEquals(0, two().extra("trusted_reporters", 0));
    }

    @Test
    void onlyDeclaredExtrasAreCarriedOn() {
        Scorecards declared = two().declared(List.of("zaps"));

        assertEquals(List.of("zaps"), declared.extraNames());
        assertEquals(0, declared.extra("trusted_followers", 0));
        assertEquals(0.4, declared.influence(0));
    }

    @Test
    void aDeclaredExtraTheRunDidNotReturnFailsIt() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> two().declared(List.of("zaps", "trusted_muters")));
        assertTrue(e.getMessage().contains("trusted_muters"), e.getMessage());
    }

    @Test
    void anInfluenceOutsideZeroToOneFailsTheRun() {
        for (double bad : new double[] {1.2, -0.1, Double.NaN}) {
            Scorecards scores = new Scorecards(new int[] {7}, new double[] {bad}, new int[] {1});
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> scores.declared(List.of()));
            assertTrue(e.getMessage().contains("user 7"), e.getMessage());
        }
    }

    @Test
    void aColumnOfAnotherLengthIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new Scorecards(new int[] {7, 9}, new double[] {0.4}, new int[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> two().withExtra("short", new int[] {1}));
    }

    @Test
    void cardsAreBuiltFromTheColumnsWhenAskedFor() {
        Map<Integer, ScoreCard> cards = two().toCards();

        assertEquals(List.of(7, 9), List.copyOf(cards.keySet()));
        assertEquals(0.4, cards.get(7).getInfluence());
        assertEquals(1, cards.get(7).getHops());
        assertEquals(12, cards.get(7).getTrustedFollowers());
    }

    @Test
    void columnsFromCardsCarryGraperanksThreeCounts() {
        ScoreCard card = new ScoreCard(null, null, 2);
        card.setInfluence(0.3);
        card.setTrustedReporters(4);
        Scorecards scores = Scorecards.of(Map.of(5, card));

        assertEquals(List.of("trusted_followers", "trusted_reporters", "trusted_muters"), scores.extraNames());
        assertEquals(4, scores.extra("trusted_reporters", 0));
        assertEquals(2, scores.hops(0));
    }
}
