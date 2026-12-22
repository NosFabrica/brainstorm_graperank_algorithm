package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;

import java.util.ArrayList;
import java.util.List;

/** Which algorithms this worker takes requests for: `SERVED_ALGORITHMS`, comma-separated;
 * `graperank` when unset. */
final class ServedAlgorithms {

    private ServedAlgorithms() {}

    static List<String> parse(String env) {
        List<String> names = new ArrayList<>();
        if (env != null) {
            for (String name : env.split(",")) {
                if (!name.isBlank() && !names.contains(name.trim())) names.add(name.trim());
            }
        }
        return names.isEmpty() ? List.of(GrapeRankScoreAlgorithm.NAME) : names;
    }
}
