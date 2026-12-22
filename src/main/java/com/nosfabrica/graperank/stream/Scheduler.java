package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordered Redis calc lanes the worker drains, highest priority first (BLPOP
 * serves the leftmost non-empty). Lane names must match the server's
 * scheduler_lanes.py.
 */
public final class Scheduler {

    private Scheduler() {}

    static final String DEFAULT_LANE = "message_queue";

    // SCHEDULER_LANE_MAX_PRIORITY: 0/unset/non-numeric -> [message_queue];
    // N>=1 -> sched:admin, sched:house, message_queue, sched:N..0.
    public static String[] resolve(List<String> algorithms) {
        return lanes(algorithms, maxPriority()).toArray(new String[0]);
    }

    /** Each algorithm has its own set of lanes, `<algorithm>:<lane>`; `graperank` keeps the
     * bare names. Within one priority the algorithms are taken in the order given. */
    static List<String> lanes(List<String> algorithms, int maxPriority) {
        List<String> kinds = new ArrayList<>();
        if (maxPriority <= 0) {
            kinds.add(DEFAULT_LANE);
        } else {
            kinds.add("sched:admin");
            kinds.add("sched:house");
            kinds.add(DEFAULT_LANE);
            for (int p = maxPriority; p >= 0; p--) {
                kinds.add("sched:" + p);
            }
        }
        List<String> lanes = new ArrayList<>();
        for (String kind : kinds) {
            for (String algorithm : algorithms) {
                lanes.add(GrapeRankScoreAlgorithm.NAME.equals(algorithm) ? kind : algorithm + ":" + kind);
            }
        }
        return lanes;
    }

    static int maxPriority() {
        String v = System.getenv("SCHEDULER_LANE_MAX_PRIORITY");
        if (v == null || v.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
