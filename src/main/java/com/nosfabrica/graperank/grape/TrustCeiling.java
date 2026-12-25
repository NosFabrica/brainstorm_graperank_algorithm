package com.nosfabrica.graperank.grape;

import java.util.concurrent.ForkJoinPool;

/** The most Influence each user may be given: the trust that reaches them from the Observer along
 * follows and designations, in units of [unit].
 *
 * The Observer holds 1.0 of trust. Every account passes on [passedOn] of what reaches it, divided
 * equally among everyone it follows or designates, so accounts that follow each other share what
 * enters from outside and cannot add to it. A follow of oneself carries nothing. Mutes and reports
 * carry no trust and take none away: they count in the muted account's own score.
 *
 * [passedOn]: the share of its trust an account hands on, in (0, 1). [unit]: the trust that allows
 * an Influence of 1.0. */
public record TrustCeiling(double passedOn, double unit) {

    /** Both are part of the algorithm, not preset parameters: a new value is a new revision. */
    public static final double DEFAULT_PASSED_ON = 0.85;
    public static final double DEFAULT_UNIT = 1e-7;

    /** The pass ends when a round moves the trust of everyone who follows someone by less than this
     * in all. The rest hold what those pass on, so theirs is no further off. What is still to move
     * can be 1 / (1 - passedOn) times as much, and is divided by the unit: at the defaults it is
     * under 1e-4 of Influence for everyone together. */
    static final double SETTLED = 1e-12;
    /** Rounds after which each result is fed back in as it is. What still moves then shrinks to
     * [passedOn] of itself or less a round, which at the default settles in under 200 more. */
    static final int MIXED_ROUNDS = 200;
    /** Never met at the default [passedOn]. */
    static final int MAX_ROUNDS = 500;

    public TrustCeiling {
        if (!(passedOn > 0 && passedOn < 1)) {
            throw new IllegalArgumentException("passedOn must be between 0 and 1, got " + passedOn);
        }
        if (!(unit > 0 && unit < Double.POSITIVE_INFINITY)) {
            throw new IllegalArgumentException("unit must be above 0, got " + unit);
        }
    }

    /** Each row's ceiling. A compromised key passes nothing on and an NIP-05 penalised account
     * its reduced share: both are the row's `factor`. A round is split into row ranges on [pool],
     * or run on the calling thread when it is null, with the same result to the last bit.
     *
     * Only one set of values passes on exactly what it holds, so {@link FixedPointMixer} may guess
     * at it to save rounds: a guess counts only once a plain round has moved it by less than
     * {@link #SETTLED}. */
    double[] of(ScoreGraph graph, ScoreGraph.Csr ratings, ForkJoinPool pool) {
        long startTime = System.currentTimeMillis();
        final int n = graph.size();
        final RaterLayout layout = ratings.layout(pool);
        final int[] rows = layout.raterRows;
        final int observer = graph.row(graph.observer);

        // What each rater hands to one account it follows, per unit of its own trust.
        final int[] out = layout.edgesOf.clone();
        for (int i = 0; i < n; i++) {
            // Plain follows all count, but one of oneself.
            for (int e = layout.ratesItself[i] ? layout.off[i] : layout.followsEnd[i], end = layout.off[i + 1]; e < end; e++) {
                if (layout.rater[e] == layout.numberOf[i] || !carriesTrust(layout.kind[e])) out[layout.rater[e]]--;
            }
        }
        final double[] share = new double[rows.length];
        for (int k = 0; k < rows.length; k++) {
            if (out[k] == 0) continue;
            share[k] = passedOn * graph.factor[rows[k]] / out[k];
        }

        double[] trust = new double[rows.length];
        for (int k = 0; k < rows.length; k++) if (rows[k] == observer) trust[k] = 1.0;

        // Nobody reads the trust of an account that follows nobody: the raters' settles first.
        final FixedPointMixer mixer = new FixedPointMixer(layout, pool, rows.length);
        final double[] given = new double[rows.length];
        int rounds = 0;
        double moved;
        while (true) {
            final double[] held = trust;
            for (int k = 0; k < rows.length; k++) given[k] = share[k] * held[k];
            final double[] passed = new double[rows.length];
            moved = layout.sumOverRaters(pool, (first, last) -> {
                double sum = 0;
                for (int k = first; k < last; k++) {
                    passed[k] = reaching(rows[k], observer, layout, given);
                    sum += Math.abs(passed[k] - held[k]);
                }
                return sum;
            });
            rounds++;
            if (moved < SETTLED || rounds >= MAX_ROUNDS) {
                trust = passed;
                break;
            }
            trust = rounds < MIXED_ROUNDS ? mixer.next(held, passed, moved) : passed;
        }

        for (int k = 0; k < rows.length; k++) given[k] = share[k] * trust[k];
        final double[] ceiling = new double[n];
        for (int k = 0; k < rows.length; k++) ceiling[rows[k]] = trust[k] / unit;
        long reached = layout.countOverOthers(pool, (first, last) -> {
            long count = 0;
            for (int k = first; k < last; k++) {
                int i = layout.otherRows[k];
                ceiling[i] = reaching(i, observer, layout, given) / unit;
                if (ceiling[i] > 0) count++;
            }
            return count;
        });
        for (double value : trust) if (value > 0) reached++;

        System.out.println("TIMING trust pass took " + (System.currentTimeMillis() - startTime) / 1000.0
                + " seconds (" + rounds + " rounds" + (moved < SETTLED ? "" : ", NOT settled: still moving " + moved)
                + ", " + reached + " of " + n + " users reached by trust)");
        return ceiling;
    }

    /** The trust row `i` is passed when each rater gives [given] to each account it follows. */
    private static double reaching(int i, int observer, RaterLayout layout, double[] given) {
        final int[] rater = layout.rater;
        final int self = layout.numberOf[i];
        double sum = i == observer ? 1.0 : 0.0;
        int e = layout.off[i];
        if (!layout.ratesItself[i]) {
            for (int followsEnd = layout.followsEnd[i]; e < followsEnd; e++) sum += given[rater[e]];
        }
        for (int end = layout.off[i + 1]; e < end; e++) {
            if (rater[e] != self && carriesTrust(layout.kind[e])) sum += given[rater[e]];
        }
        return sum;
    }

    private static boolean carriesTrust(byte kind) {
        return kind == ScoreGraph.FOLLOW || kind == ScoreGraph.OBSERVER_FOLLOW || kind == ScoreGraph.DESIGNATE;
    }
}
