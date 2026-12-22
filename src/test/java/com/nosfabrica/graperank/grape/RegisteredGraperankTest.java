package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The registered algorithm is today's code and nothing else: the same fixture, run directly and
 * through the registration, gives the same result to the last bit. */
class RegisteredGraperankTest {

    private final GrapeRankScoreAlgorithm graperank = new GrapeRankScoreAlgorithm();

    @ParameterizedTest
    @CsvSource({
            "11, 60, 5, true",
            "12, 500, 12, true",
            "13, 150, 8, false",
    })
    void scoresExactlyAsADirectCall(long seed, int users, int meanFollows, boolean connected) {
        SeededGraph f = SeededGraph.of(seed, users, meanFollows, connected);
        List<String> compromised = List.of(f.pubkeys().get(5), f.pubkeys().get(users / 2));

        PubkeyResult direct = new PubkeyRun(f.graph(), f.cache())
                .graperankAllSteps(f.observer(), Constants.DEFAULT_PARAMS, f.designated(), compromised);
        PubkeyResult registered = new PubkeyRun(f.graph(), f.cache())
                .run(graperank, graperank.defaultParams(), f.observer(), f.designated(), compromised);

        assertEquals(direct.success(), registered.success());
        assertEquals(direct.rounds(), registered.rounds());
        assertEquals(direct.changedScorePubkeys(), registered.changedScorePubkeys());
        assertEquals(direct.writePubkeys(), registered.writePubkeys());
        assertEquals(direct.clearPubkeys(), registered.clearPubkeys());
        assertEquals(new ArrayList<>(direct.scorecards().keySet()), new ArrayList<>(registered.scorecards().keySet()));
        for (Map.Entry<String, ScoreCard> entry : direct.scorecards().entrySet()) {
            ScoreCard a = entry.getValue();
            ScoreCard b = registered.scorecards().get(entry.getKey());
            assertEquals(Double.doubleToLongBits(a.getInfluence()), Double.doubleToLongBits(b.getInfluence()), entry.getKey());
            assertEquals(Double.doubleToLongBits(a.getConfidence()), Double.doubleToLongBits(b.getConfidence()), entry.getKey());
            assertEquals(a.getHops(), b.getHops(), entry.getKey());
            assertEquals(a.getTrustedFollowers(), b.getTrustedFollowers(), entry.getKey());
            assertEquals(a.getTrustedReporters(), b.getTrustedReporters(), entry.getKey());
            assertEquals(a.getTrustedMuters(), b.getTrustedMuters(), entry.getKey());
        }
    }

    @Test
    void theObserversStoredScoresAreReadOnceForTheAlgorithmAndWhatFollowsIt() {
        SeededGraph f = SeededGraph.of(12, 500, 12, true);
        PubkeyRun run = new PubkeyRun(f.graph(), f.cache());

        PubkeyResult result = run.run(graperank, graperank.defaultParams(), f.observer(), f.designated(), List.of());

        assertFalse(result.writePubkeys().isEmpty(), "the run compared its scores with the stored ones");
        assertEquals(1, run.readsOfAllStoredScores());
    }
}
