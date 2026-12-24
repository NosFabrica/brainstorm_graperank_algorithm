package com.nosfabrica.graperank.grape;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.ForkJoinPool;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The trust each user is reached by, worked out by hand. The unit is 1, so a ceiling is the trust
 * itself; User ids are rows, the Observer 0. */
class TrustCeilingTest {

    private static final int OBSERVER = 0;
    private static final double CLOSE = 1e-8;

    private final TrustCeiling trust = new TrustCeiling(0.85, 1.0);
    private final ScoreGraph.EdgeList edges = new ScoreGraph.EdgeList();

    private void edge(int rater, int ratee, byte kind) {
        edges.add(ratee, rater, kind);
    }

    private void follow(int rater, int... ratees) {
        for (int ratee : ratees) edge(rater, ratee, rater == OBSERVER ? ScoreGraph.OBSERVER_FOLLOW : ScoreGraph.FOLLOW);
    }

    private static ScoreGraph users(int n) {
        int[] ids = new int[n];
        Arrays.setAll(ids, i -> i);
        return new ScoreGraph(OBSERVER, ids, new double[n]);
    }

    private double[] in(ScoreGraph graph) {
        return trust.of(graph, edges.toCsr(graph.size()), null);
    }

    @Test
    void anAccountsTrustIsDividedAmongEveryoneItFollows() {
        follow(0, 1, 2);
        follow(1, 3);
        follow(2, 3, 4, 5, 6);

        double[] ceiling = in(users(7));

        assertEquals(1.0, ceiling[0], CLOSE);
        assertEquals(0.85 / 2, ceiling[1], CLOSE);
        assertEquals(0.85 * 0.425 + 0.85 * 0.425 / 4, ceiling[3], CLOSE);
        assertEquals(0.85 * 0.425 / 4, ceiling[4], CLOSE);
    }

    @Test
    void theCeilingIsTheTrustInUnits() {
        follow(0, 1, 2);
        double[] ceiling = new TrustCeiling(0.85, 1e-7).of(users(3), edges.toCsr(3), null);
        assertEquals(0.425 / 1e-7, ceiling[1], 1.0);
    }

    @Test
    void mutesAndReportsNeitherCarryTrustNorDivideIt() {
        follow(0, 1);
        edge(0, 2, ScoreGraph.MUTE);
        edge(0, 3, ScoreGraph.REPORT);

        double[] ceiling = in(users(4));

        assertEquals(0.85, ceiling[1], CLOSE);
        assertEquals(0.0, ceiling[2]);
        assertEquals(0.0, ceiling[3]);
    }

    @Test
    void aDesignationCarriesTrustAsAFollowDoes() {
        follow(0, 1);
        follow(1, 2);
        edge(1, 3, ScoreGraph.DESIGNATE);

        double[] ceiling = in(users(4));

        assertEquals(0.85 * 0.85 / 2, ceiling[2], CLOSE);
        assertEquals(0.85 * 0.85 / 2, ceiling[3], CLOSE);
    }

    @Test
    void aCompromisedKeyPassesNoTrust() {
        follow(0, 1, 2);
        follow(1, 3);
        follow(2, 4);
        ScoreGraph graph = users(5);
        graph.pin(1);
        graph.compromise(1);

        double[] ceiling = in(graph);

        assertEquals(0.0, ceiling[3]);
        assertEquals(0.85 * 0.425, ceiling[4], CLOSE);
    }

    @Test
    void aNip05PenalisedAccountPassesItsReducedShare() {
        follow(0, 1, 2);
        follow(1, 3);
        follow(2, 4);
        ScoreGraph graph = users(5);
        graph.penalize(1, Constants.NIP05_NOT_LISTED_FACTOR);
        graph.penalize(2, Constants.NIP05_IMPERSONATION_FACTOR);

        double[] ceiling = in(graph);

        assertEquals(0.425, ceiling[1], CLOSE, "what reaches it is not reduced");
        assertEquals(0.5 * 0.85 * 0.425, ceiling[3], CLOSE);
        assertEquals(0.0, ceiling[4]);
    }

