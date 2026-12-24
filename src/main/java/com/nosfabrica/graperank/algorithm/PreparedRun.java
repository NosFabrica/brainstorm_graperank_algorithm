package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.grape.GrapeRankResult;

/** An algorithm with a run's params already read: what the worker holds between accepting a
 * request and running it. */
public interface PreparedRun {

    GrapeRankResult run(RunRequest request, RunContext context);

    /** The Influence a user must be above for the tier bands to apply, when the run's tiers are counted. */
    double verifiedLine();
}
