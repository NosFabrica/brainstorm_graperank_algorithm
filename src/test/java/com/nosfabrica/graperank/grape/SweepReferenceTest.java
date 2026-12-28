package com.nosfabrica.graperank.grape;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ForkJoinPool;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The synchronous sweep and the trust pass against the plainest way to write each: every row,
 * every round. Random networks where many users rate nobody. */
class SweepReferenceTest {

    private static final GrapeRankParams PARAMS = Constants.DEFAULT_PARAMS;

    /** Edges as {rater, ratee, kind}, and who is pinned, compromised or penalised. */
    private record Network(int users, int[][] edges, long seed) {

        static Network random(long seed) {
            Random random = new Random(seed);
            int users = 2 + random.nextInt(120);
            int raters = 1 + random.nextInt(users);
            int[] kinds = {0, 0, 0, 0, 0, 0, 2, 3, 4};
            int[][] edges = new int[random.nextInt(users * 12)][];
            for (int e = 0; e < edges.length; e++) {
                int rater = random.nextInt(raters);
                int kind = kinds[random.nextInt(kinds.length)];
                edges[e] = new int[] {rater, random.nextInt(users), rater == 0 && kind == 0 ? 1 : kind};
            }
            // As a run gathers them: a row's designations follow its follows, mutes and reports.
            Arrays.sort(edges, (a, b) -> Integer.compare(a[2] == 1 ? 0 : a[2], b[2] == 1 ? 0 : b[2]));
            return new Network(users, edges, seed);
        }

        ScoreGraph graph() {
            int[] ids = new int[users];
            Arrays.setAll(ids, i -> i);
            ScoreGraph graph = new ScoreGraph(0, ids, new double[users]);
            Random random = new Random(seed + 1);
            for (int i = 1; i < users; i++) {
                int pick = random.nextInt(25);
                if (pick == 0) graph.pin(i);
                if (pick == 1) graph.compromise(i);
                if (pick == 2) graph.penalize(i, 0.5);
            }
            return graph;
        }

        ScoreGraph.Csr ratings() {
            ScoreGraph.EdgeList list = new ScoreGraph.EdgeList();
            for (int[] edge : edges) list.add(edge[1], edge[0], (byte) edge[2]);
            return list.toCsr(users);
        }
    }

    /** One round of the sweep over every row. */
    private static double[] round(Network network, ScoreGraph graph, double[] held, double[] ceiling) {
        double[] weights = new double[network.users()];
        double[] weighted = new double[network.users()];
        double[] confidence = {PARAMS.followConfidence(), PARAMS.followConfidenceOfObserver(),
                PARAMS.muteConfidence(), PARAMS.reportConfidence(), PARAMS.followConfidence()};
        double[] rating = {PARAMS.followRating(), PARAMS.followRating(), PARAMS.muteRating(), PARAMS.reportRating(),
                Constants.DESIGNATION_RATING};
        for (int[] edge : network.edges()) {
            double weight = confidence[edge[2]] * held[edge[0]] * PARAMS.attenuationFactor();
            weights[edge[1]] += weight;
            weighted[edge[1]] += weight * rating[edge[2]];
        }
        double[] next = held.clone();
        for (int i = 0; i < next.length; i++) {
            if (graph.pinned[i]) continue;
            double average = weights[i] != 0 ? weighted[i] / weights[i] : 0;
            double earned = Math.max(average * GrapeRankAlgorithm.convertInputToConfidence(weights[i], PARAMS.rigor()), 0);
            next[i] = (ceiling == null ? earned : Math.min(earned, ceiling[i])) * graph.factor[i];
        }
        return next;
    }

    /** {rounds, scores}. */
    private static Object[] plainSweep(Network network, double[] ceiling) {
        ScoreGraph graph = network.graph();
        double[] held = graph.influence.clone();
        for (int rounds = 1; ; rounds++) {
            double[] next = round(network, graph, held, ceiling);
            boolean moved = false;
            for (int i = 0; i < next.length; i++) {
                double delta = Math.abs(next[i] - held[i]);
                moved |= delta > Constants.THRESHOLD_OF_LOOP_BREAK_GIVEN_MINIMUM_DELTA_INFLUENCE
                        || ceiling != null && delta > ScoreGraph.SETTLED_SHARE * next[i];
            }
            held = next;
            if (!moved) return new Object[] {rounds, held};
            if (rounds == 1000) return null; // Swings for good.
        }
    }

    /** What each user is given when a run is ended after [rounds]: the lower of the last two. */
    private static double[] lowerOfTheLastTwo(Network network, double[] ceiling, int rounds) {
        ScoreGraph graph = network.graph();
        double[] before = null;
        double[] held = graph.influence.clone();
        for (int r = 0; r < rounds; r++) {
            before = held;
            held = round(network, graph, held, ceiling);
        }
        double[] lower = new double[held.length];
        for (int i = 0; i < lower.length; i++) lower[i] = Math.min(before[i], held[i]);
        return lower;
    }

    /** The Observer follows everyone, and most of them mute each other. */
    private static Network ofMuters(long seed) {
        Random random = new Random(seed);
        int muters = 60 + random.nextInt(60);
        int users = 1 + muters + 20;
        List<int[]> edges = new ArrayList<>();
        for (int i = 1; i < users; i++) edges.add(new int[] {0, i, 1});
        for (int i = 1; i <= muters; i++) {
            for (int j = 1; j < users; j++) if (i != j && random.nextInt(10) > 0) edges.add(new int[] {i, j, 2});
        }
        return new Network(users, edges.toArray(int[][]::new), seed);
    }