    /** What reaches an account that follows nobody stops there. */
    @Test
    void anAccountThatFollowsNobodyPassesNothingOn() {
        follow(0, 1, 2);

        assertArrayEquals(new double[] {1.0, 0.425, 0.425}, in(users(3)), CLOSE);
    }

    /** 1 and 2 follow only each other; 3 and 4 do too, and nobody follows them. */
    @Test
    void aSelfContainedCycleHoldsOnlyWhatEntersIt() {
        follow(0, 1);
        follow(1, 2);
        follow(2, 1);
        follow(3, 4);
        follow(4, 3);

        double[] ceiling = in(users(5));

        assertEquals(0.85 / (1 - 0.85 * 0.85), ceiling[1], CLOSE);
        assertEquals(0.85 / 0.15, ceiling[1] + ceiling[2], CLOSE);
        assertEquals(0.0, ceiling[3]);
        assertEquals(0.0, ceiling[4]);
    }

    @Test
    void aFollowOfOneselfNeitherKeepsTrustNorDividesIt() {
        follow(0, 0, 1);
        follow(1, 1, 2);

        assertArrayEquals(new double[] {1.0, 0.85, 0.85 * 0.85}, in(users(3)), CLOSE);
    }

    @Test
    void anAccountPassesOnTheShareItsStandingAllows() {
        follow(0, 1, 2);
        follow(1, 3);
        follow(2, 4);
        ScoreGraph.Csr ratings = edges.toCsr(5);

        double[] first = trust.of(users(5), ratings, null);
        double[] ceiling = trust.of(users(5), ratings, null, new double[] {1, 0.25, 0, 1, 1}, first);

        assertEquals(0.425, ceiling[1], CLOSE, "what reaches it is not reduced");
        assertEquals(0.25 * 0.85 * 0.425, ceiling[3], CLOSE);
        assertEquals(0.0, ceiling[4], CLOSE);
    }

    @Test
    void anObserverWithNoFollowsTrustsNobodyElse() {
        follow(1, 2);

        assertArrayEquals(new double[] {1.0, 0.0, 0.0}, in(users(3)));
    }

    @Test
    void aRunThatDoesNotHoldTheObserverHasNoTrust() {
        ScoreGraph graph = new ScoreGraph(OBSERVER, new int[] {5, 6}, new double[2]);
        edge(0, 1, ScoreGraph.FOLLOW);

        assertArrayEquals(new double[] {0.0, 0.0}, trust.of(graph, edges.toCsr(2), null));
    }

    /** Enough users for several row ranges to a round. */
    @Test
    void anyNumberOfThreadsGivesTheSameCeilingsToTheLastBit() {
        Random random = new Random(3);
        int n = 20_000;
        for (int k = 0; k < 200_000; k++) follow(k < 50 ? 0 : random.nextInt(n), random.nextInt(n));
        ScoreGraph.Csr ratings = edges.toCsr(n);
        double[] onOne = trust.of(users(n), ratings, null);
        assertTrue(onOne[n - 1] > 0 || onOne[n - 2] > 0);

        ForkJoinPool pool = new ForkJoinPool(4);
        try {
            for (int run = 0; run < 3; run++) {
                double[] spread = trust.of(users(n), ratings, pool);
                for (int i = 0; i < n; i++) {
                    assertEquals(Double.doubleToLongBits(onOne[i]), Double.doubleToLongBits(spread[i]), "row " + i);
                }
            }
        } finally {
            pool.shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, 1.0, -1.0, Double.NaN})
    void theShareAnAccountPassesOnIsBelowAllOfIt(double passedOn) {
        assertThrows(IllegalArgumentException.class, () -> new TrustCeiling(passedOn, 1e-7));
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY})
    void theUnitIsAboveZero(double unit) {
        assertThrows(IllegalArgumentException.class, () -> new TrustCeiling(0.85, unit));
    }
}
