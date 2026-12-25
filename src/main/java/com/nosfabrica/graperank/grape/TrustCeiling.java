package com.nosfabrica.graperank.grape;

import java.util.concurrent.ForkJoinPool;

/** The most Influence each user may be given: the trust that reaches them from the Observer along
 * follows and designations, in units of [unit].
 *
 * The Observer holds 1.0 of trust. Every account passes on [passedOn] of what reaches it, divided
 * equally among everyone it follows or designates, so accounts that follow each other share what
 * enters from outside and cannot add to it. A follow of oneself carries nothing. Mutes and reports
 * carry no trust, but an account that is muted or reported passes on less ({@link #score}).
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
    /** Never met: what still moves shrinks by at least [passedOn] a round. */
    static final int MAX_ROUNDS = 500;

    public TrustCeiling {
        if (!(passedOn > 0 && passedOn < 1)) {
            throw new IllegalArgumentException("passedOn must be between 0 and 1, got " + passedOn);
        }
        if (!(unit > 0 && unit < Double.POSITIVE_INFINITY)) {
            throw new IllegalArgumentException("unit must be above 0, got " + unit);
        }
    }

    /** Scores [graph] under the ceiling, twice when anyone is muted or reported: how much of its
     * trust such an account passes on is its {@link ScoreGraph#standing}, known only once it is
     * scored. The second time starts over, since a ring that was let in would otherwise hold
     * itself up. Returns the rounds of both. */
    int score(ScoreGraph graph, ScoreGraph.Csr ratings, GrapeRankParams params, ForkJoinPool pool) {
        double[] ceilings = of(graph, ratings, pool);
        int rounds = graph.iterateSynchronous(ratings, params, pool, ceilings);
        double[] standing = graph.standing(ratings, params);
        if (standing == null) return rounds;

        ceilings = of(graph, ratings, pool, standing, ceilings);
        graph.restart();
        return rounds + graph.iterateSynchronous(ratings, params, pool, ceilings);
    }

    double[] of(ScoreGraph graph, ScoreGraph.Csr ratings, ForkJoinPool pool) {
        return of(graph, ratings, pool, null, null);
    }

    /** Each row's ceiling. [standing]: the share of its trust each row passes on, null for all of
     * it. [from]: ceilings to start from, only to get there sooner, or null. A compromised key passes nothing on and an NIP-05 penalised account
     * its reduced share: both are the row's `factor`. A round is split into row ranges on [pool],
     * or run on the calling thread when it is null, with the same result to the last bit.
     *
     * Only one set of values passes on exactly what it holds, so {@link FixedPointMixer} may guess
     * at it to save rounds: a guess counts only once a plain round has moved it by less than
     * {@link #SETTLED}. */
    double[] of(ScoreGraph graph, ScoreGraph.Csr ratings, ForkJoinPool pool, double[] standing, double[] from) {
        long startTime = System.currentTimeMillis();
        final int n = graph.size();
        final RaterLayout layout = ratings.layout();
        final int[] rows = layout.raterRows;
        final int observer = graph.row(graph.observer);

        // What each rater hands to one account it follows, per unit of its own trust.
        final int[] out = new int[rows.length];
        for (int i = 0; i < n; i++) {
            for (int e = layout.off[i], end = layout.off[i + 1]; e < end; e++) {
                if (layout.rater[e] != layout.numberOf[i] && carriesTrust(layout.kind[e])) out[layout.rater[e]]++;
            }
        }
        final double[] share = new double[rows.length];
        for (int k = 0; k < rows.length; k++) {
            if (out[k] == 0) continue;
            share[k] = passedOn * graph.factor[rows[k]] * (standing == null ? 1.0 : standing[rows[k]]) / out[k];
        }

        double[] trust = new double[rows.length];
        for (int k = 0; k < rows.length; k++) {
            trust[k] = from != null ? from[rows[k]] * unit : rows[k] == observer ? 1.0 : 0.0;
        }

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
            trust = mixer.next(held, passed, moved);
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
        for (int followsEnd = layout.followsEnd[i]; e < followsEnd; e++) if (rater[e] != self) sum += given[rater[e]];
        for (int end = layout.off[i + 1]; e < end; e++) {
            if (rater[e] != self && carriesTrust(layout.kind[e])) sum += given[rater[e]];
        }
        return sum;
    }

    private static boolean carriesTrust(byte kind) {
        return kind == ScoreGraph.FOLLOW || kind == ScoreGraph.OBSERVER_FOLLOW || kind == ScoreGraph.DESIGNATE;
    }
}
