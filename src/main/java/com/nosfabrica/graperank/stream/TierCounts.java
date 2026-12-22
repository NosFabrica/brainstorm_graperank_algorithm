package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;
import com.nosfabrica.graperank.algorithm.Scorecards;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * How many scored users fall in each tier, per hop distance: the run's `count_values`.
 * Restates brainstorm_server's `tier_thresholds.classify_tier`; change both together.
 */
final class TierCounts {

    static final double HIGH = 0.50;
    static final double MEDIUM_HIGH = 0.20;
    static final double MEDIUM = 0.07;
    static final String FLAGGED = "low_and_reported_by_2_or_more_trusted_pubkeys";
    static final String[] NAMES = {"high", "medium_high", "medium", "medium_low", "low", FLAGGED};

    private TierCounts() {}

    /** Under GrapeRank's flagged rule. */
    static String tierOf(double influence, int trustedReporters, double verifiedLine) {
        return tierOf(influence, trustedReporters, verifiedLine, GrapeRankScoreAlgorithm.FLAGGED_REPORTERS);
    }

    /** [flaggedReporters]: the algorithm's declared rule; null flags nobody. */
    static String tierOf(double influence, int trustedReporters, double verifiedLine, Integer flaggedReporters) {
        if (influence > verifiedLine) {
            if (influence >= HIGH) return "high";
            if (influence >= MEDIUM_HIGH) return "medium_high";
            if (influence >= MEDIUM) return "medium";
            return "medium_low";
        }
        return flaggedReporters != null && trustedReporters >= flaggedReporters ? FLAGGED : "low";
    }

    /** Compromised users are counted in no tier. */
    static Map<String, Map<Integer, Integer>> of(Scorecards scores, double verifiedLine,
                                                 Collection<Integer> compromised, Integer flaggedReporters) {
        Map<String, Map<Integer, Integer>> counts = new LinkedHashMap<>();
        for (String name : NAMES) counts.put(name, new TreeMap<>());
        Set<Integer> skip = new HashSet<>(compromised);
        for (int row = 0; row < scores.size(); row++) {
            if (skip.contains(scores.id(row))) continue;
            counts.get(tierOf(scores.influence(row), scores.extra(Scorecards.TRUSTED_REPORTERS, row), verifiedLine,
                            flaggedReporters))
                    .merge(scores.hops(row), 1, Integer::sum);
        }
        return counts;
    }
}
