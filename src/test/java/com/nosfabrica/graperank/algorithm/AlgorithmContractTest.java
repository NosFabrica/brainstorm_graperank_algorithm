package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.grape.PubkeyResult;
import com.nosfabrica.graperank.grape.PubkeyRun;
import com.nosfabrica.graperank.grape.SeededGraph;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** What the pipeline relies on from every registered algorithm, whatever it computes. */
class AlgorithmContractTest {

    /** Every registered algorithm, and the guide's small one: one input, no extras. */
    static List<ScoreAlgorithm<?>> registered() {
        List<ScoreAlgorithm<?>> all = new ArrayList<>(AlgorithmRegistry.standard().all());
        all.add(new ByDistance());
        return all;
    }

    private static SeededGraph graph() {
        return SeededGraph.of(21, 300, 10, true);
    }

    private static <P> PubkeyResult run(ScoreAlgorithm<P> algorithm, SeededGraph g, List<String> designated,
                                        List<String> compromised) {
        return new PubkeyRun(g.graph(), g.cache())
                .run(algorithm, algorithm.defaultParams(), g.observer(), designated, compromised);
    }

    @ParameterizedTest
    @MethodSource("registered")
    void itsDefaultParamsAreAccepted(ScoreAlgorithm<?> algorithm) {
        assertDoesNotThrow(() -> algorithm.parseParams(algorithm.defaultParams()));
    }

    @ParameterizedTest
    @MethodSource("registered")
    void itsResultCarriesExactlyTheExtrasItDeclares(ScoreAlgorithm<?> algorithm) {
        SeededGraph g = graph();
        PreparedRun prepared = algorithm.prepare(algorithm.defaultParams());
        PubkeyRun run = new PubkeyRun(g.graph(), g.cache());

        assertEquals(algorithm.declaration().extras(), run.scored(prepared, g.observer()).scores().extraNames());
    }

    @ParameterizedTest
    @MethodSource("registered")
    void aRunWithNoParamsIsRefused(ScoreAlgorithm<?> algorithm) {
        assertThrows(IllegalArgumentException.class, () -> algorithm.parseParams(null));
    }

    @ParameterizedTest
    @MethodSource("registered")
    void aRunMissingAnyRequiredParamIsRefused(ScoreAlgorithm<?> algorithm) {
        for (String required : algorithm.requiredParams()) {
            ObjectNode payload = algorithm.defaultParams().deepCopy();
            assertNotNull(payload.remove(required), required + " is required but not among the default params");

            assertThrows(IllegalArgumentException.class, () -> algorithm.parseParams(payload), required);
        }
    }

    @ParameterizedTest
    @MethodSource("registered")
    void everyInfluenceIsBetweenZeroAndOne(ScoreAlgorithm<?> algorithm) {
        SeededGraph g = graph();

        Map<String, ScoreCard> cards = run(algorithm, g, g.designated(), List.of()).scorecards();

        assertTrue(cards.size() > 1, "the fixture reaches users");
        cards.forEach((pubkey, card) ->
                assertTrue(card.getInfluence() >= 0.0 && card.getInfluence() <= 1.0, pubkey + ": " + card.getInfluence()));
    }

    @ParameterizedTest
    @MethodSource("registered")
    void theSameInputGivesTheSameScoresToTheLastBit(ScoreAlgorithm<?> algorithm) {
        SeededGraph g = graph();

        Map<String, ScoreCard> first = run(algorithm, g, g.designated(), List.of()).scorecards();
        Map<String, ScoreCard> second = run(algorithm, g, g.designated(), List.of()).scorecards();

        assertEquals(first.keySet(), second.keySet());
        first.forEach((pubkey, card) -> assertEquals(Double.doubleToLongBits(card.getInfluence()),
                Double.doubleToLongBits(second.get(pubkey).getInfluence()), pubkey));
    }

    @ParameterizedTest
    @MethodSource("registered")
    void aCompromisedKeyIsHeldAtZeroWhenItSaysItHonoursThem(ScoreAlgorithm<?> algorithm) {
        assumeTrue(algorithm.declaration().honoursCompromisedKeys());
        SeededGraph g = graph();
        Map<String, ScoreCard> baseline = run(algorithm, g, List.of(), List.of()).scorecards();
        String key = baseline.entrySet().stream()
                .filter(e -> !e.getKey().equals(g.observer()) && e.getValue().getInfluence() > 0)
                .map(Map.Entry::getKey).findFirst().orElseThrow();

        Map<String, ScoreCard> scored = run(algorithm, g, List.of(), List.of(key)).scorecards();

        assertEquals(0.0, scored.get(key).getInfluence());
    }

    @ParameterizedTest
    @MethodSource("registered")
    void aDesignatedKeyNobodyReachesIsStillScoredWhenItSaysItHonoursThem(ScoreAlgorithm<?> algorithm) {
        assumeTrue(algorithm.declaration().honoursDesignations());
        SeededGraph g = graph();
        String outsider = g.outsiders().get(0);
        assertFalse(run(algorithm, g, List.of(), List.of()).scorecards().containsKey(outsider),
                "the fixture's outsider is not reached");

        Map<String, ScoreCard> scored = run(algorithm, g, List.of(outsider), List.of()).scorecards();

        assertTrue(scored.get(outsider).getInfluence() > 0);
    }
}
