package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.rank.ScoreCard;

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

    static String tierOf(double influence, int trustedReporters, double verifiedLine) {
        if (influence > verifiedLine) {
            if (influence >= HIGH) return "high";
            if (influence >= MEDIUM_HIGH) return "medium_high";
            if (influence >= MEDIUM) return "medium";
            return "medium_low";
        }
        return trustedReporters >= 2 ? FLAGGED : "low";
    }

    /** Compromised users are counted in no tier. */
    static Map<String, Map<Integer, Integer>> of(Map<Integer, ScoreCard> cards, double verifiedLine,
                                                 Collection<Integer> compromised) {
        Map<String, Map<Integer, Integer>> counts = new LinkedHashMap<>();
        for (String name : NAMES) counts.put(name, new TreeMap<>());
        Set<Integer> skip = new HashSet<>(compromised);
        cards.forEach((id, card) -> {
            if (skip.contains(id)) return;
            counts.get(tierOf(card.getInfluence(), card.getTrustedReporters(), verifiedLine))
                    .merge(card.getHops(), 1, Integer::sum);
        });
        return counts;
    }
}
