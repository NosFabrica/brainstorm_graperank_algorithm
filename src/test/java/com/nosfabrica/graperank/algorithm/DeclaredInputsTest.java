package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.grape.PubkeyRun;
import com.nosfabrica.graperank.grape.SeededGraph;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An algorithm gets the inputs it declared and no others, and a worker that cannot provide
 * them does not serve it. */
class DeclaredInputsTest {

    private static final Set<Input> EVERY_INPUT = EnumSet.allOf(Input.class);
    private final SeededGraph graph = SeededGraph.of(41, 40, 5, true);

    private static AlgorithmRegistry registryOf(ScoreAlgorithm<?> algorithm) {
        return new AlgorithmRegistry(List.of(algorithm), algorithm.name());
    }

    private static ProbeAlgorithm probe(Set<Input> inputs, BiConsumer<RunRequest, RunContext> body) {
        return new ProbeAlgorithm("probe", new Declaration(true, inputs, List.of(), null), body);
    }

    private void run(ProbeAlgorithm algorithm, List<String> designated, List<String> compromised) {
        new PubkeyRun(graph.graph(), graph.cache())
                .run(algorithm, algorithm.defaultParams(), graph.observer(), designated, compromised);
    }

    @Test
    void aWorkerThatCannotProvideADeclaredInputRefusesToServeTheAlgorithm() {
        AlgorithmRegistry registry = registryOf(probe(Set.of(Input.FOLLOW_WALK, Input.DESIGNATIONS), (r, c) -> {}));
        Map<String, Set<Input>> sources = Map.of(
                "neo4j", EVERY_INPUT,
                "snapshot", EnumSet.of(Input.FOLLOW_WALK, Input.INCOMING_RELATIONSHIPS));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> registry.requireInputs(sources));

        assertTrue(e.getMessage().contains("probe"), e.getMessage());
        assertTrue(e.getMessage().contains("designations"), e.getMessage());
        assertTrue(e.getMessage().contains("snapshot"), e.getMessage());
    }

    @Test
    void aWorkerThatProvidesEveryDeclaredInputServesIt() {
        Map<String, Set<Input>> sources = Map.of("neo4j", EVERY_INPUT, "snapshot", EVERY_INPUT);

        assertDoesNotThrow(() -> AlgorithmRegistry.standard().requireInputs(sources));
    }

    @Test
    void graperankDeclaresEveryInputItReadsToday() {
        assertEquals(EVERY_INPUT, new GrapeRankScoreAlgorithm().declaration().inputs());
    }

    @Test
    void anAlgorithmReadsTheInputsItDeclared() {
        List<Integer> reached = new ArrayList<>();
        ProbeAlgorithm algorithm = probe(Set.of(Input.FOLLOW_WALK),
                (request, context) -> reached.add(context.graph().walk(request.observer()).ids().length));

        run(algorithm, List.of(), List.of());

        assertEquals(List.of(39), reached);
    }

    @Test
    void anAlgorithmCannotReadAGraphInputItDidNotDeclare() {
        ProbeAlgorithm algorithm = probe(Set.of(Input.FOLLOW_WALK),
                (request, context) -> context.graph().incoming(new int[] {request.observer()}));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> run(algorithm, List.of(), List.of()));

        assertTrue(e.getMessage().contains("incoming-relationships"), e.getMessage());
    }

    @Test
    void anAlgorithmCannotReadStoredScoresItDidNotDeclare() {
        ProbeAlgorithm algorithm = probe(Set.of(Input.FOLLOW_WALK),
                (request, context) -> context.storedScores().scoresOf(request.observer()));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> run(algorithm, List.of(), List.of()));

        assertTrue(e.getMessage().contains("stored-scores"), e.getMessage());
    }

    @Test
    void designatedKeysReachAnAlgorithmThatHonoursThemAndCompromisedKeysReachEveryOne() {
        List<RunRequest> seen = new ArrayList<>();
        ProbeAlgorithm algorithm = new ProbeAlgorithm("probe", new Declaration(true, Set.of(), List.of(), null),
                (request, context) -> seen.add(request));

        run(algorithm, List.of(graph.pubkeys().get(3)), List.of(graph.pubkeys().get(4), graph.pubkeys().get(5)));

        assertEquals(1, seen.get(0).designated().size());
        assertEquals(2, seen.get(0).compromised().size());
    }

    @Test
    void designatedKeysDoNotReachOneThatDoesNotHonourThem() {
        List<RunRequest> seen = new ArrayList<>();
        ProbeAlgorithm algorithm = new ProbeAlgorithm("probe", new Declaration(false, Set.of(), List.of(), null),
                (request, context) -> seen.add(request));

        run(algorithm, List.of(graph.pubkeys().get(3)), List.of(graph.pubkeys().get(4), graph.pubkeys().get(5)));

        assertEquals(List.of(), seen.get(0).designated());
        assertEquals(2, seen.get(0).compromised().size());
    }

    @Test
    void aRunThatScoresACompromisedKeyAboveZeroFails() {
        ProbeAlgorithm algorithm = new ProbeAlgorithm("probe", new Declaration(false, Set.of(), List.of(), null),
                (request, context) -> { },
                request -> {
                    ScoreCard card = new ScoreCard(null, null, 1);
                    card.setInfluence(0.4);
                    return Map.of(request.compromised().get(0), card);
                });

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> run(algorithm, List.of(), List.of(graph.pubkeys().get(4))));

        assertTrue(e.getMessage().contains("compromised"), e.getMessage());
    }
}