    @Test
    void aRunThatSwingsForGoodEndsWithTheLowerOfItsLastTwoRounds() {
        ForkJoinPool pool = new ForkJoinPool(3);
        int swinging = 0;
        try {
            for (long seed = 0; seed < 400; seed++) {
                Network network = ofMuters(seed);
                double[] ceiling = seed % 2 == 0 ? null
                        : new TrustCeiling(0.85, seed % 4 == 1 ? TrustCeiling.DEFAULT_UNIT : 10).of(network.graph(), network.ratings(), null);
                if (plainSweep(network, ceiling) != null) continue;
                swinging++;
                ScoreGraph graph = network.graph();
                int rounds = graph.iterateSynchronous(network.ratings(), PARAMS, seed % 3 == 0 ? pool : null, ceiling);
                assertTrue(rounds < 1000, rounds + " rounds, network " + seed);
                assertArrayEquals(lowerOfTheLastTwo(network, ceiling, rounds), graph.influence, 0.0, "network " + seed);
                for (int i = 0; i < network.users(); i++) {
                    if (graph.pinned[i]) continue;
                    double earned = Math.max(graph.averageScore[i] * graph.confidence[i], 0);
                    double held = (ceiling == null ? earned : Math.min(earned, ceiling[i])) * graph.factor[i];
                    assertEquals(held, graph.influence[i], 0.0, "the values it came from, network " + seed);
                }
            }
        } finally {
            pool.shutdown();
        }
        assertTrue(swinging > 200, "" + swinging);
    }

    /** A pool changes how the edges are arranged, not what the arrangement is. */
    @Test
    void theLayoutIsTheSameOnAnyNumberOfThreads() {
        Random random = new Random(2);
        int users = 3000;
        int[][] edges = new int[200_000][];
        Arrays.setAll(edges, e -> new int[] {random.nextInt(users / 2), random.nextInt(users), e % 50 == 0 ? 2 : 0});
        Network network = new Network(users, edges, 1);
        RaterLayout one = network.ratings().layout(null);
        ForkJoinPool pool = new ForkJoinPool(3);
        try {
            RaterLayout spread = network.ratings().layout(pool);
            assertArrayEquals(one.rater, spread.rater);
            assertArrayEquals(one.followsEnd, spread.followsEnd);
            assertArrayEquals(one.edgesOf, spread.edgesOf);
            assertArrayEquals(one.ratesItself, spread.ratesItself);
        } finally {
            pool.shutdown();
        }
        for (int i = 0; i < users; i++) {
            boolean itself = false;
            for (int[] edge : edges) if (edge[0] == i && edge[1] == i) { itself = true; break; }
            assertEquals(itself, one.ratesItself[i]);
        }
    }

    @Test
    void theSweepScoresAsThePlainestOneToTheLastBitAndInAsManyRounds() {
        ForkJoinPool pool = new ForkJoinPool(3);
        int compared = 0;
        try {
            for (long seed = 0; seed < 1500; seed++) {
                Network network = Network.random(seed);
                double[] ceiling = seed % 2 == 0 ? null
                        : new TrustCeiling(0.85, 1e-2).of(network.graph(), network.ratings(), null);
                Object[] plain = plainSweep(network, ceiling);
                if (plain == null) continue;
                compared++;
                ScoreGraph graph = network.graph();
                int rounds = graph.iterateSynchronous(network.ratings(), PARAMS, seed % 3 == 0 ? pool : null, ceiling);
                assertArrayEquals((double[]) plain[1], graph.influence, 0.0, "network " + seed);
                assertEquals(plain[0], rounds, "network " + seed);
            }
        } finally {
            pool.shutdown();
        }
        assertTrue(compared > 1400, "" + compared);
    }

    @Test
    void theTrustPassFindsWhatPassingItAlongForLongEnoughGives() {
        for (long seed = 0; seed < 1000; seed++) {
            Network network = Network.random(seed);
            ScoreGraph graph = network.graph();
            double[] out = new double[network.users()];
            for (int[] edge : network.edges()) if (carriesTrust(edge)) out[edge[0]]++;
            double[] trust = new double[network.users()];
            for (int round = 0; round < 250; round++) {
                double[] next = new double[network.users()];
                next[0] = 1.0;
                for (int[] edge : network.edges()) {
                    if (carriesTrust(edge)) next[edge[1]] += 0.85 * graph.factor[edge[0]] * trust[edge[0]] / out[edge[0]];
                }
                trust = next;
            }

            assertArrayEquals(trust, new TrustCeiling(0.85, 1.0).of(graph, network.ratings(), null), 1e-11, "network " + seed);
        }
    }

    private static boolean carriesTrust(int[] edge) {
        return edge[0] != edge[1] && edge[2] != ScoreGraph.MUTE && edge[2] != ScoreGraph.REPORT;
    }

    /** Whatever it is told, the mixer's guess is never below 0, and a step that grew makes it feed
     * the result back in unchanged. */
    @Test
    void theMixerFallsBackToTheResultWhenStepsGrow() {
        RaterLayout layout = Network.random(4).ratings().layout(null);
        int size = layout.raterRows.length;
        assertTrue(size > 2);
        FixedPointMixer mixer = new FixedPointMixer(layout, null, size);
        Random random = new Random(8);
        double[] tried = random.doubles(size).toArray();
        for (int round = 0; round < 8; round++) {
            double[] result = random.doubles(size).toArray();
            tried = mixer.next(tried, result, 1.0);
            for (double value : tried) assertTrue(value >= 0);
        }

        double[] result = random.doubles(size).toArray();
        assertArrayEquals(result, mixer.next(tried, result, 100.0), 0.0);
        double[] notANumber = random.doubles(size).toArray();
        assertArrayEquals(notANumber, mixer.next(tried, notANumber, Double.NaN), 0.0);
    }
}
