package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.Input;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The algorithms this worker can run, by name. Filled in code: nothing is discovered at run time. */
public final class AlgorithmRegistry {

    private final Map<String, ScoreAlgorithm<?>> byName = new LinkedHashMap<>();
    private final String defaultName;

    public AlgorithmRegistry(List<ScoreAlgorithm<?>> algorithms, String defaultName) {
        this(algorithms, defaultName, true);
    }

    private AlgorithmRegistry(List<ScoreAlgorithm<?>> algorithms, String defaultName, boolean defaultMustBeHeld) {
        for (ScoreAlgorithm<?> algorithm : algorithms) {
            if (byName.put(algorithm.name(), algorithm) != null) {
                throw new IllegalArgumentException("Two algorithms are named " + algorithm.name());
            }
        }
        if (defaultMustBeHeld && !byName.containsKey(defaultName)) {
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
            throw new UnknownAlgorithmException(name == null ? defaultName : name);
        }
        return algorithm;
    }

    /** This registry with only [names], in that order: what one worker serves. A run that
     * names no algorithm still means the default, served or not. */
    public AlgorithmRegistry only(List<String> names) {
        List<ScoreAlgorithm<?>> kept = new ArrayList<>();
        for (String name : names) {
            ScoreAlgorithm<?> algorithm = byName.get(name);
            if (algorithm == null) throw new UnknownAlgorithmException(name);
            kept.add(algorithm);
        }
        return new AlgorithmRegistry(kept, defaultName, false);
    }

    public List<String> names() {
        return List.copyOf(byName.keySet());
    }

    /**
     * Refuses to start a worker that cannot feed an algorithm it serves. [providedBySource]: the
     * inputs each graph this worker can open provides, by the graph's name.
     */
    public void requireInputs(Map<String, Set<Input>> providedBySource) {
        for (ScoreAlgorithm<?> algorithm : byName.values()) {
            for (Map.Entry<String, Set<Input>> source : providedBySource.entrySet()) {
                for (Input input : algorithm.declaration().inputs()) {
                    if (!source.getValue().contains(input)) {
                        throw new IllegalStateException("Cannot serve " + algorithm.name() + ": it reads "
                                + input.label() + ", which the " + source.getKey() + " graph does not provide");
                    }
                }
            }
        }
    }

    public List<ScoreAlgorithm<?>> all() {
        return List.copyOf(byName.values());
    }
}
