package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.AlgorithmRegistry;
import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;
import com.nosfabrica.graperank.algorithm.ScoreAlgorithm;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** `graperank_jacobi`: GrapeRank with every user's Influence worked out from the round before,
 * so the order users are held in is not part of the result and a round can be spread over threads. */
class GraperankJacobiTest {

    private static final List<String> COMPROMISED_NONE = List.of();

    private static SeededGraph graph() {
        return SeededGraph.of(41, 400, 10, true);
    }

    private static <P> PubkeyResult run(ScoreAlgorithm<P> algorithm, SeededGraph g, PubkeyRun run) {
        return run.run(algorithm, algorithm.defaultParams(), g.observer(), g.designated(), COMPROMISED_NONE);
    }

    private static PubkeyResult run(ScoreAlgorithm<?> algorithm, SeededGraph g) {
        return run(algorithm, g, new PubkeyRun(g.graph(), g.cache()));
    }

    private static void assertSameScores(PubkeyResult expected, PubkeyResult actual) {
        assertEquals(expected.scorecards().keySet(), actual.scorecards().keySet());
        assertEquals(expected.rounds(), actual.rounds());
        for (Map.Entry<String, ScoreCard> entry : expected.scorecards().entrySet()) {
            ScoreCard a = entry.getValue();
            ScoreCard b = actual.scorecards().get(entry.getKey());
            assertEquals(Double.doubleToLongBits(a.getInfluence()), Double.doubleToLongBits(b.getInfluence()),
                    entry.getKey() + " influence " + a.getInfluence() + " vs " + b.getInfluence());
            assertEquals(a.getTrustedFollowers(), b.getTrustedFollowers(), entry.getKey());
        }
    }

    @Test
    void itIsRegisteredBesideGraperankAndIsNotTheDefault() {
        AlgorithmRegistry registry = AlgorithmRegistry.standard();
        assertEquals("graperank_jacobi", registry.resolve("graperank_jacobi").name());
        assertEquals(1, registry.resolve("graperank_jacobi").revision());
        assertEquals("graperank", registry.resolve(null).name());
    }

    @Test
    void itTakesGraperanksParamsAndInputs() {
        ScoreAlgorithm<?> graperank = AlgorithmRegistry.standard().resolve("graperank");
        ScoreAlgorithm<?> jacobi = AlgorithmRegistry.standard().resolve("graperank_jacobi");
        assertEquals(graperank.defaultParams(), jacobi.defaultParams());
        assertEquals(graperank.requiredParams(), jacobi.requiredParams());
        assertEquals(graperank.declaration(), jacobi.declaration());
        assertEquals(2, graperank.declaration().flaggedReporters());
    }

    @Test
    void theOrderUsersAreHeldInMovesNoScoreBeyondRounding() {
        SeededGraph g = graph();
        PubkeyResult inFixtureOrder = run(GrapeRankScoreAlgorithm.jacobi(1), g);

        List<String> shuffled = new ArrayList<>(g.pubkeys());
        shuffled.addAll(g.outsiders());
        Collections.shuffle(shuffled, new Random(7));
        PubkeyRun renumbered = new PubkeyRun(g.graph(), g.cache());
        for (String pubkey : shuffled) renumbered.idOf(pubkey);

        PubkeyResult inAnotherOrder = run(GrapeRankScoreAlgorithm.jacobi(1), g, renumbered);

        // A user's ratings are summed in the order they arrive, which follows the numbering:
        // the last bit can differ, nothing more.
        assertEquals(inFixtureOrder.rounds(), inAnotherOrder.rounds());
        assertEquals(inFixtureOrder.scorecards().keySet(), inAnotherOrder.scorecards().keySet());
        for (Map.Entry<String, ScoreCard> entry : inFixtureOrder.scorecards().entrySet()) {
            ScoreCard other = inAnotherOrder.scorecards().get(entry.getKey());
            assertEquals(entry.getValue().getInfluence(), other.getInfluence(), 1e-12, entry.getKey());
            assertEquals(entry.getValue().getTrustedFollowers(), other.getTrustedFollowers(), entry.getKey());
            assertEquals(entry.getValue().getVerified(), other.getVerified(), entry.getKey());
        }
    }

    @Test
    void graperankItselfMovesWithTheOrder() {
        SeededGraph g = graph();
        PubkeyResult inFixtureOrder = run(new GrapeRankScoreAlgorithm(), g);
        List<String> shuffled = new ArrayList<>(g.pubkeys());
        shuffled.addAll(g.outsiders());
        Collections.shuffle(shuffled, new Random(7));
        PubkeyRun renumbered = new PubkeyRun(g.graph(), g.cache());
        for (String pubkey : shuffled) renumbered.idOf(pubkey);
        PubkeyResult inAnotherOrder = run(new GrapeRankScoreAlgorithm(), g, renumbered);

        double worst = 0;
        for (Map.Entry<String, ScoreCard> entry : inFixtureOrder.scorecards().entrySet()) {
            worst = Math.max(worst, Math.abs(entry.getValue().getInfluence()
                    - inAnotherOrder.scorecards().get(entry.getKey()).getInfluence()));
        }
        assertTrue(worst > 1e-9, "largest Influence difference " + worst);
    }

    @Test
    void spreadOverThreadsItGivesTheSameScoresAsOnOne() {
        SeededGraph g = graph();
        assertSameScores(run(GrapeRankScoreAlgorithm.jacobi(1), g), run(GrapeRankScoreAlgorithm.jacobi(4), g));
    }

    @Test
    void itSettlesWhereGraperankDoes() {
        SeededGraph g = graph();
        PubkeyResult graperank = run(new GrapeRankScoreAlgorithm(), g);
        PubkeyResult jacobi = run(GrapeRankScoreAlgorithm.jacobi(1), g);

        assertEquals(graperank.scorecards().keySet(), jacobi.scorecards().keySet());
        double worst = 0;
        for (Map.Entry<String, ScoreCard> entry : graperank.scorecards().entrySet()) {
            worst = Math.max(worst, Math.abs(entry.getValue().getInfluence()
                    - jacobi.scorecards().get(entry.getKey()).getInfluence()));
        }
        assertTrue(worst < 2e-3, "largest Influence difference " + worst);
    }

    @Test
    void itUsesEveryCoreUnlessTold() {
        assertEquals(Runtime.getRuntime().availableProcessors(), GrapeRankScoreAlgorithm.jacobi().threads());
    }
}
