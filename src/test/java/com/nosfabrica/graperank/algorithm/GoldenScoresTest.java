package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.grape.PubkeyResult;
import com.nosfabrica.graperank.grape.PubkeyRun;
import com.nosfabrica.graperank.grape.SeededGraph;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Every registered algorithm scores the same fixed graphs, and what it gave is checked in under
 * its name and revision (`src/test/resources/golden/<name>@<revision>/`), with what the run would
 * publish, store and clear. A score that moves (beyond the last digits of a decimal, which differ
 * between CPU types)
 * without the revision going up fails here, and so does a revision with no results recorded.
 *
 * After a change that is meant to move scores: raise the algorithm's `revision()` and run the
 * tests once with `-Dgolden.write=true`, in the same change.
 */
class GoldenScoresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final Path GOLDEN = Path.of("src", "test", "resources", "golden");
    private static final boolean WRITE = Boolean.getBoolean("golden.write");

    /** The fixed graphs: the same for every algorithm and every run of the tests. */
    private record Input(String name, long seed, int users, int meanFollows, boolean connected) {
        SeededGraph graph() {
            return SeededGraph.of(seed, users, meanFollows, connected);
        }
    }

    private static final List<Input> INPUTS = List.of(
            new Input("connected-60", 31, 60, 5, true),
            new Input("connected-250", 32, 250, 12, true),
            new Input("unconnected-120", 33, 120, 8, false));

    static List<Arguments> cases() {
        List<Arguments> cases = new ArrayList<>();
        for (ScoreAlgorithm<?> algorithm : AlgorithmRegistry.standard().all()) {
            for (Input input : INPUTS) cases.add(Arguments.of(algorithm, input));
        }
        return cases;
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("cases")
    void scoresAreWhatThisRevisionRecorded(ScoreAlgorithm<?> algorithm, Input input) throws IOException {
        String label = algorithm.name() + "@" + algorithm.revision();
        Path file = GOLDEN.resolve(label).resolve(input.name() + ".json");
        JsonNode actual = scored(algorithm, input);

        if (WRITE) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, MAPPER.writeValueAsString(actual) + "\n");
            return;
        }
        if (!Files.exists(file)) {
            fail("No scores recorded for " + label + " on " + input.name()
                    + ": after raising a revision, run once with -Dgolden.write=true in the same change");
        }
        JsonNode recorded = MAPPER.readTree(file.toFile());
        if (!same(recorded, actual)) {
            fail(label + " no longer scores " + input.name() + " as recorded (" + firstDifference(recorded, actual)
                    + "). If scores were meant to move, raise revision() and record them with -Dgolden.write=true");
        }
    }

    private static <P> JsonNode scored(ScoreAlgorithm<P> algorithm, Input input) throws IOException {
        SeededGraph g = input.graph();
        List<String> compromised = List.of(g.pubkeys().get(7), g.pubkeys().get(input.users() / 2));
        PubkeyResult result = new PubkeyRun(g.graph(), g.cache())
                .run(algorithm, algorithm.defaultParams(), g.observer(), g.designated(), compromised);

        ObjectNode out = MAPPER.createObjectNode();
        out.put("success", result.success());
        out.put("rounds", result.rounds());
        out.set("changed", MAPPER.valueToTree(result.changedScorePubkeys()));
        out.set("write", MAPPER.valueToTree(result.writePubkeys()));
        out.set("clear", MAPPER.valueToTree(result.clearPubkeys()));
        out.put("persistFloor", result.persistFloor());
        out.set("scorecards", MAPPER.valueToTree(new TreeMap<>(result.scorecards())));
        // As it reads back from a file: an infinite `input` is written as text.
        return MAPPER.readTree(MAPPER.writeValueAsString(out));
    }

    /** Equal, but for the last digits of a decimal: `Math.exp` and `Math.log` may differ by one
     * ulp between CPU types, and the recorded files must hold on all of them. */
    private static boolean same(JsonNode recorded, JsonNode actual) {
        if (recorded.isFloatingPointNumber() && actual.isFloatingPointNumber()) {
            double a = recorded.doubleValue(), b = actual.doubleValue();
            return Math.abs(a - b) <= 1e-12 * Math.max(1.0, Math.max(Math.abs(a), Math.abs(b)));
        }
        if (recorded.isContainerNode() && actual.isContainerNode() && recorded.isObject() == actual.isObject()) {
            if (recorded.size() != actual.size()) return false;
            if (recorded.isArray()) {
                for (int i = 0; i < recorded.size(); i++) if (!same(recorded.get(i), actual.get(i))) return false;
                return true;
            }
            for (Iterator<String> it = recorded.fieldNames(); it.hasNext(); ) {
                String field = it.next();
                if (!actual.has(field) || !same(recorded.get(field), actual.get(field))) return false;
            }
            return true;
        }
        return recorded.equals(actual);
    }

    private static String firstDifference(JsonNode recorded, JsonNode actual) {
        for (String field : List.of("success", "rounds", "changed", "write", "clear", "persistFloor")) {
            if (!same(recorded.path(field), actual.path(field))) {
                return field + ": " + recorded.path(field) + " -> " + actual.path(field);
            }
        }
        JsonNode before = recorded.path("scorecards");
        JsonNode after = actual.path("scorecards");
        for (Iterator<String> it = before.fieldNames(); it.hasNext(); ) {
            String pubkey = it.next();
            if (!after.has(pubkey)) return pubkey + " is no longer scored";
            for (Iterator<String> f = before.get(pubkey).fieldNames(); f.hasNext(); ) {
                String field = f.next();
                if (!same(before.get(pubkey).get(field), after.get(pubkey).path(field))) {
                    return pubkey + " " + field + ": " + before.get(pubkey).get(field) + " -> " + after.get(pubkey).path(field);
                }
            }
        }
        assertEquals(before.size(), after.size(), "users scored");
        return "a field was added";
    }
}
