package com.nosfabrica.graperank.algorithm;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The algorithms this worker can run, by name. Filled in code: nothing is discovered at run time. */
public final class AlgorithmRegistry {

    private final Map<String, ScoreAlgorithm<?>> byName = new LinkedHashMap<>();
    private final String defaultName;

    public AlgorithmRegistry(List<ScoreAlgorithm<?>> algorithms, String defaultName) {
        for (ScoreAlgorithm<?> algorithm : algorithms) {
            if (byName.put(algorithm.name(), algorithm) != null) {
                throw new IllegalArgumentException("Two algorithms are named " + algorithm.name());
            }
        }
        if (!byName.containsKey(defaultName)) {
            throw new IllegalArgumentException("No algorithm is named " + defaultName);
        }
        this.defaultName = defaultName;
    }

    public static AlgorithmRegistry standard() {
        return new AlgorithmRegistry(List.of(new GrapeRankScoreAlgorithm()), GrapeRankScoreAlgorithm.NAME);
    }

    /** The algorithm named [name]; the default for a run that names none. */
    public ScoreAlgorithm<?> resolve(String name) {
        ScoreAlgorithm<?> algorithm = byName.get(name == null ? defaultName : name);
        if (algorithm == null) {
            throw new IllegalArgumentException("Unknown algorithm: " + name);
        }
        return algorithm;
    }

    public List<ScoreAlgorithm<?>> all() {
        return List.copyOf(byName.values());
    }
}
